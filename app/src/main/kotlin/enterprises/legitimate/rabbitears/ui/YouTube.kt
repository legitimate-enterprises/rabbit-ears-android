package enterprises.legitimate.rabbitears.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import enterprises.legitimate.rabbitears.R
import enterprises.legitimate.rabbitears.api.models.FavoriteKind
import enterprises.legitimate.rabbitears.api.models.LibraryKind
import enterprises.legitimate.rabbitears.api.models.PlaylistEntryKind
import enterprises.legitimate.rabbitears.api.models.PlaylistPlayOrderItem
import enterprises.legitimate.rabbitears.api.models.YouTubeVideo
import enterprises.legitimate.rabbitears.kit.CatalogModel
import enterprises.legitimate.rabbitears.kit.ChannelSort
import enterprises.legitimate.rabbitears.kit.Format
import enterprises.legitimate.rabbitears.kit.ListFilter
import enterprises.legitimate.rabbitears.kit.MediaSummary
import enterprises.legitimate.rabbitears.kit.PlaceholderKind
import enterprises.legitimate.rabbitears.kit.PlaylistRun
import enterprises.legitimate.rabbitears.kit.Rereads
import enterprises.legitimate.rabbitears.kit.SelectKind
import enterprises.legitimate.rabbitears.kit.Selection
import enterprises.legitimate.rabbitears.kit.Subject
import enterprises.legitimate.rabbitears.kit.Subline
import enterprises.legitimate.rabbitears.kit.VideoSort
import enterprises.legitimate.rabbitears.kit.caption
import enterprises.legitimate.rabbitears.kit.channelParts
import enterprises.legitimate.rabbitears.kit.formatLine
import enterprises.legitimate.rabbitears.kit.resumeProgress
import enterprises.legitimate.rabbitears.kit.status
import enterprises.legitimate.rabbitears.kit.watching
import enterprises.legitimate.rabbitears.ui.theme.Palette
import enterprises.legitimate.rabbitears.ui.theme.PillShape
import java.time.ZoneId
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class YouTubeView(val label: String) {
    Videos("Videos"),
    Channels("Channels"),
    Playlists("Playlists"),
    Stations("Stations"),
}

/** How many of a channel's other videos a video's page offers. */
private const val MORE = 12

private val Wide: Boolean
    @Composable get() = LocalWidth.current.wide

private fun LazyGridScope.row(content: @Composable () -> Unit) =
    item(span = { GridItemSpan(maxLineSpan) }) { content() }

