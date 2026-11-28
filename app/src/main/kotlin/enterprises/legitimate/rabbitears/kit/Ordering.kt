package enterprises.legitimate.rabbitears.kit

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.roundToInt

/** The list with the row at [from] put at [to]; a [from] outside it leaves it as it was. */
fun <T> List<T>.moved(from: Int, to: Int): List<T> {
    if (from !in indices) return this
    return toMutableList().apply { add(to.coerceIn(0, lastIndex), removeAt(from)) }
}

/**
 * A list put in an order of its own by hand, one row at a time: a drag moves the row a place per
 * [rowPx] dragged, and a screen reader's step one place. [show] takes the order to show at once;
 * [settle] is told, once a drag ends or a step is taken, where the row was before, for the server
 * to hear of a row that now sits elsewhere. [begin] runs as each starts.
 */
class Ordering<T>(
    private val key: (T) -> String,
    private val rowPx: Float,
    private val shown: () -> List<T>,
    private val show: (List<T>) -> Unit,
    private val begin: () -> Unit,
    private val settle: (row: T, from: Int) -> Unit,
) {
    /** The key of the row under the finger. */
    var dragged by mutableStateOf<String?>(null)
        private set

    /** How far the dragged row sits from its place, in pixels. */
    var offset by mutableFloatStateOf(0f)
        private set

    private var startAt = 0

    fun start(row: T) {
        begin()
        dragged = key(row)
        offset = 0f
        startAt = indexOf(row)
    }

    /** At most one place per call, so a fast drag cannot skip rows it has not passed. */
    fun drag(row: T, delta: Float) {
        offset += delta
        val list = shown()
        val at = indexOf(row)
        val to = at + (offset / rowPx).roundToInt().coerceIn(-1, 1)
        if (to != at && to in list.indices) {
            show(list.moved(at, to))
            offset -= (to - at) * rowPx
        }
    }

    fun end(row: T) {
        dragged = null
        settle(row, startAt)
    }

    fun cancel(row: T) {
        dragged = null
        settle(row, indexOf(row))
    }

    fun step(row: T, by: Int) {
        begin()
        val at = indexOf(row)
        show(shown().moved(at, at + by))
        settle(row, at)
    }

    private fun indexOf(row: T) = shown().indexOfFirst { key(it) == key(row) }
}
