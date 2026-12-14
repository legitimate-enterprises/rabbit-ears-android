package enterprises.legitimate.rabbitears.ui

/** Material window width size class; layouts switch on it, never on device type. */
enum class WidthClass(val bottomBar: Boolean) {
    Compact(bottomBar = true),
    Medium(bottomBar = false),
    Expanded(bottomBar = false);

    /** Medium or Expanded: wider than a phone held upright. */
    val wide: Boolean
        get() = this != Compact

    companion object {
        const val MEDIUM_MIN_DP = 600
        const val EXPANDED_MIN_DP = 840

        fun of(widthDp: Int): WidthClass =
            when {
                widthDp < MEDIUM_MIN_DP -> Compact
                widthDp < EXPANDED_MIN_DP -> Medium
                else -> Expanded
            }
    }
}
