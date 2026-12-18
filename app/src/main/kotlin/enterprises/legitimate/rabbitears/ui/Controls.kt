package enterprises.legitimate.rabbitears.ui

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import enterprises.legitimate.rabbitears.R
import enterprises.legitimate.rabbitears.kit.Control
import enterprises.legitimate.rabbitears.kit.Subject
import enterprises.legitimate.rabbitears.kit.controlRows
import enterprises.legitimate.rabbitears.kit.controls
import enterprises.legitimate.rabbitears.kit.playLabel
import enterprises.legitimate.rabbitears.ui.theme.Palette
import kotlinx.coroutines.launch

/**
 * The list of the details page shown, which a television scrolls back to its top for the header.
 */
val LocalPageList = compositionLocalOf<LazyListState?> { null }

/** On a television, brings the whole page header into view as focus enters the one it marks. */
@Composable
private fun Modifier.showsHeaderOnFocus(): Modifier {
    val list = LocalPageList.current ?: return this
    val scope = rememberCoroutineScope()
    return onFocusChanged { if (it.hasFocus) scope.launch { list.animateScrollToItem(0) } }
}

/** The goldenrod Play or Resume button of a page, as wide as its label. */
@Composable
fun PlayPill(
    resuming: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) =
    Pill(
        playLabel(resuming),
        onClick,
        modifier,
        primary = true,
        icon = R.drawable.ic_play,
        enabled = enabled,
    )

/** Shuffle: an icon alone, in the foreground of its sibling buttons. */
@Composable
fun ShuffleButton(onClick: () -> Unit, enabled: Boolean = true) {
    if (LocalTv.current)
        return TvButton(onClick, enabled = enabled, padding = 10.dp) {
            Icon(painterResource(R.drawable.ic_shuffle), "Shuffle", Modifier.size(18.dp))
        }
    IconAction(R.drawable.ic_shuffle, "Shuffle", onClick, enabled = enabled)
}

/**
 * A page's control row for a [subject], as [controls] and [controlRows] lay it out: on a phone Play
 * is a row of its own and the rest are centered under it; on a tablet all sit on one. [span], the
 * line saying what Play plays, sits between Play and Shuffle, truncated to one line, or under the
 * row when [spanBelow]. A null [play] leaves it out, as for a show with no episodes; a null
 * [shuffle] leaves out that button. On a television its first button takes focus as the page shows,
 * as Play does on the Apple TV app's pages.
 */
@Composable
fun ControlRow(
    subject: Subject,
    play: (@Composable () -> Unit)?,
    span: String? = null,
    spanBelow: Boolean = false,
    shuffle: (@Composable () -> Unit)? = null,
    watched: @Composable () -> Unit = {},
    favorite: @Composable () -> Unit,
    more: @Composable () -> Unit,
    phone: Boolean = LocalWidth.current == WidthClass.Compact,
) {
    val shown =
        controls(subject).filter {
            when (it) {
                Control.Play -> play != null
                Control.Shuffle -> shuffle != null
                else -> true
            }
        }
    val rows = controlRows(shown, phone)
    val tv = LocalTv.current
    val first = remember { FocusRequester() }
    TvFocusOnShow(first)
    val spanText =
        @Composable { modifier: Modifier ->
            span?.let {
                Text(
                    it,
                    modifier,
                    color = Palette.secondary,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    // Under rows that sit centered, a television's season column.
                    textAlign = if (spanBelow && tv) TextAlign.Center else null,
                )
            }
        }
    val button =
        @Composable { control: Control ->
            when (control) {
                Control.Play -> play?.invoke()
                Control.Shuffle -> shuffle?.invoke()
                Control.Watched -> watched()
                Control.Favorite -> favorite()
                Control.More -> more()
            }
        }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        rows.forEachIndexed { i, row ->
            Row(
                (if (phone) Modifier.fillMaxWidth() else Modifier).then(
                    // Focus enters the first row at its start, Play, not the leftmost button.
                    if (tv && i == 0)
                        Modifier.focusRequester(first).showsHeaderOnFocus().focusGroup()
                    else Modifier,
                ),
                horizontalArrangement =
                    if (phone) Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally)
                    else Arrangement.spacedBy(if (tv) 12.dp else 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                row.forEach { control ->
                    button(control)
                    if (control == Control.Play && !spanBelow)
                        spanText(Modifier.weight(1f, fill = false).padding(horizontal = 4.dp))
                }
            }
        }
        if (spanBelow) spanText(if (tv) Modifier.fillMaxWidth() else Modifier)
    }
}
