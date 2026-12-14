package enterprises.legitimate.rabbitears.kit

/** The waits between tries of a failing loop: [FIRST], doubling up to [LONGEST]. */
object Backoff {
    const val FIRST = 1_000L
    const val LONGEST = 30_000L

    fun next(wait: Long) = minOf(wait * 2, LONGEST)
}
