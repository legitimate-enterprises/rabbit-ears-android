package enterprises.legitimate.rabbitears.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import enterprises.legitimate.rabbitears.R
import enterprises.legitimate.rabbitears.api.models.FavoriteKind
import enterprises.legitimate.rabbitears.api.models.Genre
import enterprises.legitimate.rabbitears.api.models.MusicAlbum
import enterprises.legitimate.rabbitears.api.models.MusicSong
import enterprises.legitimate.rabbitears.api.models.PlaylistKind
import enterprises.legitimate.rabbitears.kit.AlbumSort
import enterprises.legitimate.rabbitears.kit.ArtworkPath
import enterprises.legitimate.rabbitears.kit.Format
import enterprises.legitimate.rabbitears.kit.ListFilter
import enterprises.legitimate.rabbitears.kit.MusicModel
import enterprises.legitimate.rabbitears.kit.PlaceholderKind
import enterprises.legitimate.rabbitears.kit.SelectKind
import enterprises.legitimate.rabbitears.kit.Selection
import enterprises.legitimate.rabbitears.kit.SongSort
import enterprises.legitimate.rabbitears.kit.length
import enterprises.legitimate.rabbitears.ui.theme.Palette
import kotlinx.coroutines.launch

private enum class MusicView(val label: String) {
    Albums("Albums"),
    Artists("Artists"),
    Songs("Songs"),
    Playlists("Playlists"),
    Stations("Stations"),
}

/**
 * Music: Albums, Artists, Playlists, Songs and Stations behind tabs, with the now-playing pane
 * beside.
 */
