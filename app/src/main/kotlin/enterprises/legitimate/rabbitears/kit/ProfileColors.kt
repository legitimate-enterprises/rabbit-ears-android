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

    /**
     * The stored color, else the palette color the id's last byte picks, as the server shows it.
     */
    fun shown(id: ByteArray, color: String?) =
        color?.takeIf { it.isNotEmpty() } ?: PALETTE[(id.last().toInt() and 0xFF) % PALETTE.size]

    /** The color the server shows for a profile with none stored, from its id's last byte. */
    fun shown(id: String) = PALETTE[id.takeLast(2).toInt(16) % PALETTE.size]

    /** The opaque ARGB of a `#RRGGBB` color; the first palette color when it is absent or bad. */
    fun argb(hex: String?): Long =
        0xFF000000 or
            (hex?.removePrefix("#")?.takeIf { it.length == 6 }?.toLongOrNull(16)
                ?: PALETTE[0].removePrefix("#").toLong(16))
}
