package enterprises.legitimate.rabbitears.kit

import kotlin.math.abs

/**
 * How a TV remote moves a scrub target. A press moves one step, or more when it comes the same way
 * within [QUICK_GAP_MS] of the last, up to [MAX_STEPS]. A press held past [HOLD_DELAY_MS] scans
 * each [SCAN_INTERVAL_MS] by a fixed ramp that ignores the step. Rewind and Fast forward (`media`)
 * move at least [MEDIA_STEPS] steps and scan from stage 2. Times are milliseconds on one clock;
 * positions are milliseconds.
 */
class RemoteScrub(private val backSeconds: Int = 10, private val forwardSeconds: Int = 10) {
    enum class Direction {
        Back,
        Forward,
    }

    data class Stage(val number: Int, val moveSeconds: Int, val speed: String)

    private class Hold(val direction: Direction, val began: Long, val media: Boolean) {
        var released = false
        var halted = false
    }

    private class Click(val direction: Direction, val time: Long, val steps: Int)

    private var hold: Hold? = null
    private var last: Click? = null
    private var duration = 0L

    /** The pending position; null when not scrubbing. */
    var target: Long? = null
        private set

    private var origin = 0L

    /** Whether playback was running when the scrub began, which cancelling leaves as it was. */
    var playingBefore = true
        private set

    /**
     * A press at [at]. The first one while idle starts a scrub from [position]; returns the new
     * target. Call [scan] on each tick while held, and [release] when the key goes up.
     */
    fun press(
        direction: Direction,
        at: Long,
        position: Long,
        duration: Long,
        media: Boolean = false,
        playing: Boolean = true,
    ): Long {
        if (target == null) {
            origin = position
            this.duration = duration
            playingBefore = playing
        }
        val least = if (media) MEDIA_STEPS else 1
        val prior = last
        val quick = prior != null && prior.direction == direction && at - prior.time <= QUICK_GAP_MS
        val steps = minOf(MAX_STEPS, maxOf(least, if (quick) prior!!.steps + 1 else 1))
        last = Click(direction, at, steps)
        hold = Hold(direction, at, media)
        return moveTo(signed(steps * seconds(direction), direction))
    }

    fun release() {
        hold?.released = true
    }

    /**
     * The target after this tick's scan move; null before the scan starts, or once released or
     * halted.
     */
    fun scan(at: Long): Long? {
        val held = hold ?: return null
        val stage = scanning(at) ?: return null
        val next = moveTo(signed(stage.moveSeconds, held.direction))
        if (next <= 0 || next >= duration) held.halted = true
        return next
    }

    fun scanning(at: Long): Stage? {
        val held = hold ?: return null
        if (held.released || held.halted) return null
        return stage(at - held.began, if (held.media) 2 else 1)
    }

    /** Seconds the next quick press would move, once presses are growing. */
    fun nextStep(at: Long): Int? {
        val click = last ?: return null
        if (
            target == null ||
                click.steps <= 1 ||
                at - click.time > QUICK_GAP_MS ||
                scanning(at) != null
        )
            return null
        return signed(minOf(MAX_STEPS, click.steps + 1) * seconds(click.direction), click.direction)
    }

    /** Commits: the position to seek to, or null when not scrubbing. */
    fun confirm(): Long? = target.also { end() }

    /** Cancels: the position the scrub began at, or null when not scrubbing. */
    fun cancel(): Long? = target?.let { origin }.also { end() }

    private fun end() {
        target = null
        hold = null
        last = null
    }

    private fun moveTo(deltaSeconds: Int): Long {
        val next = ((target ?: origin) + deltaSeconds * 1000L).coerceIn(0, maxOf(0, duration))
        target = next
        return next
    }

    private fun seconds(direction: Direction) =
        if (direction == Direction.Back) backSeconds else forwardSeconds

    private fun signed(seconds: Int, direction: Direction) =
        if (direction == Direction.Back) -seconds else seconds

    companion object {
        const val HOLD_DELAY_MS = 500L
        const val SCAN_INTERVAL_MS = 250L
        const val QUICK_GAP_MS = 600L
        const val MAX_STEPS = 6
        const val MEDIA_STEPS = 3

        /** Each from the milliseconds held it starts at. */
        private val STAGES =
            listOf(
                500L to Stage(1, 10, "40 s a second"),
                2_000L to Stage(2, 30, "2 min a second"),
                4_000L to Stage(3, 60, "4 min a second"),
                8_000L to Stage(4, 150, "10 min a second"),
            )

        /** The scan stage for a key held [heldMs], at least [least]; null before it scans. */
        fun stage(heldMs: Long, least: Int = 1): Stage? {
            val reached = STAGES.lastOrNull { it.first <= heldMs }?.second ?: return null
            return if (reached.number >= least) reached else STAGES[least - 1].second
        }

        /** "40 s", "1 min", "2 min 30 s". */
        fun amount(seconds: Int): String {
            val whole = abs(seconds)
            val (minutes, secs) = whole / 60 to whole % 60
            return when {
                minutes == 0 -> "$secs s"
                secs == 0 -> "$minutes min"
                else -> "$minutes min $secs s"
            }
        }

        /** "+1:00", "-0:30". */
        fun total(seconds: Int): String =
            (if (seconds < 0) "-" else "+") + Format.clock(abs(seconds).toLong())
    }
}