@Composable
fun YouTubeTab() {
    val nav = LocalNav.current
    val model = nav.youtube
    var view by rememberSaveable { mutableStateOf(YouTubeView.Videos) }
    var sort by rememberStored("youtube.videoSort", VideoSort.Newest)
    var channelSort by rememberStored("youtube.channelSort", ChannelSort.Title)
    val list = "youtube.${view.name}"
    val reversed = rememberReversed(list)
    val filters = nav.filtersOf(list)
    var revision by remember { mutableIntStateOf(0) }
    val selection = remember { Selection() }
    val selectKind =
        when (view) {
            YouTubeView.Videos -> SelectKind.Video
            YouTubeView.Channels -> SelectKind.Channel
            YouTubeView.Playlists,
            YouTubeView.Stations -> null
        }
    LaunchedEffect(view) { selection.end() }
    // A kid's Playlists view shows only once something is shared with them.
    LaunchedEffect(nav.playlists) { if (!nav.playlists.loaded) nav.playlists.load() }
    LaunchedEffect(view) {
        if (view == YouTubeView.Playlists) nav.playlists.load()
        if (view == YouTubeView.Stations) nav.stations.load(LibraryKind.youtube)
    }
    var creating by remember { mutableStateOf(false) }
    if (creating) NewPlaylist(LibraryKind.youtube) { creating = false }
    // A channel's caption counts its unwatched videos.
    val counted = rememberWatchRevision(aggregate = view == YouTubeView.Channels, key = view)
    LaunchedEffect(model, revision, counted, channelSort, reversed.value) {
        model.loadChannels(channelSort, reversed.value)
    }
    // A list in an order or of a filter of watch state reads again; any other takes the catalog's.
    val derived = view == YouTubeView.Videos && Rereads.watchDerived(sort, filters.on)
    val watched = rememberWatchRevision(aggregate = derived, key = listOf(view, sort, filters.on))
    // A failed read is null, so the list keeps what it showed.
    val loaded =
        rememberLoaded(view, sort, reversed.value, filters, revision, watched) {
            if (view != YouTubeView.Videos) return@rememberLoaded null
            model
                .videos(
                    sort,
                    reversed.value,
                    unwatched = ListFilter.Unwatched in filters.on,
                    channelId = filters.pick,
                )
                .takeIf { model.error == null }
        }
    val downloadedOnly = nav.downloadedFilter.on
    val playable = rememberPlayable(downloadedOnly)
    // Favorites keeps only the videos starred themselves.
    val starred = nav.favorites.of(FavoriteKind.video).toSet()
    val catalog = nav.catalog.catalog.takeIf { nav.catalog.loaded && nav.catalog.error == null }
    val videos =
        loaded.value
            ?.filter {
                (playable == null || it.id in playable) &&
                    (ListFilter.Favorites !in filters.on || it.id in starred)
            }
            ?.map { if (derived || catalog == null) it else it.watching(catalog.watchState(it.id)) }
    val starredChannels = nav.favorites.of(FavoriteKind.channel).toSet()
    val channels =
        model.channels?.filter {
            (ListFilter.Unwatched !in filters.on || it.unwatchedCount > 0) &&
                (ListFilter.Favorites !in filters.on || it.id in starredChannels)
        }
    val reload: suspend () -> Unit = {
        coroutineScope {
            launch { model.loadChannels(channelSort, reversed.value) }
            launch { loaded.reload() }
            if (view == YouTubeView.Playlists) launch { nav.playlists.load() }
            if (view == YouTubeView.Stations) launch { nav.stations.load(LibraryKind.youtube) }
        }
    }
    val controls =
        if (view == YouTubeView.Channels)
            nav.controls(
                list,
                ChannelSort.entries.map {
                    Option(it.label, it == channelSort) { channelSort = it }
                },
                listOf(ListFilter.Unwatched, ListFilter.Favorites),
                "Show ${Format.plural(channels?.size ?: 0, "channel")}",
                downloaded = false,
                reverse = reversed,
            )
        else
            nav.controls(
                list,
                VideoSort.entries.map { Option(it.label, it == sort) { sort = it } },
                listOf(ListFilter.Unwatched, ListFilter.Favorites),
                "Show ${Format.plural(videos?.size ?: 0, "video")}",
                pickName = "Channel",
                options = model.channels.orEmpty().map { it.id to it.title },
                reverse = reversed,
            )
    val filtered = controls.active > 0
    val shown =
        (if (view == YouTubeView.Channels) channels?.map { it.id } else videos?.map { it.id })
            .orEmpty()
    val wide = Wide
    Refreshable(reload) {
        TileGrid(TileSizes.videoGrid(Wide), tvColumns = 4) {
            row {
                Column {
                    Header("YouTube", search = Route.YouTubeSearch) {
                        SelectButton(selection, selectKind)
                    }
                    ViewTabs(
                        YouTubeView.entries.filter {
                            it != YouTubeView.Playlists ||
                                nav.playlists.offersView(LibraryKind.youtube)
                        },
                        view,
                        { it.label },
                        trailing =
                            if (Wide || selectKind == null) null else ({ PhoneControls(controls) }),
                    ) {
                        view = it
                    }
                }
            }
            if (wide && selectKind != null) row { WideControls(controls) }
            model.error?.let { row { Text(it, color = Palette.accent) } }
            val none =
                when {
                    playable != null -> "Nothing downloaded here yet."
                    filtered -> "No videos match."
                    else -> "No videos yet."
                }
            when (view) {
                YouTubeView.Videos -> {
                    if (videos?.isEmpty() == true) row { Text(none, color = Palette.dim) }
                    items(videos.orEmpty(), key = { it.id }) {
                        VideoTile(it, channel = true, selection = selection) { revision++ }
                    }
                }
                YouTubeView.Playlists -> playlistCells(LibraryKind.youtube, nav) { creating = true }
                YouTubeView.Stations -> stationCells(LibraryKind.youtube, nav, wide)
                YouTubeView.Channels -> {
                    if (channels?.isEmpty() == true && filtered)
                        row { Text("You’re all caught up.", color = Palette.dim) }
                    items(channels.orEmpty(), key = { it.id }) { channel ->
                        Column(
                            Modifier.tvLift(LocalTv.current)
                                .pick(selection, channel.id) { nav.open(Route.Channel(channel.id)) }
                                .dimmedOffline(channel.id),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            // The badge sits outside the circle's clip, on its square's corner.
                            Box(Modifier.size(if (Wide) 120.dp else 96.dp)) {
                                Art(
                                    channel.posterUrl,
                                    artColor(channel.id),
                                    Modifier.matchParentSize().clip(CircleShape),
                                    PlaceholderKind.Channel,
                                )
                                model.statuses[channel.id]?.let { StatusDot(it) }
                                StatusBadges(isDownloaded(channel.id))
                            }
                            TileText(
                                channel.title,
                                Format.plural(channel.videoCount, "video"),
                                centered = true,
                            )
                        }
                    }
                }
            }
            row { Box(Modifier.height(80.dp)) }
        }
        SelectionBar(selection, selectKind, shown, Modifier.align(Alignment.BottomCenter)) {
            revision++
        }
    }
}

