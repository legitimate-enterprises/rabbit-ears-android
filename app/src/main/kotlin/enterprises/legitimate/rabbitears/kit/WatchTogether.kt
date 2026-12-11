package enterprises.legitimate.rabbitears.kit

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import enterprises.legitimate.rabbitears.api.apis.TogetherApi.ScopeLeaveWatchTogether
import enterprises.legitimate.rabbitears.api.models.WatchTogether
import enterprises.legitimate.rabbitears.api.models.WatchTogetherInput
import enterprises.legitimate.rabbitears.api.models.WatchTogetherMember
import enterprises.legitimate.rabbitears.api.models.WatchTogetherStateInput
import enterprises.legitimate.rabbitears.api.models.WatchTogetherStatus
import kotlin.math.abs
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Watch together on one title, from its details screen through the player. The server holds the
 * shared state and answers each change at once to a held poll; its answer always wins. Every play,
 * pause and seek takes effect at one instant on the server's clock, which this model estimates, and
 * the attached player follows it there. [now] is the wall clock in milliseconds.
 */
class WatchTogetherModel(
    private val api: Api,
    private val profileId: String,
    val itemId: String,
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** The one this device is in, alone or not. */
    var current by mutableStateOf<WatchTogether?>(null)
        private set

    /** An open one on this title that this device is not in, for Join. */
    var invite by mutableStateOf<WatchTogether?>(null)
        private set

    var error by mutableStateOf<String?>(null)
        private set

    /**
     * Opens the player at a position. Called once when playing turns true while no player is
     * attached, as for a member still on details.
     */
    var onStart: ((Long) -> Unit)? = null

    /** Told "Helga left" when members leave and the rest go on. */
    var onLeft: ((String) -> Unit)? = null

    /**
     * Told when it ends, or the server no longer knows it, while this device is in it and did not
     * leave or end it: "Helga ended Watch Together" when another profile ended it for all, else
     * null.
     */
    var onEnded: ((String?) -> Unit)? = null

    /** The server's clock less this device's, in milliseconds. */
    var offsetMs = 0L
        private set

    private var output: VideoOutput? = null

    /** Whether the stream in play is a transcode, read at each correction as quality can change. */
    private var transcoding: () -> Boolean = { false }
    private var startRequested = false
    private var bestTrip = Long.MAX_VALUE
    // The latest round trip of a request that was not held, reported so the server leads no
    // further ahead than this device needs.
    private var latestTrip: Int? = null
    private var sampled = 0
    // Until this moment, the player is meeting a change or settling after a seek; no correction.
    private var dueAt = 0L

    /** This device is in one, alone or not; play, pause and seek go through it. */
    val inSync: Boolean
        get() = current != null

    /** In one no member has played yet. */
    val lobby: Boolean
        get() = current?.started == false

    /** "Watch Together · 3 here". */
    val lobbyHeading: String
        get() = "Watch Together · ${current?.members?.size ?: 0} here"

    /** A lobby chip per member, earliest first, this device's as "You". */
    val chips: List<String>
        get() = current?.members.orEmpty().map { if (it.thisDevice == true) "You" else it.name }

    /** "In sync with Helga and Jason", or "Watch Together" alone in it. */
    val syncLabel: String
        get() =
            others().let { if (it.isEmpty()) "Watch Together" else "In sync with ${joined(it)}" }

    /** Closing the player asks first while others are in it. */
    val asksOnLeave: Boolean
        get() = others().isNotEmpty()

    /** "Helga is still watching Dune.", "Helga and Jason are still watching Dune." */
    val leavingBody: String
        get() {
            val others = others()
            val verb = if (others.size == 1) "is" else "are"
            return "${joined(others)} $verb still watching ${current?.title.orEmpty()}."
        }

    /** "Helga paused", while another member's pause holds. */
    val pausedNotice: String?
        get() {
            val c = current ?: return null
            if (c.playing || c.pausedById == profileId) return null
            return c.pausedByName?.let { "$it paused" }
        }

    /** "Join Helga", naming its earliest member, while this device is in none on this title. */
    val joinLabel: String?
        get() {
            if (current != null) return null
            return invite?.members?.firstOrNull()?.let { "Join ${name(it)}" }
        }

    /**
     * The shared position at a moment on this device's clock: as of the latest change, run on from
     * its instant while playing.
     */
    fun sharedPositionMs(at: Long = now()): Long {
        val c = current ?: return 0
        val since = at + offsetMs - c.effectiveAtMs
        return c.effectivePositionMs + if (c.playing) maxOf(0, since) else 0
    }

    /**
     * Details polls the title every 5 seconds until this profile is in one, then samples the clock
     * and holds a poll for each change, in the player too, while a second loop corrects drift. Runs
     * until cancelled.
     */
    suspend fun run() = coroutineScope {
        val corrections = launch {
            while (isActive) {
                delay(1_000)
                output?.let { correct(it) }
            }
        }
        while (isActive) {
            when {
                current == null -> {
                    refresh()
                    delay(5_000)
                }
                sampled < SAMPLES -> {
                    sampled++
                    poll()
                }
                else -> {
                    val version = current?.version
                    val began = now()
                    val answered = poll(held = true)
                    // A hold that ran out is asked again at once: a change in the gap would be
                    // heard late. A failure, or an answer that came back unchanged and quick,
                    // waits.
                    if (current?.version == version && !(answered && now() - began >= HELD_MS)) {
                        delay(1_000)
                    }
                }
            }
        }
        corrections.cancel()
    }

    suspend fun refresh() {
        val page =
            runCatching { api.call { together.listWatchTogethers(itemId = itemId) } }.getOrNull()
                ?: return
        val open = page.items.filter { it.status != WatchTogetherStatus.ended }
        open.firstOrNull(::isMember)?.let(::receive)
        invite = if (current == null) open.firstOrNull { !isMember(it) } else null
    }

    suspend fun open() = act { together.openWatchTogether(WatchTogetherInput(itemId)) }

    /**
     * Opens one from the session playing on another device of the profile, at that session's
     * position; false when the server would not. This device's player is open, so the start opens
     * none.
     */
    suspend fun open(fromSessionId: String): Boolean {
        onStart = null
        act { together.openWatchTogether(WatchTogetherInput(itemId, fromSessionId)) }
        return current != null
    }

    /**
     * Joins the one another device of the profile opened from this device's session, and plays for
     * every member from where this device is, in the player it has open.
     */
    suspend fun join(id: String, positionMs: Long): Boolean {
        onStart = null
        act { together.joinWatchTogether(id) }
        if (!inSync) return false
        send(true, positionMs)
        return inSync
    }

    suspend fun join() {
        val id = invite?.id ?: return
        act { together.joinWatchTogether(id) }
    }

    /**
     * Takes this device out, or with [ScopeLeaveWatchTogether.everyone] ends it for every member. A
     * failed request still leaves, since the server drops a member that no longer polls.
     */
    suspend fun leave(scope: ScopeLeaveWatchTogether) {
        val id = current?.id ?: return
        end()
        runCatching { api.call { together.leaveWatchTogether(id, scope) } }
    }

    /**
     * One poll: a quick one samples the clock, a held one waits for the next change. Whether the
     * server answered.
     */
    suspend fun poll(held: Boolean = false): Boolean {
        val c = current ?: return false
        return try {
            val sent = now()
            val next = api.call {
                together.getWatchTogether(c.id, if (held) c.version else null, latestTrip)
            }
            if (!held) clock(next, sent)
            receive(next)
            true
        } catch (e: Exception) {
            // Gone means ended; any other failure waits for the next poll.
            if (ApiError.from(e)?.status == 404) endedElsewhere(null)
            false
        }
    }

    /** The player this device shows; it is brought to the shared state at once. */
    fun attach(output: VideoOutput, transcoding: () -> Boolean = { false }) {
        this.output = output
        this.transcoding = transcoding
        current?.let(::follow)
    }

    fun detach() {
        output = null
    }

    /** Plays for every member, each one's player opening if it has none, at one instant. */
    suspend fun play() = send(true, position())

    /** Pauses here at once and for the others at the instant it takes effect. */
    suspend fun pause() {
        val at = position()
        output?.pause()
        send(false, at)
    }

    suspend fun seek(ms: Long) {
        output?.seek(ms)
        send(current?.playing ?: false, ms)
    }

    private fun position() = output?.positionMs ?: sharedPositionMs()

    private suspend fun send(playing: Boolean, positionMs: Long) {
        val id = current?.id ?: return
        val sent = now()
        act {
            together
                .setWatchTogetherState(
                    id,
                    WatchTogetherStateInput(playing, maxOf(0, positionMs)),
                    latestTrip,
                )
                .also { clock(it, sent) }
        }
    }

    private suspend fun act(request: Api.() -> WatchTogether) {
        try {
            receive(api.call(request))
            error = null
        } catch (e: Exception) {
            error = AppError.from(e, AppError.SignedOut).message
        }
    }

    /** The server's clock as of the round trip's midpoint, from the quickest round trip yet. */
    private fun clock(answer: WatchTogether, sent: Long) {
        val trip = now() - sent
        latestTrip = trip.toInt()
        if (trip >= bestTrip) return
        bestTrip = trip
        offsetMs = answer.serverTimeMs - sent - trip / 2
    }

    /**
     * An answer older than one already applied is dropped: polls and actions overlap, and `version`
     * orders them. One without this device in it has been left, as by playing another title here.
     */
    private fun receive(next: WatchTogether) {
        val c = current
        val same = c != null && c.id == next.id
        if (same && next.version < c!!.version) return
        if (next.status == WatchTogetherStatus.ended) {
            val by = next.endedByName?.takeIf { next.endedById != profileId }
            return endedElsewhere(by?.let { "$it ended Watch Together" })
        }
        if (!isMember(next)) return end()
        if (same) {
            val left = c!!.members.filter { m -> next.members.none { key(it) == key(m) } }
            if (left.isNotEmpty()) onLeft?.invoke("${joined(left.map(::name))} left")
        }
        current = next
        invite = null
        follow(next)
    }

    /**
     * Opens the player when playing turns true without one; otherwise has the player apply the
     * state at its instant, or at once if that has passed.
     */
    private fun follow(state: WatchTogether) {
        if (!state.started) return
        if (!state.playing) startRequested = false
        val output = output
        if (output == null) {
            if (state.playing && !startRequested) {
                startRequested = true
                onStart?.invoke(sharedPositionMs())
            }
            return
        }
        val wait = state.effectiveAtMs - (now() + offsetMs)
        if (wait > 0) {
            output.schedule(state.playing, state.effectivePositionMs, wait)
            dueAt = now() + wait
            return
        }
        dueAt = 0
        if (state.playing && output.isPaused) output.play()
        if (!state.playing && !output.isPaused) output.pause()
        correct(output, force = true)
    }

    /**
     * Seeks only beyond the drift allowance and never while buffering, when the shared position
     * runs on ahead of a player still catching up to the last seek.
     */
    private fun correct(output: VideoOutput, force: Boolean = false) {
        val c = current ?: return
        if (!c.started || output.isBuffering) return
        if (now() < dueAt + if (force) 0L else SETTLE_MS) return
        if (!force && (!c.playing || output.isPaused)) return
        val shared = sharedPositionMs()
        if (abs(output.positionMs - shared) <= if (transcoding()) TRANSCODE_DRIFT_MS else DRIFT_MS)
            return
        output.seek(shared)
        dueAt = now()
    }

    private fun end() {
        current = null
        startRequested = false
    }

    private fun endedElsewhere(notice: String?) {
        val was = current != null
        end()
        if (was) onEnded?.invoke(notice)
    }

    private fun isMember(t: WatchTogether) = t.members.any { it.thisDevice == true }

    /** The other members' names, earliest first. */
    private fun others() =
        current?.members.orEmpty().filter { it.thisDevice != true }.map(::name).distinct()

    /** A member's name; the profile's own other device by that device's name. */
    private fun name(m: WatchTogetherMember) =
        if (m.accountId == profileId) m.deviceName else m.name

    private fun key(m: WatchTogetherMember) = m.accountId to m.deviceName

    companion object {
        /** A playing player this far from the shared position seeks to it. */
        const val DRIFT_MS = 500L
        /** A transcode's seek flushes its buffer and can restart the encoder, so it drifts more. */
        const val TRANSCODE_DRIFT_MS = 3_000L
        /** Quick answers sampled for the clock before polls are held. */
        const val SAMPLES = 3
        /** A held poll answered unchanged after at least this long ran out its hold. */
        const val HELD_MS = 1_000L
        /** After a change or a correcting seek, the player is left this long before the next. */
        const val SETTLE_MS = 3_000L
    }
}

