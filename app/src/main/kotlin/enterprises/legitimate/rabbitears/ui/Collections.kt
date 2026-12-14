package enterprises.legitimate.rabbitears.ui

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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import enterprises.legitimate.rabbitears.api.models.Collection
import enterprises.legitimate.rabbitears.api.models.DownloadTarget
import enterprises.legitimate.rabbitears.api.models.FavoriteKind
import enterprises.legitimate.rabbitears.api.models.PlaylistKind
import enterprises.legitimate.rabbitears.kit.Catalog
import enterprises.legitimate.rabbitears.kit.Container
import enterprises.legitimate.rabbitears.kit.PlaceholderKind
import enterprises.legitimate.rabbitears.kit.Subject
import enterprises.legitimate.rabbitears.kit.caption
import enterprises.legitimate.rabbitears.kit.collectionRows
import enterprises.legitimate.rabbitears.kit.isCurrentRow
import enterprises.legitimate.rabbitears.kit.playSpan
import enterprises.legitimate.rabbitears.ui.theme.Palette
import kotlinx.coroutines.launch

@Composable
fun CollectionTile(c: Collection, modifier: Modifier = Modifier) {
    val nav = LocalNav.current
    var held by remember { mutableStateOf(false) }
    val container = remember(c.id) { Container.OfCollection(c.id) }
    val opener = rememberTvOpener()
    val open = { nav.open(Route.Collection(c.id)) }
    Box(modifier) {
        Column(
            Modifier.tvOpener(opener)
                .tvLift(LocalTv.current)
                .pick(null, c.id, { held = true }, open = opener?.opening(open) ?: open),
        ) {
            Art(
                c.posterUrl,
                artColor(c.id),
                Modifier.fillMaxWidth().aspectRatio(Aspect.POSTER).clip(MaterialTheme.shapes.small),
                PlaceholderKind.Collection,
            ) {
                nav.collections.statuses[c.id]?.let { StatusDot(it) }
                StatusBadges(isDownloaded(DownloadTarget(collectionId = c.id)))
            }
            TileText(c.name, c.caption)
        }
        ContainerHoldMenu(
            Subject.Collection,
            container,
            c.name,
            PlaylistKind.movies,
            held,
            { held = false },
            play = { playContainer(nav, container, c.name) },
        )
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

/** One collection: artwork, name, controls, overview and its movies in release order. */
@Composable
fun CollectionScreen(id: String) {
    val nav = LocalNav.current
    val model = nav.collections
    val scope = rememberCoroutineScope()
    LaunchedEffect(id) { model.get(id) }
    val collection = model.collections.firstOrNull { it.id == id }
    val loaded = rememberLoaded(id) { model.movies(id) }
    val movies = loaded.value
    var version by remember { mutableIntStateOf(0) }
    val container = remember(id) { Container.OfCollection(id) }
    val place = rememberPlace(container, true, version)
    val rows = remember(movies) { collectionRows(movies.orEmpty()) }
    val together = rememberTogetherOf(rows.getOrNull(place?.startIndex ?: 0)?.itemId)
    val changed: () -> Unit = { version += 1 }
    val reload: suspend () -> Unit = {
        model.get(id)
        loaded.reload()
        version += 1
    }
    Refreshable(reload) {
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { BackBar("Back") }
            collection ?: return@LazyColumn
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    val width = if (LocalWidth.current == WidthClass.Expanded) 160.dp else 112.dp
                    Art(
                        collection.posterUrl,
                        artColor(id),
                        Modifier.width(width)
                            .height(width / Aspect.POSTER)
                            .clip(MaterialTheme.shapes.medium),
                        PlaceholderKind.Collection,
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(collection.name, style = MaterialTheme.typography.headlineMedium)
                        Text(collection.caption, color = Palette.dim)
                    }
                }
            }
            item {
                val menu =
                    containerMenu(
                        Subject.Collection,
                        container,
                        collection.name,
                        PlaylistKind.movies,
                        rows,
                        place,
                        changed,
                        together,
                    )
                val shuffled = shuffleRun(rows)
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    together?.let { TogetherLobby(it) }
                    ControlRow(
                        Subject.Collection,
                        play =
                            if (rows.isEmpty()) null
                            else {
                                {
                                    PlayButton(
                                        place?.resuming == true,
                                        together,
                                        true,
                                    ) {
                                        scope.launch {
                                            playContainer(nav, container, collection.name)
                                        }
                                    }
                                }
                            },
                        span = playSpan(place, rows),
                        shuffle =
                            shuffled?.let { run ->
                                {
                                    ShuffleButton(
                                        { nav.play(run.itemId, run = run) },
                                    )
                                }
                            },
                        watched = { RowsWatched(rows, changed) },
                        favorite = { FavoriteStar(id, FavoriteKind.collection) },
                        more = { SubjectMore(menu) },
                    )
                }
            }
            collection.overview
                ?.takeIf { it.isNotBlank() }
                ?.let { item { Text(it, color = Palette.secondary) } }
            model.error?.let { item { Text(it, color = Palette.accent) } }
            itemsIndexed(movies.orEmpty(), key = { _, m -> m.id }) { index, movie ->
                MediaRow(
                    Catalog.title(movie),
                    nav.catalog.catalog.caption(movie),
                    { nav.open(Route.Details(movie.id)) },
                    { AlbumArt(movie.id, movie.posterUrl, 48.dp, 6.dp) },
                    downloaded = isDownloaded(movie.id),
                    current = isCurrentRow(place, index),
                    held = Held.Title(movie),
                )
            }
            item { Box(Modifier.height(16.dp)) }
        }
    }
}
