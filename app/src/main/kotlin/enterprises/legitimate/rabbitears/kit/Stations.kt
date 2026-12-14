package enterprises.legitimate.rabbitears.kit

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.sqlite.SQLiteConnection
import enterprises.legitimate.rabbitears.api.models.CapabilitySnapshot
import enterprises.legitimate.rabbitears.api.models.PlaybackPlatform
import enterprises.legitimate.rabbitears.api.models.PlaybackStream
import enterprises.legitimate.rabbitears.api.models.PlaylistKind
import enterprises.legitimate.rabbitears.api.models.Station
import enterprises.legitimate.rabbitears.api.models.StationInput
import enterprises.legitimate.rabbitears.api.models.StationOnAir
import enterprises.legitimate.rabbitears.api.models.StationOrder
import enterprises.legitimate.rabbitears.api.models.StationPlaybackRequest
import enterprises.legitimate.rabbitears.api.models.StationProgram
import enterprises.legitimate.rabbitears.api.models.StationStatus
import enterprises.legitimate.rabbitears.api.models.StationTimeRange
import enterprises.legitimate.rabbitears.api.models.StationTiming
import enterprises.legitimate.rabbitears.api.models.StationVisibility
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The program's name: a movie with its edition, an episode after its show, a song, a video. */
val StationProgram.title: String
    get() =
        song?.title
            ?: video?.title
            ?: Editions.titled(
                listOfNotNull(show, item).joinToString(" · ") { Catalog.title(it) },
                editionName,
            )

/** The station lines tiles, pages and the player share; the client computes no schedule. */
object Stations {
    /** `4:00 PM` in [zone], the server's, and the device's locale. */
    fun time(at: OffsetDateTime, zone: ZoneId, locale: Locale): String =
        at.atZoneSameInstant(zone)
            .format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale))

    /**
     * `On now: X` and `Next: Y at 4:00 PM`, `Up next at 4:00 PM: Y` between programs, or `Back
     * Friday at 10:00 PM` off schedule. A music station's next has no time: songs follow at once.
     */
    fun caption(
        onAir: StationOnAir,
        kind: PlaylistKind,
        zone: ZoneId,
        locale: Locale = Locale.getDefault(),
    ): List<String> {
        val next = onAir.next
        val nextLine = next?.let {
            if (kind == PlaylistKind.music) "Next: ${it.title}"
            else "Next: ${it.title} at ${time(it.startsAt, zone, locale)}"
        }
        val lines =
            when (onAir.status) {
                StationStatus.on_air ->
                    listOfNotNull(onAir.now?.let { "On now: ${it.title}" }, nextLine)
                StationStatus.between_programs ->
                    listOfNotNull(
                        next?.let { "Up next at ${time(it.startsAt, zone, locale)}: ${it.title}" },
                    )
                StationStatus.off_schedule ->
                    listOfNotNull(
                        next?.let {
                            val day =
                                it.startsAt
                                    .atZoneSameInstant(zone)
                                    .dayOfWeek
                                    .getDisplayName(TextStyle.FULL, locale)
                            "Back $day at ${time(it.startsAt, zone, locale)}"
                        },
                    )
                StationStatus.unknown_default_open_api -> return emptyList()
            }
        return lines.ifEmpty { listOf("Nothing scheduled") }
    }

    /** Home's On now tile names a station with its kind: `Movies: Marvel`. */
    fun onNowName(station: Station): String {
        val kind =
            when (station.kind) {
                PlaylistKind.movies -> "Movies"
                PlaylistKind.tv -> "TV"
                PlaylistKind.music -> "Music"
                PlaylistKind.youtube -> "YouTube"
                PlaylistKind.unknown_default_open_api -> return station.name
            }
        return "$kind: ${station.name}"
    }

    /** What a screen reader says of that tile, which tunes in: `Watch Movies: Marvel`. */
    fun onNowLabel(station: Station): String =
        "${if (station.kind == PlaylistKind.music) "Listen to" else "Watch"} ${onNowName(station)}"

    /**
     * How far through the program on, 0 to 1, as the server answered; null with none or no length.
     */
    fun onNowFraction(onAir: StationOnAir): Double? {
        val length = onAir.now?.durationMs?.takeIf { it > 0 } ?: return null
        val position = onAir.positionMs ?: return null
        return minOf(1.0, position.toDouble() / length)
    }

    /**
     * A new station's timing: the hour for movies, the half hour for tv, back to back for music and
     * youtube; none for a kind this app does not know.
     */
    fun timing(kind: PlaylistKind): StationTiming? =
        when (kind) {
            PlaylistKind.movies -> StationTiming.hour
            PlaylistKind.tv -> StationTiming.half_hour
            PlaylistKind.music,
            PlaylistKind.youtube -> StationTiming.continuous
            PlaylistKind.unknown_default_open_api -> null
        }

    fun timingName(timing: StationTiming): String =
        when (timing) {
            StationTiming.continuous -> "Back to back"
            StationTiming.half_hour -> "On the hour or half hour"
            StationTiming.hour -> "On the hour"
            StationTiming.unknown_default_open_api -> ""
        }

    /** Asked once the owner saves a station or changes what it plays. */
    const val RESCHEDULE_ANSWERS =
        "Now: what is on finishes, then the new schedule starts. Later: what is scheduled " +
            "plays out, and the change follows as the schedule is extended."
}

