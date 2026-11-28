package enterprises.legitimate.rabbitears.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridItemSpanScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import enterprises.legitimate.rabbitears.api.models.ActiveOccasion
import enterprises.legitimate.rabbitears.kit.Wash
import enterprises.legitimate.rabbitears.kit.placeholderKind
import enterprises.legitimate.rabbitears.ui.theme.Palette
import kotlinx.coroutines.launch

/**
 * One occasion: every title the profile may see in it, under the occasion's name. The shell draws
 * its wash.
 */
@Composable
fun OccasionScreen(occasion: ActiveOccasion) {
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val loaded = rememberLoaded(occasion.id) { nav.occasions.members(occasion.id) }
    val wide = LocalWidth.current != WidthClass.Compact
    val full: LazyGridItemSpanScope.() -> GridItemSpan = { GridItemSpan(maxLineSpan) }
    Refreshable({ loaded.reload() }) {
        LazyVerticalGrid(
            GridCells.Adaptive(if (wide) 136.dp else 104.dp),
            Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(if (wide) 16.dp else 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(span = full) { BackBar("Back") }
            item(span = full) {
                Text(occasion.name, style = MaterialTheme.typography.headlineMedium)
            }
            if (loaded.value?.isEmpty() == true)
                item(span = full) { Text("Nothing in this occasion yet.", color = Palette.dim) }
            val c = nav.catalog.catalog
            items(loaded.value.orEmpty(), key = { it.id }) { title ->
                val shown = c.item(title.id) ?: title
                PosterTile(
                    shown,
                    c.caption(shown),
                    { nav.open(Route.Details(shown.id)) },
                    kind = placeholderKind(shown.kind.value),
                )
            }
            nav.occasions.error
                ?.takeIf { loaded.value == null }
                ?.let { item(span = full) { ErrorNote(it) { scope.launch { loaded.reload() } } } }
            item(span = full) { Box(Modifier.height(16.dp)) }
        }
    }
}

/** [occasion]'s wash under whatever this draws over it, the area's whole size; none for null. */
fun Modifier.occasionWash(occasion: ActiveOccasion?): Modifier {
    if (occasion == null) return this
    return drawBehind {
        Wash.glows(occasion.colors, occasion.wash, size.width, size.height)?.forEach { glow ->
            val color = Color(glow.argb)
            drawRect(
                Brush.radialGradient(
                    *glow.stops
                        .map { (at, alpha) -> at to color.copy(alpha = alpha) }
                        .toTypedArray(),
                    center = Offset(glow.x, glow.y),
                    radius = glow.radius,
                ),
            )
        }
    }
}
