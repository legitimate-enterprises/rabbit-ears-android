package enterprises.legitimate.rabbitears.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import enterprises.legitimate.rabbitears.api.models.FavoriteKind
import enterprises.legitimate.rabbitears.api.models.ItemKind
import enterprises.legitimate.rabbitears.api.models.PlaylistKind
import enterprises.legitimate.rabbitears.kit.Format
import enterprises.legitimate.rabbitears.kit.GridSort
import enterprises.legitimate.rabbitears.kit.ListFilter
import enterprises.legitimate.rabbitears.kit.SelectKind
import enterprises.legitimate.rabbitears.kit.Selection
import enterprises.legitimate.rabbitears.kit.enumNamed
import enterprises.legitimate.rabbitears.kit.placeholderKind
import enterprises.legitimate.rabbitears.ui.theme.Palette

private enum class GridView {
    Titles,
    Playlists,
    Collections,
    Stations,
}

/**
 * TV (shows) and Movies share one grid: sort and filters, genre and unwatched marks, and the
 * Playlists, Collections and Stations views, which have no controls.
 */
@Composable
fun Grid(kind: ItemKind) {
    val nav = LocalNav.current
    val model = nav.catalog
    val c = model.catalog
    val tv = kind == ItemKind.show
    val list = "grid.${kind.name}"
    var sort by rememberStored("$list.sort", GridSort.RecentlyAdded)
    val filters = nav.filtersOf(list)
    val kidsOn = ListFilter.Kids in filters.on
    val downloadedOnly = nav.downloadedFilter.on
    val playable = rememberPlayable(downloadedOnly)
    var view by rememberSaveable(kind) { mutableStateOf(GridView.Titles) }
    var creating by remember { mutableStateOf(false) }
    var creatingCollection by remember { mutableStateOf(false) }
    val selection = remember(kind) { Selection() }
    val selectKind =
        (if (tv) SelectKind.Show else SelectKind.Movie).takeIf { view == GridView.Titles }
    LaunchedEffect(view) { selection.end() }
    val type = if (tv) PlaylistKind.tv else PlaylistKind.movies
    // A kid's Playlists view shows only once something is shared with them.
    LaunchedEffect(nav.playlists) { if (!nav.playlists.loaded) nav.playlists.load() }
    LaunchedEffect(view) {
        when (view) {
            GridView.Titles -> Unit
            GridView.Playlists -> nav.playlists.load()
            GridView.Collections -> nav.collections.load()
            GridView.Stations -> nav.stations.load(type)
        }
    }
    if (creating) NewPlaylist(type) { creating = false }
    if (creatingCollection) NewCollection { creatingCollection = false }
    // A Hide that keeps kids' titles out of the catalog has the Kids filter ask the server for
    // them.
    LaunchedEffect(kind, kidsOn, model.hideKidsContent, nav.app.offline) {
        if (kidsOn && !nav.app.offline) model.loadKids(kind)
    }
    val views =
        listOfNotNull(
            GridView.Titles,
            GridView.Collections.takeUnless { tv },
            GridView.Playlists.takeIf { nav.playlists.offersView(type) },
            GridView.Stations,
        )
    val starred = nav.favorites.of(if (tv) FavoriteKind.show else FavoriteKind.movie).toSet()
    val titles = c.grid(kind, filters, sort, starred, playable)
    val noun = if (tv) "show" else "movie"
    val controls =
        nav.controls(
            list,
            GridSort.entries.map { Option(it.label, it == sort) { sort = it } },
            listOfNotNull(
                ListFilter.Unwatched,
                ListFilter.InProgress,
                ListFilter.Favorites,
                ListFilter.Kids.takeUnless { nav.app.isKid },
            ),
            "Show ${Format.plural(titles.size, noun)}",
            options = c.genres(kind).map { it.id to it.name },
        )
    val wide = LocalWidth.current != WidthClass.Compact
    val count =
        when (view) {
            GridView.Playlists -> Format.plural(nav.playlists.of(type).size, "playlist")
            GridView.Stations -> Format.plural(nav.stations.of(type).size, "station")
            GridView.Collections -> Format.plural(nav.collections.collections.size, "collection")
            GridView.Titles ->
                Format.count(titles.size, c.grid(kind).size, noun, controls.active > 0)
        }
    val reload: suspend () -> Unit = {
        when (view) {
            GridView.Titles -> model.reload()
            GridView.Playlists -> nav.playlists.load()
            GridView.Collections -> nav.collections.load()
            GridView.Stations -> nav.stations.load(type)
        }
    }

    Refreshable(reload) {
        LazyVerticalGrid(
            GridCells.Adaptive(if (wide) 136.dp else 104.dp),
            Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(if (wide) 16.dp else 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    Header(if (tv) "TV" else "Movies", count)
                    ViewTabs(
                        views,
                        view,
                        {
                            when (it) {
                                GridView.Titles -> if (tv) "Shows" else "Movies"
                                else -> it.name
                            }
                        },
                        trailing =
                            if (wide) null
                            else
                                ({
                                    if (view == GridView.Titles) PhoneControls(controls)
                                    SelectToggle(selection, selectKind)
                                }),
                    ) {
                        view = it
                    }
                }
            }
            if (view == GridView.Titles && wide)
                item(span = { GridItemSpan(maxLineSpan) }) {
                    WideControls(controls) { SelectToggle(selection, selectKind) }
                }
            if (view == GridView.Playlists) {
                playlistCells(type, nav) { creating = true }
                item(span = { GridItemSpan(maxLineSpan) }) { Box(Modifier.height(8.dp)) }
                return@LazyVerticalGrid
            }
            if (view == GridView.Stations) {
                stationCells(type, nav, wide)
                item(span = { GridItemSpan(maxLineSpan) }) { Box(Modifier.height(8.dp)) }
                return@LazyVerticalGrid
            }
            if (view == GridView.Collections) {
                collectionCells(nav) { creatingCollection = true }
                item(span = { GridItemSpan(maxLineSpan) }) { Box(Modifier.height(8.dp)) }
                return@LazyVerticalGrid
            }
            if (model.loaded && titles.isEmpty())
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        if (playable != null) "Nothing downloaded here yet."
                        else if (tv) "No shows match." else "No movies match.",
                        color = Palette.dim,
                    )
                }
            items(titles, key = { it.id }) { item ->
                val unwatched = c.unwatchedCount(item.id)
                PosterTile(
                    item,
                    c.caption(item),
                    { nav.open(Route.Details(item.id)) },
                    selection = selection,
                    kind = placeholderKind(item.kind.value),
                ) {
                    if (tv && unwatched > 0) Badge("$unwatched new")
                    if (!tv && unwatched > 0) UnwatchedDot()
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }) { Box(Modifier.height(80.dp)) }
        }
        SelectionBar(
            selection,
            selectKind,
            titles.map { it.id },
            Modifier.align(Alignment.BottomCenter),
        ) {}
    }
}

/** A sort the active profile keeps on this device under [list], so it outlasts the app. */
@Composable
inline fun <reified E : Enum<E>> rememberStored(list: String, default: E): MutableState<E> {
    val prefs = LocalContext.current.getSharedPreferences("browse", Context.MODE_PRIVATE)
    val key = "${LocalNav.current.catalog.profileId}.$list"
    val state = remember(key) { mutableStateOf(enumNamed(prefs.getString(key, null), default)) }
    LaunchedEffect(key, state.value) { prefs.edit { putString(key, state.value.name) } }
    return state
}
