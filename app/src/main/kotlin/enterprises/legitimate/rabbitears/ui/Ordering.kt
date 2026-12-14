package enterprises.legitimate.rabbitears.ui

import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import enterprises.legitimate.rabbitears.R
import enterprises.legitimate.rabbitears.kit.Ordering
import enterprises.legitimate.rabbitears.ui.theme.Palette

/** Rows are a fixed height so a drag moves one place per row's height. */
private val ORDER_ROW = 64.dp

/** An [Ordering] of a screen's list, a row's height per place, calling the latest lambdas. */
@Composable
fun <T> rememberOrdering(
    key: (T) -> String,
    shown: () -> List<T>,
    show: (List<T>) -> Unit,
    begin: () -> Unit,
    settle: (row: T, from: Int) -> Unit,
): Ordering<T> {
    val rowPx = with(LocalDensity.current) { ORDER_ROW.toPx() }
    val latestShown by rememberUpdatedState(shown)
    val latestShow by rememberUpdatedState(show)
    val latestBegin by rememberUpdatedState(begin)
    val latestSettle by rememberUpdatedState(settle)
    return remember(rowPx) {
        Ordering(
            key,
            rowPx,
            { latestShown() },
            { latestShow(it) },
            { latestBegin() },
            { row, from -> latestSettle(row, from) },
        )
    }
}

@Composable
private fun MoveButton(icon: Int, label: String, enabled: Boolean, onClick: () -> Unit) {
    FocusLift(
        { if (enabled) onClick() },
        Modifier.size(44.dp).alpha(if (enabled) 1f else 0.3f).focusProperties {
            canFocus = enabled
        },
        rest = Palette.secondary,
    ) {
        Icon(painterResource(icon), label, Modifier.align(Alignment.Center).size(24.dp))
    }
}

/**
 * The row at [index] of [count] in an [ordering]'s list: its place, [content], and a handle that
 * drags it, with Move up and Move down for a screen reader. On a television the handle is those two
 * as buttons.
 */
@Composable
fun <T> OrderRow(
    ordering: Ordering<T>,
    row: T,
    key: String,
    index: Int,
    count: Int,
    title: String,
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .height(ORDER_ROW)
            .graphicsLayer { translationY = if (key == ordering.dragged) ordering.offset else 0f }
            .semantics {
                customActions =
                    listOfNotNull(
                        CustomAccessibilityAction("Move up") {
                                ordering.step(row, -1)
                                true
                            }
                            .takeIf { index > 0 },
                        CustomAccessibilityAction("Move down") {
                                ordering.step(row, 1)
                                true
                            }
                            .takeIf { index < count - 1 },
                    )
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("${index + 1}", Modifier.width(24.dp), color = Palette.dim, textAlign = TextAlign.End)
        content()
        if (LocalTv.current) {
            // A remote cannot drag: each place is a button.
            MoveButton(R.drawable.ic_chevron_up, "Move $title up", index > 0) {
                ordering.step(row, -1)
            }
            MoveButton(R.drawable.ic_chevron_down, "Move $title down", index < count - 1) {
                ordering.step(row, 1)
            }
            return@Row
        }
        Icon(
            painterResource(R.drawable.ic_drag),
            "Reorder $title",
            Modifier.size(44.dp).padding(10.dp).pointerInput(key) {
                detectVerticalDragGestures(
                    onDragStart = { ordering.start(row) },
                    onDragEnd = { ordering.end(row) },
                    onDragCancel = { ordering.cancel(row) },
                ) { _, delta ->
                    ordering.drag(row, delta)
                }
            },
            tint = Palette.secondary,
        )
    }
}
