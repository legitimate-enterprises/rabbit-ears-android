package enterprises.legitimate.rabbitears.kit

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The work a launch names on its splash, in the order a launch meets it. */
enum class LaunchStage(val label: String) {
    Opening("Opening your library"),
    Updating("Updating your library"),
    Account("Checking your account"),
    Profile("Opening your profile"),
    Downloading("Downloading your library"),
    Loading("Loading movies and shows"),
    Home("Getting Home ready"),
}

/** The splash's timings, all here for tuning, in milliseconds. */
object LaunchPace {
    /** The least time a row is the current one, its slide into place included. */
    const val ROW = 200L
    /** A row's slide up one slot; no longer than [ROW], or slides overlap. */
    const val SLIDE = 150
    /** The splash's fade in. */
    const val FADE_IN = 250
    /** The splash's fade out over the screen it hands off to. */
    const val FADE_OUT = 300
    /** How long the last tick shows before the splash lifts. */
    const val SETTLE = 150L
    /** The least time a splash with no rows shows, as before the sign-in page. */
    const val BARE = 600L
    /** A renamed server's old name out and new name in. */
    const val RENAME = 150
    /** The longest the splash covers browsing; past it the screen beneath shows as it is. */
    const val PATIENCE = 15_000L
}

/**
 * The rows of one splash and how far down them the splash shows. The work reports through [begin];
 * the splash follows a row at a time through [tick].
 */
data class LaunchSteps(
    val rows: List<Row> = emptyList(),
    /** How many rows show ticked; the row after them is the current one. */
    val ticked: Int = 0,
) {
    data class Row(val stage: LaunchStage, val begun: Boolean = false, val done: Boolean = false)

    /**
     * The work of [stage] has started, so all begun before it is done. A stage not expected goes in
     * ahead of the rows not yet begun.
     */
    fun begin(stage: LaunchStage): LaunchSteps {
        if (rows.any { it.stage == stage && it.begun }) return this
        val rest = finish().rows.filter { it.stage != stage }
        val next = rest.indexOfFirst { !it.begun }.takeIf { it >= 0 } ?: rest.size
        return copy(rows = rest.take(next) + Row(stage, begun = true) + rest.drop(next))
    }

    /** All the work begun is done. */
    fun finish() = copy(rows = rows.map { if (it.begun) it.copy(done = true) else it })

    /** Adds the stages not yet listed, in order, after those that are. */
    fun expect(stages: List<LaunchStage>) =
        copy(rows = rows + stages.filter { s -> rows.none { it.stage == s } }.map { Row(it) })

    /** Ends the list at the work begun: what was only expected never ran. */
    fun end() = finish().let { it.copy(rows = it.rows.filter(Row::begun)) }

    /** The current row's work is done, so it may show ticked. */
    val canTick: Boolean
        get() = ticked < rows.size && rows[ticked].done

    fun tick() = if (canTick) copy(ticked = ticked + 1) else this

    /** Every row shows ticked. */
    val caughtUp: Boolean
        get() = ticked == rows.size

    companion object {
        fun of(vararg stages: LaunchStage) = LaunchSteps(stages.map { Row(it) })
    }
}

/**
 * Paces the splash over a launch. The launch runs as fast as it can and reports each stage here;
 * the splash ticks a row only once its work is done and it has been the current row for [row], and
 * lifts once the launch has handed off and every row shows ticked. Safe to call from any thread.
 */
class LaunchProgress(
    private val row: Long = LaunchPace.ROW,
    private val settle: Long = LaunchPace.SETTLE,
    private val bare: Long = LaunchPace.BARE,
    private val patience: Long = LaunchPace.PATIENCE,
    /** Each event's time since the splash went up, for setting [LaunchPace]. */
    private val log: (String) -> Unit = {},
) {
    var steps by mutableStateOf(LaunchSteps())
        private set

    /** The splash is up, over whatever screen the launch has reached; up from the first frame. */
    var covering by mutableStateOf(true)
        private set

    /**
     * The splash now up has faded in. What it covers is made only then: making it sooner holds the
     * main thread, and the fade with it.
     */
    var introduced by mutableStateOf(false)
        private set

    /** Counts the splashes put up, each one a new view that fades in. */
    var raised by mutableIntStateOf(0)
        private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    /** The launch has reached the screen it opens on. */
    private var handedOff = false
    private var started = now()
    /** When the current row became the current one. */
    private var currentSince = started
    private var pacing: Job? = null
    /** Counts splashes, so one's patience never lifts the next. */
    private var run = 0

    private fun now() = System.nanoTime() / 1_000_000

    private fun say(what: String) = log("$what at ${now() - started} ms")

    /** Puts the splash up over a launch expected to run [stages]. */
    @Synchronized
    fun start(stages: List<LaunchStage>) {
        run++
        steps = LaunchSteps(stages.map { LaunchSteps.Row(it) })
        handedOff = false
        // A splash already up stays as it is, faded in or not.
        if (!covering) {
            introduced = false
            raised++
        }
        covering = true
        started = now()
        currentSince = started
        say("up")
        pace()
    }

    /** The splash's view has faded in. */
    fun introduce() {
        introduced = true
    }

    /** The work of [stage] has started; said outside a splash, it is nothing. */
    @Synchronized
    fun begin(stage: LaunchStage) {
        if (!covering || handedOff) return
        val before = steps
        steps = steps.begin(stage)
        if (steps != before) say("began $stage")
        pace()
    }

    /**
     * Browsing has begun: the splash still up goes on to [stages], and one that had lifted comes
     * back for them. [patience] bounds it either way.
     */
    @Synchronized
    fun browse(stages: List<LaunchStage> = listOf(LaunchStage.Loading, LaunchStage.Home)) {
        if (covering && !handedOff) steps = steps.expect(stages) else start(stages)
        val mine = run
        scope.launch {
            delay(patience)
            synchronized(this@LaunchProgress) {
                if (run != mine || !covering) return@launch
                steps = steps.end()
                covering = false
                say("lifted out of patience")
            }
        }
    }

    /**
     * The launch has reached the screen it opens on. The splash lifts once every row begun shows
     * ticked; rows only expected are dropped.
     */
    @Synchronized
    fun handOff() {
        if (!covering || handedOff) return
        handedOff = true
        steps = steps.end()
        say("handed off")
        pace()
    }

    private fun pace() {
        if (pacing == null) pacing = scope.launch { follow() }
    }

    /**
     * Ticks each row as it comes due, then lifts. Returns when there is nothing to wait on but the
     * launch, whose next report starts it again.
     */
    private suspend fun follow() {
        while (true) {
            val wait = synchronized(this) { next() } ?: return
            delay(wait)
        }
    }

    /** Does what is due now; the time until something may be due, or null to stop following. */
    private fun next(): Long? {
        val now = now()
        if (covering && steps.canTick) {
            val due = currentSince + row
            if (now < due) return due - now
            steps = steps.tick()
            currentSince = now
            say("ticked ${steps.ticked} of ${steps.rows.size}")
            return 0
        }
        if (covering && handedOff && steps.caughtUp) {
            val due = if (steps.rows.isEmpty()) started + bare else currentSince + settle
            if (now < due) return due - now
            covering = false
            say("lifted")
        }
        pacing = null
        return null
    }
}
