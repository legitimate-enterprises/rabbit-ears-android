package enterprises.legitimate.rabbitears.kit

/** The server's profile colors, the only ones it accepts. */
object ProfileColors {
    val PALETTE =
        listOf(
            "#3C4170",
            "#2E6B5B",
            "#6B3A2E",
            "#5B4A8A",
            "#8A5A2B",
            "#2E5B8A",
            "#6B2E5A",
            "#4A6B2E",
        )

    /** The opaque ARGB of a `#RRGGBB` color; the first palette color when it is absent or bad. */
    fun argb(hex: String?): Long =
        0xFF000000 or
            (hex?.removePrefix("#")?.takeIf { it.length == 6 }?.toLongOrNull(16)
                ?: PALETTE[0].removePrefix("#").toLong(16))
}