@Composable
fun MusicTab() {
    val nav = LocalNav.current
    val library = nav.musicLibrary
    val player = nav.music
    var view by rememberSaveable { mutableStateOf(MusicView.Albums) }
    var sort by rememberStored("music.albumSort", AlbumSort.Title)
    var songSort by rememberStored("music.songSort", SongSort.Title)
    val list = "music.${view.name}"
    val genre = nav.filtersOf(list).pick
    val on = nav.filtersOf(list).on
    val downloadedOnly = nav.downloadedFilter.on
    val playable = rememberPlayable(downloadedOnly)
    val genres by produceState(emptyList<Genre>(), library) { value = library.genres() }
    val selection = remember { Selection() }
    val selectKind =
        when (view) {
            MusicView.Albums -> SelectKind.Album
            MusicView.Artists -> SelectKind.Artist
            MusicView.Songs -> SelectKind.Song
            MusicView.Playlists,
            MusicView.Stations -> null
        }
    // A watch change elsewhere reads the list shown again, keeping what is selected.
    val watched = nav.app.live.watched
    LaunchedEffect(view, genre, songSort) { selection.end() }
    val load: suspend () -> Unit = {
        when (view) {
            MusicView.Albums -> library.loadAlbums(genre, watched)
            MusicView.Artists -> library.loadArtists(genre, watched)
            MusicView.Songs -> library.loadSongs(songSort, genre, watched)
            MusicView.Playlists -> nav.playlists.load()
            MusicView.Stations -> nav.stations.load(PlaylistKind.music)
        }
    }
    LaunchedEffect(view, genre, songSort, watched) { load() }
    LaunchedEffect(nav.playlists) { if (!nav.playlists.loaded) nav.playlists.load() }
    var creating by remember { mutableStateOf(false) }
    if (creating) NewPlaylist(PlaylistKind.music) { creating = false }
    val wide = LocalWidth.current != WidthClass.Compact
    val pane =
        LocalWidth.current == WidthClass.Expanded &&
            player?.current != null &&
            player.station == null
    // Favorites keeps only what was starred as this list's own kind.
    fun starred(kind: FavoriteKind) =
        if (ListFilter.Favorites in on) nav.favorites.of(kind).toSet() else null
    val albums =
        library.albums
            ?.let { MusicModel.sorted(it, sort) }
            ?.filter { playable.has(it.id) && starred(FavoriteKind.album).has(it.id) }
    val artists = library.artists?.filter { starred(FavoriteKind.artist).has(it.id) }
    val songs =
        library.songs?.filter { playable.has(it.id) && starred(FavoriteKind.song).has(it.id) }
    val playlists = nav.playlists.of(PlaylistKind.music)
    val options = genres.map { it.id to it.name }
    fun controls(noun: String, shown: Int?, sorts: List<Option>, downloaded: Boolean = true) =
        nav.controls(
            list,
            sorts,
            listOf(ListFilter.Favorites),
            "Show ${Format.plural(shown ?: 0, noun)}",
            downloaded,
            options = options,
        )
    val controls =
        when (view) {
            MusicView.Albums ->
                controls(
                    "album",
                    albums?.size,
                    AlbumSort.entries.map { Option(it.label, it == sort) { sort = it } },
                )
            MusicView.Artists -> controls("artist", artists?.size, emptyList(), downloaded = false)
            MusicView.Songs ->
                controls(
                    "song",
                    songs?.size,
                    SongSort.entries.map { Option(it.label, it == songSort) { songSort = it } },
                )
            MusicView.Playlists,
            MusicView.Stations -> null
        }
    val filtered = (controls?.active ?: 0) > 0
    fun counted(shown: Int?, total: Int?, noun: String) = shown?.let {
        Format.count(it, total ?: it, noun, filtered)
    }
    val count =
        when (view) {
            MusicView.Albums -> counted(albums?.size, library.albumTotal, "album")
            MusicView.Artists -> counted(artists?.size, library.artistTotal, "artist")
            MusicView.Playlists -> Format.plural(playlists.size, "playlist")
            MusicView.Songs -> counted(songs?.size, library.songTotal, "song")
            MusicView.Stations -> Format.plural(nav.stations.of(PlaylistKind.music).size, "station")
        }
    val shown =
        when (view) {
            MusicView.Albums -> albums.orEmpty().map { it.id }
            MusicView.Artists -> artists.orEmpty().map { it.id }
            MusicView.Songs -> songs.orEmpty().map { it.id }
            MusicView.Playlists,
            MusicView.Stations -> emptyList()
        }
    Row(Modifier.fillMaxSize()) {
        Refreshable(
            {
                library.forget()
                load()
            },
            Modifier.weight(1f),
        ) {
            LazyVerticalGrid(
                GridCells.Adaptive(if (wide) 136.dp else 104.dp),
                Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(if (wide) 16.dp else 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Column {
                        Header("Music", count)
                        ViewTabs(
                            MusicView.entries.filter {
                                it != MusicView.Playlists ||
                                    nav.playlists.offersView(PlaylistKind.music)
                            },
                            view,
                            { it.label },
                            trailing =
                                if (wide) null
                                else
                                    ({
                                        controls?.let { PhoneControls(it) }
                                        SelectToggle(selection, selectKind)
                                    }),
                        ) {
                            view = it
                        }
                    }
                }
                if (wide && controls != null)
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        WideControls(controls) { SelectToggle(selection, selectKind) }
                    }
                library.error?.let {
                    item(span = { GridItemSpan(maxLineSpan) }) { Text(it, color = Palette.accent) }
                }
                val none = if (playable != null) "Nothing downloaded here yet." else "No music yet."
                when (view) {
                    MusicView.Albums -> {
                        if (albums?.isEmpty() == true) empty(none)
                        items(albums.orEmpty(), key = { it.id }) {
                            AlbumTile(it, selection = selection)
                        }
                    }
                    MusicView.Artists -> {
                        if (artists?.isEmpty() == true) empty(none)
                        items(artists.orEmpty(), key = { it.id }) { artist ->
                            Hold(
                                Held.Artist(artist.id),
                                selection,
                                { nav.open(Route.Artist(artist.id)) },
                            ) { gesture ->
                                Column(
                                    gesture.dimmedOffline(artist.id),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    // The badge sits outside the circle's clip, on its square's
                                    // corner.
                                    Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
                                        Art(
                                            ArtworkPath.item(artist.id, artist.posterUrl),
                                            artColor(artist.id),
                                            Modifier.matchParentSize().clip(CircleShape),
                                            PlaceholderKind.Artist,
                                        )
                                        StatusBadges(isDownloaded(artist.id))
                                    }
                                    Text(
                                        artist.name,
                                        Modifier.padding(top = 6.dp),
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        textAlign = TextAlign.Center,
                                    )
                                }
                            }
                        }
                    }
                    MusicView.Playlists ->
                        playlistCells(PlaylistKind.music, nav) { creating = true }
                    MusicView.Stations -> stationCells(PlaylistKind.music, nav, wide)
                    MusicView.Songs -> {
                        if (songs?.isEmpty() == true) empty(none)
                        itemsIndexed(
                            songs.orEmpty(),
                            key = { _, s -> s.id },
                            span = { _, _ -> GridItemSpan(maxLineSpan) },
                        ) { index, song ->
                            SongRow(
                                song,
                                null,
                                player?.current?.id == song.id,
                                album = true,
                                selection = selection,
                            ) {
                                player?.scope?.launch {
                                    player.play(songs.orEmpty(), index, "Songs")
                                }
                            }
                        }
                    }
                }
                item(span = { GridItemSpan(maxLineSpan) }) { Box(Modifier.height(80.dp)) }
            }
            SelectionBar(selection, selectKind, shown, Modifier.align(Alignment.BottomCenter)) {}
        }
        if (pane && player != null)
            NowPlayingPane(
                player,
                Modifier.width(360.dp)
                    .fillMaxHeight()
                    .padding(start = 24.dp, top = 24.dp, bottom = 24.dp),
            )
    }
}

