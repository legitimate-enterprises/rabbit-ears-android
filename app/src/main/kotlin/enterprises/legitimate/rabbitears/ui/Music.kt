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
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LocalContentColor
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
import enterprises.legitimate.rabbitears.api.models.FavoriteKind
import enterprises.legitimate.rabbitears.api.models.Genre
import enterprises.legitimate.rabbitears.api.models.LibraryKind
import enterprises.legitimate.rabbitears.api.models.MusicAlbum
import enterprises.legitimate.rabbitears.api.models.MusicSong
import enterprises.legitimate.rabbitears.kit.AlbumSort
import enterprises.legitimate.rabbitears.kit.Format
import enterprises.legitimate.rabbitears.kit.GoTo
import enterprises.legitimate.rabbitears.kit.ListFilter
import enterprises.legitimate.rabbitears.kit.MenuId
import enterprises.legitimate.rabbitears.kit.MusicModel
import enterprises.legitimate.rabbitears.kit.PlaceholderKind
import enterprises.legitimate.rabbitears.kit.Rereads
import enterprises.legitimate.rabbitears.kit.SelectKind
import enterprises.legitimate.rabbitears.kit.Selection
import enterprises.legitimate.rabbitears.kit.SongSort
import enterprises.legitimate.rabbitears.kit.Subject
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
    val reversed = rememberReversed(list)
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
    // Popular counts plays, so a watch change reads it again, keeping what is selected.
    val watched =
        rememberWatchRevision(
            aggregate = view == MusicView.Songs && Rereads.watchDerived(songSort, emptySet()),
            key = view to songSort,
        )
    LaunchedEffect(view, genre, songSort) { selection.end() }
    val load: suspend () -> Unit = {
        when (view) {
            MusicView.Albums -> library.loadAlbums(genre)
            MusicView.Artists -> library.loadArtists(genre)
            MusicView.Songs -> library.loadSongs(songSort, genre, watched)
            MusicView.Playlists -> nav.playlists.load()
            MusicView.Stations -> nav.stations.load(LibraryKind.music)
        }
    }
    LaunchedEffect(view, genre, songSort, watched) { load() }
    LaunchedEffect(nav.playlists) { if (!nav.playlists.loaded) nav.playlists.load() }
    var creating by remember { mutableStateOf(false) }
    if (creating) NewPlaylist(LibraryKind.music) { creating = false }
    val wide = LocalWidth.current.wide
    // A television's top bar shows the song playing in place of the pane.
    val pane =
        !LocalTv.current &&
            LocalWidth.current == WidthClass.Expanded &&
            player?.current != null &&
            player.station == null
    // Favorites keeps only what was starred as this list's own kind.
    fun starred(kind: FavoriteKind) =
        if (ListFilter.Favorites in on) nav.favorites.of(kind).toSet() else null
    val albums =
        library.albums
            ?.let { MusicModel.sorted(it, sort, reversed.value) }
            ?.filter { playable.has(it.id) && starred(FavoriteKind.album).has(it.id) }
    val artists = library.artists?.filter { starred(FavoriteKind.artist).has(it.id) }
    val songs =
        // No song sort leaves a row without its value, so the whole list runs backwards.
        library.songs
            ?.let { if (reversed.value) it.asReversed() else it }
            ?.filter { playable.has(it.id) && starred(FavoriteKind.song).has(it.id) }
    val options = genres.map { it.id to it.name }
    fun controls(noun: String, shown: Int?, sorts: List<Option>, downloaded: Boolean = true) =
        nav.controls(
            list,
            sorts,
            listOf(ListFilter.Favorites),
            "Show ${Format.plural(shown ?: 0, noun)}",
            downloaded,
            options = options,
            reverse = reversed.takeIf { sorts.isNotEmpty() },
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
            TileGrid(TileSizes.posterGrid(wide)) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Column {
                        Header("Music") { SelectButton(selection, selectKind) }
                        ViewTabs(
                            MusicView.entries.filter {
                                it != MusicView.Playlists ||
                                    nav.playlists.offersView(LibraryKind.music)
                            },
                            view,
                            { it.label },
                            trailing =
                                if (wide) null else ({ controls?.let { PhoneControls(it) } }),
                        ) {
                            view = it
                        }
                    }
                }
                if (wide && controls != null)
                    item(span = { GridItemSpan(maxLineSpan) }) { WideControls(controls) }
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
                                Held.Artist(artist.id, artist.name),
                                selection,
                                { nav.open(Route.Artist(artist.id)) },
                            ) { gesture ->
                                Column(
                                    gesture.dimmedOffline(artist.id),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    // The badge sits outside the circle's clip, on its square's
                                    // corner.
                                    Box(Modifier.fillMaxWidth().aspectRatio(Aspect.SQUARE)) {
                                        Art(
                                            artist.posterUrl,
                                            artColor(artist.id),
                                            Modifier.matchParentSize().clip(CircleShape),
                                            PlaceholderKind.Artist,
                                        )
                                        StatusBadges(isDownloaded(artist.id))
                                    }
                                    TileText(artist.name, null, centered = true)
                                }
                            }
                        }
                    }
                    MusicView.Playlists -> playlistCells(LibraryKind.music, nav) { creating = true }
                    MusicView.Stations -> stationCells(LibraryKind.music, nav, wide)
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
        if (pane)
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
                album.posterUrl,
                artColor(album.id),
                Modifier.fillMaxWidth().aspectRatio(Aspect.SQUARE).clip(MaterialTheme.shapes.small),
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
    Hold(Held.Song(song), selection, onClick, row = true) { gesture ->
        val tv = LocalTv.current
        // A television's focused row fills light under dark text, where the accent is too faint.
        val lit = LocalRowLit.current
        val color = if (current && !lit) Palette.accent else LocalContentColor.current
        Row(
            Modifier.fillMaxWidth()
                .then(gesture)
                .dimmedOffline(song.id)
                .padding(vertical = 12.dp, horizontal = if (tv) 12.dp else 0.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            number?.let {
                Text(
                    "$it",
                    Modifier.width(20.dp),
                    color = if (current && !lit) Palette.accent else rowDetail(Palette.dim),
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
                        color = rowDetail(Palette.dim),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
            }
            if (isDownloaded(song.id)) DownloadedMark()
            Text(Format.length(song.durationMs), color = rowDetail(Palette.dim), fontSize = 13.sp)
            // A television stars a song from its long-press menu, the row being one focus.
            if (!tv) FavoriteStar(song.id, FavoriteKind.song, compact = true)
        }
    }
}

/** An artist's or album's control row: Play, Shuffle, the star and More. */
@Composable
private fun MusicControls(
    subject: Subject,
    id: String,
    kind: FavoriteKind,
    playable: Boolean,
    menu: MenuSpec,
    onPlay: (shuffled: Boolean) -> Unit,
) {
    ControlRow(
        subject,
        play = { PlayPill(false, { onPlay(false) }, enabled = playable) },
        shuffle = { ShuffleButton({ onPlay(true) }, playable) },
        favorite = { FavoriteStar(id, kind) },
        more = { SubjectMore(menu) },
    )
}

/** Header art beside its text, for an artist or an album. */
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
private fun DetailPage(reload: suspend () -> Unit, content: LazyListScope.() -> Unit) {
    Refreshable(reload) {
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { BackBar("Back") }
            content()
            item { Box(Modifier.height(16.dp)) }
        }
    }
}

