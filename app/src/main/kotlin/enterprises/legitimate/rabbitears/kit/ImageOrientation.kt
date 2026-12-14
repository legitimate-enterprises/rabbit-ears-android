package enterprises.legitimate.rabbitears.kit

/** The pixels of an image, row by row, as ARGB ints. */
class Pixels(val width: Int, val height: Int, val argb: IntArray) {
    init {
        require(argb.size == width * height) { "$width x $height needs ${width * height} pixels" }
    }
}

/** What an EXIF orientation tag (1 to 8) says a photo needs to be shown upright. */
object ImageOrientation {
    /** [source] turned upright by [orientation]; one the tag does not define leaves it as is. */
    fun upright(source: Pixels, orientation: Int): Pixels {
        val w = source.width
        val h = source.height
        if (orientation !in 2..8) return source
        val turned = orientation >= 5
        val out = IntArray(source.argb.size)
        val outWidth = if (turned) h else w
        for (y in 0 until h) {
            for (x in 0 until w) {
                val (nx, ny) =
                    when (orientation) {
                        2 -> w - 1 - x to y
                        3 -> w - 1 - x to h - 1 - y
                        4 -> x to h - 1 - y
                        5 -> y to x
                        6 -> h - 1 - y to x
                        7 -> h - 1 - y to w - 1 - x
                        else -> y to w - 1 - x
                    }
                out[ny * outWidth + nx] = source.argb[y * w + x]
            }
        }
        return Pixels(outWidth, if (turned) w else h, out)
    }
}