private fun androidx.compose.foundation.lazy.grid.LazyGridScope.empty(text: String) =
    item(span = { GridItemSpan(maxLineSpan) }) { Text(text, color = Palette.dim) }

private fun Set<String>?.has(id: String) = this == null || id in this

@Composable
fun AlbumTile(
    album: MusicAlbum,
    modifier: Modifier = Modifier,
    selection: Selection? = null,
    detail: String? = album.artistName,
) {
    val nav = LocalNav.current
    Hold(Held.Album(album), selection, { nav.open(Route.Album(album.id)) }, modifier) { gesture ->
        Column(gesture.dimmedOffline(album.id)) {
            Art(
                ArtworkPath.item(album.id, album.posterUrl),
                artColor(album.id),
                Modifier.fillMaxWidth().aspectRatio(1f).clip(MaterialTheme.shapes.small),
                PlaceholderKind.Album,
            ) {
                StatusBadges(isDownloaded(album.id))
            }
            TileText(album.title, detail)
        }
    }
}

/** A song in a list; the one playing is goldenrod. A long press opens its menu. */
@Composable
private fun SongRow(
    song: MusicSong,
    number: Int?,
    current: Boolean,
    album: Boolean = false,
    selection: Selection? = null,
    onClick: () -> Unit,
) {
    val color = if (current) Palette.accent else Palette.text
    Hold(Held.Song(song), selection, onClick) { gesture ->
        Row(
            Modifier.fillMaxWidth().then(gesture).dimmedOffline(song.id).padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            number?.let {
                Text(
                    "$it",
                    Modifier.width(20.dp),
                    color = if (current) Palette.accent else Palette.dim,
                    textAlign = TextAlign.End,
                )
            }
            if (album) AlbumArt(song.albumId, song.posterUrl, 40.dp, 4.dp)
            Column(Modifier.weight(1f)) {
                Text(
                    song.title,
                    color = color,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (album)
                    Text(
                        "${song.artistName} · ${song.albumTitle}",
                        fontSize = 12.sp,
                        color = Palette.dim,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
            }
            if (isDownloaded(song.id)) DownloadedMark()
            Text(Format.length(song.durationMs), color = Palette.dim, fontSize = 13.sp)
        }
    }
}

/** Play and Shuffle, and the star of the artist or album [id] is. */
@Composable
private fun PlayShuffle(
    id: String,
    kind: FavoriteKind,
    playable: Boolean,
    onPlay: (shuffled: Boolean) -> Unit,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Pill(
            "Play",
            { onPlay(false) },
            primary = true,
            icon = R.drawable.ic_play,
            enabled = playable,
        )
        Pill("Shuffle", { onPlay(true) }, icon = R.drawable.ic_shuffle, enabled = playable)
        FavoriteStar(id, kind)
    }
}

/** Header art beside its text, as the Artist and Album boards draw it. */
@Composable
private fun MusicHeader(art: @Composable () -> Unit, text: @Composable () -> Unit) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        art()
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { text() }
    }
}

@Composable
private fun DetailPage(
    reload: suspend () -> Unit,
    actions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {},
    content: LazyListScope.() -> Unit,
) {
    Refreshable(reload) {
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { BackBar("Back", actions) }
            content()
            item { Box(Modifier.height(16.dp)) }
        }
    }
}