/**
 * The stations the active profile may see, read from the replica at [now], and the owner's edits to
 * them, queued. The server writes every schedule, order and program; this reads them and what is
 * on. Kids write nothing; the server refuses their queued writes.
 */
class StationsModel(
    val api: Api,
    private val replica: Replica,
    private val queue: ActionQueue,
    val profileId: String,
    private val now: () -> Instant = Instant::now,
    /** Whose days and hours a schedule's days, ranges and dates are: the server's. */
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val sleep: suspend (Instant) -> Unit = {
        delay(maxOf(0, Duration.between(Instant.now(), it).toMillis()))
    },
) {
    var stations by mutableStateOf<List<Station>>(emptyList())
        private set

    var loaded by mutableStateOf(false)
        private set

    var error by mutableStateOf<String?>(null)
        private set

    /** A refused save's messages by the field each names, as `name`; only what is checked here. */
    var fieldErrors by mutableStateOf<Map<String, String>>(emptyMap())
        private set

    /** The one pending wake at a program's start or end, and when it is due. */
    private var wakeAt: Instant? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    fun of(kind: PlaylistKind) = stations.filter { it.kind == kind }

    /**
     * The stations of [kind] the profile owns and may add to: one on rules plays what they match.
     */
    fun mine(kind: PlaylistKind) = of(kind).filter { it.mine == true && it.smart != true }

    /** A new private station of [kind], continuous and in order, with its own empty contents. */
    suspend fun create(name: String, kind: PlaylistKind): Station? =
        save(null, StationForm(kind = kind).also { it.name = name }.input)

    /** Reads one kind's stations, or every station without [kind]. */
    suspend fun load(kind: PlaylistKind? = null) {
        val read = read(kind = kind)
        if (read != null)
            stations = if (kind == null) read else stations.filter { it.kind != kind } + read
        if (read != null || error != null) loaded = true
    }

    /** One station, read again, replacing its copy; null when unseen, and gone from [stations]. */
    suspend fun get(id: String): Station? {
        val read = read(id = id) ?: return null
        val fresh = read.firstOrNull()
        if (fresh != null) replace(fresh) else stations = stations.filter { it.id != id }
        return fresh
    }

    /**
     * The programs that overlap [date] in the server's zone, by start; null when the station is not
     * the profile's to see or could not be read.
     */
    suspend fun schedule(id: String, date: LocalDate): List<StationProgram>? {
        val zone = zone()
        return read { db, _ -> StationRows.schedule(db, id, profileId, date, zone) }
    }

    /**
     * Makes a station, or replaces station [id], queued: it reads back at once, offline too; null
     * when it has no name or the write could not be queued. A range equal to one the station has
     * keeps its id. The server's refusal arrives as the queue's notice.
     */
    suspend fun save(id: String?, input: StationInput): Station? {
        fieldErrors = emptyMap()
        if (input.name.isBlank()) return null
        val stored = id?.let { read(id = it)?.firstOrNull() }
        val saved = id ?: newId()
        val sent = input.copy(times = identified(input.times.orEmpty(), stored?.times.orEmpty()))
        val queued = write {
            if (id != null) queue.replaceStation(id, sent, stored, profileId)
            else queue.createStation(saved, newId(), sent, profileId)
        }
        if (!queued) return null
        val station = read(id = saved)?.firstOrNull() ?: return null
        replace(station)
        return station
    }

    /** Queued: gone here at once, and from the server when the queue reaches it. */
    suspend fun delete(station: Station): Boolean = write {
        queue.deleteStation(station.id, profileId)
        stations = stations.filter { it.id != station.id }
    }

    /**
     * Reschedule now, queued: the new schedule arrives once the server has made it; until then the
     * station reads as it stood. Null when it could not be queued.
     */
    suspend fun reschedule(station: Station): Station? {
        if (!write { queue.rescheduleStation(station.id, profileId) }) return null
        return get(station.id)
    }

    private fun newId() = ClientErrors.uuid7(now().toEpochMilli())

    private suspend fun read(kind: PlaylistKind? = null, id: String? = null): List<Station>? {
        val zone = zone()
        val read = read { db, at -> StationRows.stations(db, profileId, kind, id, at, zone) }
        wake(read.orEmpty())
        return read
    }

    /**
     * What is on changes when a program starts or ends, which commits nothing; the soonest such
     * moment among [read] moves the stations count once, so every screen showing them reads them
     * again.
     */
    private fun wake(read: List<Station>) {
        val at = now()
        val next =
            read
                .flatMap { listOfNotNull(it.onAir.now, it.onAir.next) }
                .flatMap { listOf(it.startsAt.toInstant(), it.endsAt.toInstant()) }
                .filter { it > at }
                .minOrNull() ?: return
        synchronized(this) {
            if (wakeAt?.let { next < it } == false) return
            wakeAt = next
        }
        scope.launch {
            sleep(next)
            synchronized(this@StationsModel) { if (wakeAt == next) wakeAt = null }
            replica.elapsed(Replica.Group.Stations)
        }
    }

    private fun replace(fresh: Station) {
        stations =
            if (stations.any { it.id == fresh.id })
                stations.map { if (it.id == fresh.id) fresh else it }
            else stations + fresh
    }

    /**
     * Null, and [error] set, when the replica could not be read; null alone before its first
     * snapshot.
     */
    private suspend fun <T> read(body: (SQLiteConnection, Instant) -> T): T? {
        val at = now()
        return try {
            replica.read { body(it, at) }.also { error = null }
        } catch (e: Replica.Failure.Empty) {
            null
        } catch (e: Exception) {
            error = AppError.from(e).message
            null
        }
    }

    private suspend fun write(block: suspend () -> Unit): Boolean =
        try {
            block()
            error = null
            true
        } catch (e: Exception) {
            error = AppError.from(e, AppError.SignedOut).message
            false
        }

    /**
     * Each range takes the id of an equal one in [stored], each such id once, and the rest new ids,
     * as the server keeps a range's id.
     */
    private fun identified(
        ranges: List<StationTimeRange>,
        stored: List<StationTimeRange>,
    ): List<StationTimeRange> {
        val free = stored.toMutableList()
        fun same(a: StationTimeRange, b: StationTimeRange) =
            StationRows.minutes(a.from) == StationRows.minutes(b.from) &&
                StationRows.minutes(a.to) == StationRows.minutes(b.to)
        return ranges.map { range ->
            val at = free.indexOfFirst { it.id != null && same(it, range) }
            range.copy(id = if (at >= 0) free.removeAt(at).id else newId())
        }
    }
}