/**
 * The open Watch Togethers the profile finds on any title, for the banner that offers to join one.
 * A dismissal holds while the app runs.
 */
class WatchTogetherInvites(private val api: Api) {
    private var open by mutableStateOf(emptyList<WatchTogether>())
    private val dismissed = mutableStateListOf<String>()

    /** The newest one this device is not in and has not dismissed. */
    val banner: WatchTogether?
        get() = open.firstOrNull { t ->
            t.id !in dismissed && t.members.none { it.thisDevice == true }
        }

    /** A failure keeps what was last read. */
    suspend fun refresh() {
        val page = runCatching { api.call { together.listWatchTogethers() } }.getOrNull() ?: return
        open = page.items.filter { it.status != WatchTogetherStatus.ended }
    }

    fun dismiss(id: String) {
        dismissed += id
    }

    /** Null once joined, else why not. */
    suspend fun join(t: WatchTogether): String? =
        try {
            api.call { together.joinWatchTogether(t.id) }
            refresh()
            null
        } catch (e: Exception) {
            AppError.from(e, AppError.SignedOut).message
        }

    /** "Helga started a Watch Together for Dune. Jason and Wren joined." */
    fun text(t: WatchTogether): String {
        val started = "${t.members.first().name} started a Watch Together for ${t.title}."
        val rest = t.members.drop(1).map { it.name }
        return if (rest.isEmpty()) started else "$started ${joined(rest)} joined."
    }
}
