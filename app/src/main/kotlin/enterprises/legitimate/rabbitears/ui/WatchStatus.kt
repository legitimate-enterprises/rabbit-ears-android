package enterprises.legitimate.rabbitears.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import enterprises.legitimate.rabbitears.kit.WatchStatus
import enterprises.legitimate.rabbitears.ui.theme.Palette

/** Unwatched is a full dot, partial a ring with its left half filled, watched a bare ring. */
@Composable
fun StatusGlyph(status: WatchStatus, size: Dp, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size)) {
        val edge = this.size.minDimension
        if (status == WatchStatus.Unwatched) {
            drawCircle(Palette.accent, edge / 2)
            return@Canvas
        }
        val stroke = edge * 0.14f
        val diameter = edge - stroke
        val topLeft = Offset(stroke / 2, stroke / 2)
        drawCircle(Palette.accent, diameter / 2, style = Stroke(stroke))
        if (status == WatchStatus.Partial)
            drawArc(
                Palette.accent,
                90f,
                180f,
                true,
                topLeft = topLeft,
                size = Size(diameter, diameter),
            )
    }
}

/** The mark in a tile's or row's top corner: nothing once watched. */
@Composable
fun BoxScope.StatusDot(status: WatchStatus, inset: Dp = 8.dp, size: Dp = 14.dp) {
    if (status == WatchStatus.Watched) return
    Box(
        Modifier.align(Alignment.TopEnd)
            .padding(inset)
            .size(size)
            .background(Color.Black.copy(alpha = 0.4f), CircleShape)
            .padding(2.dp)
            .semantics {
                contentDescription =
                    if (status == WatchStatus.Unwatched) "Unwatched" else "Partly watched"
            },
        contentAlignment = Alignment.Center,
    ) {
        StatusGlyph(status, size - 4.dp)
    }
}

/** A page's watched button, beside its star: a tap marks the whole title watched, or unwatched. */
@Composable
fun WatchedButton(status: WatchStatus, mark: (watched: Boolean) -> Unit) {
    val watched = status == WatchStatus.Watched
    val label = if (watched) "Mark as unwatched" else "Mark as watched"
    if (LocalTv.current)
        return TvButton(
            { mark(!watched) },
            Modifier.semantics { contentDescription = label },
            padding = 10.dp,
        ) {
            StatusGlyph(status, 18.dp)
        }
    Tip(label) {
        IconButton({ mark(!watched) }, Modifier.semantics { contentDescription = label }) {
            StatusGlyph(status, 22.dp)
        }
    }
}

/** [content] with [label] as a tooltip, on a long press or a mouse hover. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Tip(label: String, content: @Composable () -> Unit) {
    TooltipBox(
        TooltipDefaults.rememberPlainTooltipPositionProvider(),
        { PlainTooltip { Text(label) } },
        rememberTooltipState(),
        content = content,
    )
}