/** Search over video titles: what the server finds, newest first, once typing pauses. */
@Composable
fun YouTubeSearch() {
    val nav = LocalNav.current
    var query by rememberSaveable { mutableStateOf("") }
    var found by remember { mutableStateOf<List<YouTubeVideo>?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    val focus = remember { FocusRequester() }
    val tv = LocalTv.current
    // Back from one of its results, a search keeps the keyboard down; a television waits for Down
    // or a click to reach the field, and Back is the remote's.
    LaunchedEffect(Unit) { if (query.isEmpty() && !tv) focus.requestFocus() }
    LaunchedEffect(query, revision) {
        if (query.isBlank()) return@LaunchedEffect run { found = null }
        delay(CatalogModel.SEARCH_PAUSE_MS)
        found = nav.youtube.search(query)
    }
    TileGrid(TileSizes.videoGrid(Wide), tvColumns = 4) {
        row {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 64.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!tv) IconAction(R.drawable.ic_back, "Back", { nav.back() })
                OutlinedTextField(
                    query,
                    { query = it },
                    Modifier.weight(1f).focusRequester(focus),
                    placeholder = { Text("Search YouTube") },
                    leadingIcon = { Icon(painterResource(R.drawable.ic_search), null) },
                    singleLine = true,
                    shape = PillShape,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                )
            }
        }
        nav.youtube.error?.let { row { Text(it, color = Palette.accent) } }
        if (found?.isEmpty() == true) row { Text("No videos yet.", color = Palette.dim) }
        items(found.orEmpty(), key = { it.id }) { VideoTile(it, channel = true) { revision++ } }
        row { Box(Modifier.height(80.dp)) }
    }
}

/** The caption names the channel on the YouTube tab and the date on a channel. */
@Composable
private fun VideoTile(
    video: YouTubeVideo,
    channel: Boolean,
    selection: Selection? = null,
    replace: Boolean = false,
    changed: () -> Unit,
) {
    val nav = LocalNav.current
    val progress = video.resumeProgress()
    val show = {
        val route = Route.Video(video.id)
        if (replace) nav.replace(route) else nav.open(route)
    }
    Hold(Held.Video(video, changed), selection, show) { gesture ->
        Column(gesture.dimmedOffline(video.id)) {
            Art(
                video.posterUrl,
                artColor(video.id),
                Modifier.fillMaxWidth().aspectRatio(Aspect.WIDE).clip(MaterialTheme.shapes.small),
                PlaceholderKind.Video,
            ) {
                StatusDot(video.status())
                progress?.let { TileBar(it) }
                StatusBadges(
                    isDownloaded(video.id),
                    downloadedLabel(video.id),
                    overBar = progress != null,
                )
            }
            TileText(video.title, video.caption(showChannel = !channel))
        }
    }
}

