package enterprises.legitimate.rabbitears.kit

import android.view.accessibility.CaptioningManager.CaptionStyle.EDGE_TYPE_NONE
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * The device's caption settings as CaptioningManager reports them: a value counts only when its
 * `has` flag is set, and [typeface] is null when unset. [T] is the platform's typeface.
 */
interface CaptionSource<T> {
    val fontScale: Float
    val hasForegroundColor: Boolean
    val foregroundColor: Int
    val hasBackgroundColor: Boolean
    val backgroundColor: Int
    val hasWindowColor: Boolean
    val windowColor: Int
    val hasEdgeType: Boolean
    val edgeType: Int
    val hasEdgeColor: Boolean
    val edgeColor: Int
    val typeface: T?

    /**
     * Calls [onChange] on the main thread on any caption setting change until the returned stop.
     */
    fun listen(onChange: () -> Unit): () -> Unit
}

/** How the player draws subtitle text; colors are ARGB, [edgeType] a CaptionStyle `EDGE_TYPE_`. */
data class CaptionStyle<T>(
    val foreground: Int = 0xFFFFFFFF.toInt(),
    val background: Int = 0x99000000.toInt(),
    val window: Int = 0,
    val edgeType: Int = EDGE_TYPE_NONE,
    val edgeColor: Int = 0xFF000000.toInt(),
    val typeface: T? = null,
    val fontScale: Float = 1f,
) {
    companion object {
        fun <T> of(source: CaptionSource<T>): CaptionStyle<T> {
            val default = CaptionStyle<T>()
            return with(source) {
                CaptionStyle(
                    if (hasForegroundColor) foregroundColor else default.foreground,
                    if (hasBackgroundColor) backgroundColor else default.background,
                    if (hasWindowColor) windowColor else default.window,
                    if (hasEdgeType) edgeType else default.edgeType,
                    if (hasEdgeColor) edgeColor else default.edgeColor,
                    typeface,
                    fontScale,
                )
            }
        }
    }
}

/** The current [CaptionStyle], re-read on every change while [listen]ing. */
class Captions<T>(private val source: CaptionSource<T>) {
    var style by mutableStateOf(CaptionStyle.of(source))
        private set

    fun listen(): () -> Unit = source.listen { style = CaptionStyle.of(source) }
}
