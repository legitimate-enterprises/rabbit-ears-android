package enterprises.legitimate.rabbitears.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * A detail page's action row: [play], then the icon buttons in [icons]. [stacked] gives Play a line
 * of its own and centers the icons under it, as a phone and an artwork column do; otherwise they
 * all sit on one line.
 */
@Composable
fun DetailActions(
    play: (@Composable (Modifier) -> Unit)?,
    stacked: Boolean = LocalWidth.current == WidthClass.Compact,
    icons: @Composable () -> Unit,
) {
    if (stacked)
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            play?.invoke(Modifier.fillMaxWidth())
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                icons()
            }
        }
    else
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            play?.invoke(Modifier)
            icons()
        }
}