@Composable
fun ChannelScreen(id: String) {
    val nav = LocalNav.current
    val model = nav.youtube
    val scope = rememberCoroutineScope()
    var version by remember { mutableIntStateOf(0) }
    val loaded = rememberLoaded(id, version) { model.channel(id) }
    val detail = loaded.value
    val watched =
        rememberWatchRevision({ loaded.value?.videos.orEmpty().mapTo(mutableSetOf()) { it.id } })
    LaunchedEffect(watched) { if (watched > 0) loaded.reload() }
    Refreshable(loaded::reload) {
        TileGrid(TileSizes.videoGrid(Wide), tvColumns = 4) {
            row { BackBar("Back") }
            val d =
                detail
                    ?: return@TileGrid row {
                        model.error?.let { ErrorNote(it) { scope.launch { loaded.reload() } } }
                    }
            val channel = d.channel
            row {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Art(
                        channel.posterUrl,
                        artColor(channel.id),
                        Modifier.size(if (Wide) 112.dp else 80.dp).clip(CircleShape),
                        PlaceholderKind.Channel,
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(channel.title, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Format.channelParts(channel).forEach { Text(it, color = Palette.dim) }
                        }
                    }
                }
            }
            row {
                val target =
                    d.videos.firstOrNull { it.positionMs > 0 && !it.watched }
                        ?: d.videos.firstOrNull()
                val resuming = target?.positionMs?.let { it > 0 } == true
                val shuffled =
                    d.videos
                        .takeIf { it.isNotEmpty() }
                        ?.shuffled()
                        ?.map {
                            PlaylistPlayOrderItem(it.id, it.id, PlaylistEntryKind.video, video = it)
                        }
                        ?.let { PlaylistRun(null, it) }
                val menu = channelMenu(channel) { version++ }
                ControlRow(
                    Subject.Channel,
                    play =
                        target?.let { video ->
                            {
                                PlayPill(
                                    resuming,
                                    {
                                        nav.play(
                                            video.id,
                                            if (resuming) video.positionMs else 0,
                                            title = video.title,
                                        )
                                    },
                                )
                            }
                        },
                    span = target?.title,
                    shuffle =
                        shuffled?.let { run ->
                            {
                                ShuffleButton(
                                    {
                                        nav.play(
                                            run.itemId,
                                            title = run.rows[run.index].video?.title,
                                            run = run,
                                        )
                                    },
                                )
                            }
                        },
                    watched = {
                        WatchedButton(d.status) {
                            scope.launch { if (model.setWatched(channel.id, it)) version++ }
                        }
                    },
                    favorite = { FavoriteStar(channel.id, FavoriteKind.channel) },
                    more = { SubjectMore(menu) },
                )
            }
            channel.overview?.let {
                row { Text(it, color = Palette.secondary, lineHeight = 21.sp) }
            }
            row { SectionTitle("Videos") }
            items(d.videos, key = { it.id }) { VideoTile(it, channel = false) { version++ } }
            row { Box(Modifier.height(8.dp)) }
        }
    }
}