/** The station editor: values and the request they become. */
class StationForm(
    private val station: Station? = null,
    kind: PlaylistKind = PlaylistKind.movies,
) {
    var name by mutableStateOf(station?.name.orEmpty())
    /** Chosen when the station is made and fixed after. */
    var kind by mutableStateOf(station?.kind ?: kind)
    var order by mutableStateOf(station?.order ?: StationOrder.playlist)
    /** server is the admin's to set and shows read-only. */
    var visibility by mutableStateOf(station?.visibility ?: StationVisibility.private)
    var timing by mutableStateOf(station?.timing ?: Stations.timing(kind))
    var continuous by
        mutableStateOf(station == null || station.days.isEmpty() && station.times.isEmpty())
    var days by mutableStateOf(station?.days.orEmpty().toSet())
    var times by mutableStateOf(station?.times.orEmpty())

    val ready: Boolean
        get() = name.isNotBlank()

    /** A new station's kind, with that kind's timing. */
    fun choose(kind: PlaylistKind) {
        this.kind = kind
        timing = Stations.timing(kind)
    }

    /**
     * Never names a playlist: a new station makes its own and an old one keeps its. Continuous
     * sends empty days and times, since an absent field would keep the old ones.
     */
    val input: StationInput
        get() =
            StationInput(
                name.trim(),
                order = order.takeUnless { it == StationOrder.unknown_default_open_api },
                visibility =
                    when (visibility) {
                        StationVisibility.private -> StationInput.Visibility.`private`
                        StationVisibility.household -> StationInput.Visibility.household
                        // The server answers 403 to a visibility on a server station.
                        StationVisibility.server,
                        StationVisibility.unknown_default_open_api -> null
                    },
                timing = timing?.takeUnless { it == StationTiming.unknown_default_open_api },
                days = if (continuous) emptySet() else days,
                times = if (continuous) emptyList() else times,
                kind =
                    kind.takeIf {
                        station == null && kind != PlaylistKind.unknown_default_open_api
                    },
            )

    fun addRange() {
        times = times + StationTimeRange("18:00", "22:00")
    }

    fun removeRange(index: Int) {
        times = times.filterIndexed { i, _ -> i != index }
    }
}

