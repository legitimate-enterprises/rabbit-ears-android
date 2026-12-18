package enterprises.legitimate.rabbitears.kit

/** What a player's scrub bar shows before its output has the media. */
object ScrubStart {
    /** The position asked for stands until the stream loads, then the output's own. */
    fun position(loaded: Boolean, askedMs: Long, outputMs: Long) = if (loaded) outputMs else askedMs

    /** The output's duration once it reports one, else the edition's runtime, else the item's. */
    fun duration(outputMs: Long, editionMs: Long?, itemMs: Long?) =
        outputMs.takeIf { it > 0 } ?: editionMs ?: itemMs ?: 0
}