@Composable
fun VideoScreen(id: String) {
    val nav = LocalNav.current
    val model = nav.youtube
    val scope = rememberCoroutineScope()
    var version by remember { mutableIntStateOf(0) }
    // The page's watch marks are the catalog's, which each watch change patches.
    val catalog = nav.catalog.catalog.takeIf { nav.catalog.loaded && nav.catalog.error == null }
    fun YouTubeVideo.marked() = catalog?.let { watching(it.watchState(this.id)) } ?: this
    val read by produceState<YouTubeVideo?>(null, id, version) { value = model.video(id) }
    val video = read?.marked()
    val media by produceState<MediaSummary?>(null, id) { value = nav.catalog.media(id) }
    val verdict = verdict(id)
    val together = rememberTogether(id, video?.title)
    val more by
        produceState(emptyList<YouTubeVideo>(), video?.channelId) {
            val channel = video?.channelId ?: return@produceState
            value = model.channel(channel)?.videos.orEmpty().filter { it.id != id }.take(MORE)
        }
    val around by
        produceState<Pair<YouTubeVideo?, YouTubeVideo?>>(null to null, id, version) {
            value = model.neighbors(id)
        }
    val uri = LocalUriHandler.current
    val tv = LocalTv.current
    val list = rememberLazyListState()
    CompositionLocalProvider(LocalPageList provides list) {
        androidx.compose.foundation.lazy.LazyColumn(
            Modifier.fillMaxSize(),
            list,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item { BackBar("Back") }
            val v = video ?: return@LazyColumn item { model.error?.let { Text(it) } }
            // A television sets the art beside the text, so Play is in view with the header whole.
            val art =
                @Composable { modifier: Modifier ->
                    Art(
                        v.posterUrl,
                        artColor(v.id),
                        modifier.clip(MaterialTheme.shapes.large),
                        PlaceholderKind.Video,
                    ) {
                        v.resumeProgress()?.let { TileBar(it) }
                    }
                }
            val text =
                @Composable { modifier: Modifier ->
                    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            v.title,
                            fontSize = 24.sp,
                            fontWeight = FontWeight.Bold,
                            lineHeight = 30.sp,
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            FlowRow(itemVerticalAlignment = Alignment.CenterVertically) {
                                Subline.video(v.durationMs, v.publishedOn, null)
                                    .takeIf { it.isNotEmpty() }
                                    ?.let { Text(it + Subline.SEP, color = Palette.dim) }
                                Text(
                                    v.channelTitle,
                                    Modifier.tvLink(LocalTv.current).clickable {
                                        nav.open(Route.Channel(v.channelId))
                                    },
                                    color = Palette.accent,
                                )
                            }
                            media?.formatLine()?.takeIf { it.isNotEmpty() }?.let { FormatLine(it) }
                        }
                        together?.let { TogetherLobby(it) }
                        val resuming = v.positionMs > 0
                        val menu = videoMenu(v, { version++ }, together)
                        ControlRow(
                            Subject.Video,
                            play = {
                                PlayButton(resuming, together, true) {
                                    nav.play(
                                        v.id,
                                        if (resuming) v.positionMs else 0,
                                        title = v.title,
                                    )
                                }
                            },
                            watched = {
                                WatchedButton(v.status()) {
                                    scope.launch { if (model.setWatched(v, it)) version++ }
                                }
                            },
                            favorite = { FavoriteStar(v.id, FavoriteKind.video) },
                            more = { SubjectMore(menu) },
                        )
                        v.overview
                            ?.takeIf { it.isNotBlank() }
                            ?.let { Text(it, color = Palette.secondary, lineHeight = 22.sp) }
                        Column {
                            SectionTitle("Details", Modifier.padding(bottom = 6.dp))
                            media
                                ?.chapterCount
                                ?.takeIf { it > 0 }
                                ?.let { KeyValue("Chapters") { Text("$it") } }
                            media
                                ?.takeIf { it.subtitles.isNotEmpty() }
                                ?.let { KeyValue("Subtitles") { Text(it.subtitleLine) } }
                            media?.videoLine?.let {
                                KeyValue("Video") { Text(verdictLine(it, verdict)) }
                            }
                            KeyValue("Added") { Text(added(v)) }
                            v.sourceUrl?.let { url ->
                                KeyValue("Source") {
                                    Text(
                                        "Open on YouTube",
                                        Modifier.tvLink(LocalTv.current).clickable {
                                            runCatching { uri.openUri(url) }
                                        },
                                        color = Palette.accent,
                                    )
                                }
                            }
                        }
                    }
                }
            if (tv)
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                        art(Modifier.width(280.dp).height(158.dp))
                        text(Modifier.weight(1f))
                    }
                }
            else {
                item {
                    art(
                        Modifier.widthIn(max = Layout.READING_MAX)
                            .fillMaxWidth()
                            .aspectRatio(Aspect.WIDE),
                    )
                }
                item { text(Modifier.widthIn(max = Layout.READING_MAX)) }
            }
            neighborItems("video", around.first?.marked(), around.second?.marked()) {
                Box(Modifier.width(170.dp)) {
                    VideoTile(it, channel = false, replace = true) { version++ }
                }
            }
            item {
                Strip("More from ${v.channelTitle}", more.map { it.marked() }) {
                    Box(Modifier.width(170.dp)) { VideoTile(it, channel = false) { version++ } }
                }
            }
        }
    }
}

/** The date and time added, in this device's zone and locale. */
private fun added(v: YouTubeVideo): String =
    Format.dateTime(v.addedAt.atZoneSameInstant(ZoneId.systemDefault()))
