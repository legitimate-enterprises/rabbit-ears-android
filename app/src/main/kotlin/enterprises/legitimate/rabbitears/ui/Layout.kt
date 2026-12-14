package enterprises.legitimate.rabbitears.ui

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Widest a column of reading or of form fields grows before it stops filling the window. */
object Layout {
    val READING_MAX = 720.dp
    val FORM_MAX = 480.dp
}

/** Tile widths by window class; a grid's is the narrowest a column may be. */
object TileSizes {
    fun posterGrid(wide: Boolean): Dp = if (wide) 136.dp else 104.dp

    fun videoGrid(wide: Boolean): Dp = if (wide) 240.dp else 168.dp

    /** A poster in a details page's strip of people, neighbors and collections. */
    fun detailsSmall(wide: Boolean): Dp = if (wide) 112.dp else 84.dp

    /** A poster in a details page's strip of seasons and occasions. */
    fun detailsStrip(wide: Boolean): Dp = if (wide) 140.dp else 104.dp
}

/** Width over height of the artwork shapes. */
object Aspect {
    const val POSTER = 2f / 3f
    const val WIDE = 16f / 9f
    const val SQUARE = 1f
}