@Composable
fun ArtistScreen(id: String) {
    val nav = LocalNav.current
    val scope = nav.music?.scope
    val detail = rememberLoaded(id, nav.app.live.watched) { nav.musicLibrary.artist(id) }
    val d =
        detail.value
            ?: return DetailPage(detail::reload) {
                nav.musicLibrary.error?.let { e ->
                    item { ErrorNote(e) { scope?.launch { detail.reload() } } }
                }
            }
    val artist = d.artist
    val play = { shuffled: Boolean ->
        scope?.launch {
            val songs = nav.musicLibrary.songsBy(id)
            nav.music?.play(songs, source = artist.name, shuffled = shuffled)
        }
        Unit
    }
    DetailPage(detail::reload, { MoreMenu(PlaylistKind.music, artist.id, name = artist.name) }) {
        item {
            MusicHeader(
                {
                    Art(
                        ArtworkPath.item(artist.id, artist.posterUrl),
                        artColor(artist.id),
                        Modifier.size(112.dp).clip(CircleShape),
                        PlaceholderKind.Artist,
                    )
                },
            ) {
                Text(artist.name, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    listOfNotNull(
                            Format.plural(artist.albumCount, "album"),
                            Format.plural(artist.songCount, "song"),
                            artist.genres.firstOrNull()?.name,
                        )
                        .forEach { Text(it, color = Palette.dim) }
                }
            }
        }
        item {
            val playable = (d.popular.map { it.id } + d.albums.map { it.id }).any(nav::canPlay)
            PlayShuffle(artist.id, FavoriteKind.artist, playable, play)
        }
        artist.overview?.let { item { Text(it, color = Palette.secondary, lineHeight = 21.sp) } }
        if (d.popular.isNotEmpty()) {
            item { SectionTitle("Popular") }
            itemsIndexed(d.popular, key = { _, s -> s.id }) { index, song ->
                SongRow(song, index + 1, nav.music?.current?.id == song.id) {
                    scope?.launch { nav.music?.play(d.popular, index, "${artist.name} · Popular") }
                }
            }
        }
        item {
            Strip("Albums", d.albums) {
                AlbumTile(
                    it,
                    Modifier.width(if (LocalWidth.current.bottomBar) 112.dp else 140.dp),
                    detail = it.year?.toString(),
                )
            }
        }
    }
}

@Composable
fun AlbumScreen(id: String) {
    val nav = LocalNav.current
    val scope = nav.music?.scope
    val detail = rememberLoaded(id, nav.app.live.watched) { nav.musicLibrary.album(id) }
    val d =
        detail.value
            ?: return DetailPage(detail::reload) {
                nav.musicLibrary.error?.let { e ->
                    item { ErrorNote(e) { scope?.launch { detail.reload() } } }
                }
            }
    val album = d.album
    val play = { start: Int, shuffled: Boolean ->
        scope?.launch { nav.music?.play(d.songs, start, album.title, shuffled = shuffled) }
        Unit
    }
    val discs = d.songs.map { it.discNumber ?: 1 }.distinct()
    DetailPage(
        detail::reload,
        {
            MoreMenu(PlaylistKind.music, album.id, name = album.title) { close ->
                MenuAction("Go to artist") {
                    close()
                    nav.open(Route.Artist(album.artistId))
                }
            }
        },
    ) {
        item {
            MusicHeader({ AlbumArt(album.id, album.posterUrl, 136.dp, 12.dp) }) {
                Text(
                    album.artistName,
                    Modifier.clickable { nav.open(Route.Artist(album.artistId)) },
                    color = Palette.accent,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    album.title,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    lineHeight = 30.sp,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    listOfNotNull(
                            album.year?.toString(),
                            Format.plural(album.songCount, "song"),
                            Format.minutes(album.durationMs),
                        )
                        .forEach { Text(it, color = Palette.dim) }
                    if (album.lossless) Tag("Lossless")
                }
            }
        }
        item {
            PlayShuffle(album.id, FavoriteKind.album, d.songs.any { nav.canPlay(it.id) }) {
                play(0, it)
            }
        }
        d.songs.forEachIndexed { index, song ->
            val disc = song.discNumber ?: 1
            if (discs.size > 1 && d.songs.indexOfFirst { (it.discNumber ?: 1) == disc } == index)
                item { SectionTitle("Disc $disc") }
            item(key = song.id) {
                SongRow(song, song.trackNumber ?: index + 1, nav.music?.current?.id == song.id) {
                    play(index, false)
                }
            }
        }
        item {
            Strip("More by ${album.artistName}", d.moreByArtist) {
                AlbumTile(
                    it,
                    Modifier.width(if (LocalWidth.current.bottomBar) 112.dp else 140.dp),
                    detail = it.year?.toString(),
                )
            }
        }
    }
}
