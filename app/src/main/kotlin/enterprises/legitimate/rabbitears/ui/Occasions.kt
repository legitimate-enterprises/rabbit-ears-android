package enterprises.legitimate.rabbitears.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import enterprises.legitimate.rabbitears.api.models.ActiveOccasion
import enterprises.legitimate.rabbitears.kit.Catalog
import enterprises.legitimate.rabbitears.kit.Wash
import enterprises.legitimate.rabbitears.ui.theme.Palette

/**
 * One occasion: every title the profile may see in it, under the occasion's name. The shell draws
 * its wash.
 */
@Composable
fun OccasionScreen(occasion: ActiveOccasion) {
    val nav = LocalNav.current
    val loaded = rememberLoaded(occasion.id) { nav.occasions.members(occasion.id) }
    Refreshable({ loaded.reload() }) {
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { BackBar("Back") }
            item { Text(occasion.name, style = MaterialTheme.typography.headlineMedium) }
            if (loaded.value?.isEmpty() == true)
                item { Text("Nothing in this occasion yet.", color = Palette.dim) }
            items(loaded.value.orEmpty(), key = { it.id }) { title ->
                MediaRow(
                    Catalog.title(title),
                    nav.catalog.catalog.caption(title),
                    { nav.open(Route.Details(title.id)) },
                    { AlbumArt(title.id, title.posterUrl, 48.dp, 6.dp) },
                    downloaded = isDownloaded(title.id),
                    held = Held.Title(title, null),
                )
            }
            item { Box(Modifier.height(16.dp)) }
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