/**
 * Tunes in to one station and keeps it tuned: what is on plays at its live position, and when it
 * ends, or off the air when the next program is due, [tune]'s cue runs so the player asks again. A
 * live stream plays on through programs and idents, so there only what is on is read. Both players
 * share it. [read] is what is on as the replica holds it, null when the station cannot be read.
 */
class StationTuner(
    private val api: Api,
    val station: Station,
    private val scope: CoroutineScope,
    private val read: suspend () -> StationOnAir?,
    private val clock: () -> Instant = Instant::now,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    /** What is on, as the last answer said; off the air, why and what is next. */
    var onAir by mutableStateOf(station.onAir)
        private set

    private var timer: Job? = null
    private var due: Pair<OffsetDateTime, suspend () -> Unit>? = null

    /**
     * Asks for playback: the stream of what is on, or null when nothing is, with [onAir] saying
     * why. [cue] runs once at the program's end or, off the air, at resumesAt; with none scheduled,
     * never. [live] asks for the station's one continuous stream, which has no such end. Any other
     * refusal throws; one from a server that failed or could not be reached runs [again] in a few
     * seconds.
     */
    suspend fun tune(
        snapshot: CapabilitySnapshot,
        audioTrackId: String? = null,
        subtitleTrackId: String? = null,
        live: Boolean = false,
        /** Set for a stream that plays on another device: `chromecast` for a receiver. */
        platform: PlaybackPlatform? = null,
        again: suspend () -> Unit,
        cue: suspend () -> Unit,
    ): PlaybackStream? {
        cancel()
        val request =
            StationPlaybackRequest(
                snapshot,
                audioTrackId,
                subtitleTrackId,
                platform,
                live.takeIf { it },
            )
        val tuned =
            try {
                api.call {
                    stations.startStationPlayback(
                        stationId = station.id,
                        stationPlaybackRequest = request,
                    )
                }
            } catch (e: Exception) {
                val error = ApiError.from(e)
                if (error?.code != "off_air") {
                    if (e !is CancellationException && (error?.status ?: 500) >= 500)
                        at(clock().plusSeconds(5).atOffset(ZoneOffset.UTC), again)
                    throw e
                }
                // The refusal says only when; the station says whether between programs or off.
                onAir =
                    runCatching { read() }.getOrNull()?.takeIf { it.status != StationStatus.on_air }
                        ?: StationOnAir(StationStatus.off_schedule, emptyList())
                error.resumesAt?.let { at(it, cue) }
                return null
            }
        onAir = tuned.onAir
        if (tuned.stream.live == true) follow() else tuned.onAir.now?.let { at(it.endsAt, cue) }
        return tuned.stream
    }

    /**
     * At the end of what is on, or the start of what is next, reads the station and waits again. A
     * station that cannot be read is read again in a minute.
     */
    private fun follow(time: OffsetDateTime? = onAir.now?.endsAt ?: onAir.next?.startsAt) {
        at(time ?: return) {
            val read = runCatching { read() }.getOrNull()
            read?.let { onAir = it }
            if (read != null) follow() else follow(clock().plusSeconds(60).atOffset(ZoneOffset.UTC))
        }
    }

    /**
     * Returns once the program on at last word is over by its schedule; with none on, a second
     * later, so a stream that keeps ending between programs is not asked for in a loop.
     */
    suspend fun programOver() {
        sleep(onAir.now?.let { until(it.endsAt) } ?: MIN_WAIT_MS)
    }

    /** How far into its slot the program on is by the clock, which is where a live stream is. */
    fun elapsedMs(): Long =
        onAir.now?.let { maxOf(0, Duration.between(it.startsAt.toInstant(), clock()).toMillis()) }
            ?: 0

    /** At least a second, so a clock ahead of the server's never asks in a loop. */
    private fun until(time: OffsetDateTime) =
        maxOf(MIN_WAIT_MS, Duration.between(clock(), time.toInstant()).toMillis())

    /** Stops waiting; nothing more is asked. */
    fun cancel() {
        timer?.cancel()
        timer = null
        due = null
    }

    /**
     * Arms the wait again for the same instant, as the app comes back to the foreground, where a
     * wait the device slept through may come late.
     */
    fun resume() {
        due?.let { (time, cue) -> at(time, cue) }
    }

    private companion object {
        const val MIN_WAIT_MS = 1_000L
    }

    private fun at(time: OffsetDateTime, cue: suspend () -> Unit) {
        timer?.cancel()
        due = time to cue
        val wait = until(time)
        // Started once held, so the cue's own tune does not cancel the job running it.
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                sleep(wait)
                timer = null
                due = null
                cue()
            }
        timer = job
        job.start()
    }
}
