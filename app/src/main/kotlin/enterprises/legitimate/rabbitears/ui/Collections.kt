package enterprises.legitimate.rabbitears.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import enterprises.legitimate.rabbitears.api.models.Collection
import enterprises.legitimate.rabbitears.api.models.DownloadTarget
import enterprises.legitimate.rabbitears.api.models.PlaylistKind
import enterprises.legitimate.rabbitears.kit.ArtworkPath
import enterprises.legitimate.rabbitears.kit.Catalog
import enterprises.legitimate.rabbitears.kit.PlaceholderKind
import enterprises.legitimate.rabbitears.kit.caption
import enterprises.legitimate.rabbitears.ui.theme.Palette

@Composable
fun CollectionTile(c: Collection, modifier: Modifier = Modifier) {
    val nav = LocalNav.current
    Column(modifier.clickable { nav.open(Route.Collection(c.id)) }) {
        Art(
            ArtworkPath.collection(c.id, c.posterUrl),
            artColor(c.id),
            Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(MaterialTheme.shapes.small),
            PlaceholderKind.Collection,
        ) {
            StatusBadges(isDownloaded(DownloadTarget(collectionId = c.id)))
        }
        TileText(c.name, c.caption)
    }
}

/** The Movies tab's Collections view: a note while empty, the tiles. */
fun LazyGridScope.collectionCells(nav: Navigator) {
    val all = nav.collections.collections
    if (nav.collections.loaded && all.isEmpty())
        item(span = { GridItemSpan(maxLineSpan) }) {
            Text("No collections yet.", color = Palette.dim)
        }
    items(all, key = { it.id }) { CollectionTile(it) }
}

@Composable
fun MovieCollections(collections: List<Collection>, tileWidth: Dp) {
    Strip("Collections", collections) { CollectionTile(it, Modifier.width(tileWidth)) }
}

/** One collection: artwork, name, overview and its movies in release order. */
@Composable
fun CollectionScreen(id: String) {
    val nav = LocalNav.current
    val model = nav.collections
    LaunchedEffect(id) { model.get(id) }
    val collection = model.collections.firstOrNull { it.id == id }
    val loaded = rememberLoaded(id) { model.movies(id) }
    val movies = loaded.value
    val reload: suspend () -> Unit = {
        model.get(id)
        loaded.reload()
    }
    Refreshable(reload) {
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                BackBar("Back") {
                    if (collection != null)
                        MoreMenu(PlaylistKind.movies, id, collection = true, name = collection.name)
                }
            }
            collection ?: return@LazyColumn
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    val width = if (LocalWidth.current == WidthClass.Expanded) 160.dp else 112.dp
                    Art(
                        ArtworkPath.collection(id, collection.posterUrl),
                        artColor(id),
                        Modifier.width(width)
                            .height(width * 1.5f)
                            .clip(MaterialTheme.shapes.medium),
                        PlaceholderKind.Collection,
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(collection.name, style = MaterialTheme.typography.headlineMedium)
                        Text(collection.caption, color = Palette.dim)
                        ShufflePill(movies.orEmpty())
                    }
                }
            }
            collection.overview
                ?.takeIf { it.isNotBlank() }
                ?.let { item { Text(it, color = Palette.secondary) } }
            model.error?.let { item { Text(it, color = Palette.accent) } }
            items(movies.orEmpty(), key = { it.id }) { movie ->
                MediaRow(
                    Catalog.title(movie),
                    nav.catalog.catalog.caption(movie),
                    { nav.open(Route.Details(movie.id)) },
                    { AlbumArt(movie.id, movie.posterUrl, 48.dp, 6.dp) },
                    downloaded = isDownloaded(movie.id),
                    held = Held.Title(movie),
                )
            }
            item { Box(Modifier.height(16.dp)) }
        }
    }
}