@Composable
fun ArtistScreen(id: String) {
    val nav = LocalNav.current
    val scope = nav.music?.scope
    val detail = rememberLoaded(id) { nav.musicLibrary.artist(id) }
    // Popular ranks plays, so a watch change to any of the artist's songs reads it again.
    val songs by
        produceState(emptySet<String>(), id) {
            value = nav.musicLibrary.songsBy(id).mapTo(mutableSetOf()) { it.id }
        }
    val played = rememberWatchRevision({ songs }, key = id)
    LaunchedEffect(played) {
        if (played == 0) return@LaunchedEffect
        val popular = nav.musicLibrary.popular(id) ?: return@LaunchedEffect
        detail.value = detail.value?.copy(popular = popular)
    }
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
    val menu = musicMenu(Subject.Artist, artist.id, artist.name)
    DetailPage(detail::reload) {
        item {
            MusicHeader(
                {
                    Art(
                        artist.posterUrl,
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
            MusicControls(Subject.Artist, artist.id, FavoriteKind.artist, playable, menu, play)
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
    val detail = rememberLoaded(id) { nav.musicLibrary.album(id) }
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
    val menu =
        musicMenu(
            Subject.Album,
            album.id,
            album.title,
            listOf(GoTo(MenuId.GoToArtist, album.artistId)),
        )
    DetailPage(detail::reload) {
        item {
            MusicHeader({ AlbumArt(album.id, album.posterUrl, 136.dp, 12.dp) }) {
                Text(
                    album.artistName,
                    Modifier.tvLink(LocalTv.current).clickable {
                        nav.open(Route.Artist(album.artistId))
                    },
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
            MusicControls(
                Subject.Album,
                album.id,
                FavoriteKind.album,
                d.songs.any { nav.canPlay(it.id) },
                menu,
            ) {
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
