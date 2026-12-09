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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import enterprises.legitimate.rabbitears.R
import enterprises.legitimate.rabbitears.api.models.Audience
import enterprises.legitimate.rabbitears.api.models.DownloadTarget
import enterprises.legitimate.rabbitears.api.models.FavoriteKind
import enterprises.legitimate.rabbitears.api.models.YouTubeVideo
import enterprises.legitimate.rabbitears.kit.ChannelSort
import enterprises.legitimate.rabbitears.kit.Format
import enterprises.legitimate.rabbitears.kit.ListFilter
import enterprises.legitimate.rabbitears.kit.MediaSummary
import enterprises.legitimate.rabbitears.kit.PlaceholderKind
import enterprises.legitimate.rabbitears.kit.SelectKind
import enterprises.legitimate.rabbitears.kit.Selection
import enterprises.legitimate.rabbitears.kit.VideoSort
import enterprises.legitimate.rabbitears.kit.channelArt
import enterprises.legitimate.rabbitears.kit.channelParts
import enterprises.legitimate.rabbitears.kit.published
import enterprises.legitimate.rabbitears.kit.resumeProgress
import enterprises.legitimate.rabbitears.kit.status
import enterprises.legitimate.rabbitears.ui.theme.Palette
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class YouTubeView(val label: String) {
    Videos("Videos"),
    Channels("Channels"),
}

/** How many of a channel's other videos a video's page offers. */
private const val MORE = 12

private val Wide: Boolean
    @Composable get() = LocalWidth.current != WidthClass.Compact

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
    val selectKind = if (view == YouTubeView.Channels) SelectKind.Channel else SelectKind.Video
    LaunchedEffect(view) { selection.end() }
    val watched = nav.app.live.watched
    LaunchedEffect(model, revision, watched, channelSort, reversed.value) {
        model.loadChannels(channelSort, reversed.value)
    }
    // A failed read is null, so the list keeps what it showed.
    val loaded =
        rememberLoaded(view, sort, reversed.value, filters, revision, watched) {
            if (view != YouTubeView.Videos) return@rememberLoaded null
            model
                .videos(
                    sort,
                    reversed.value,
                    unwatched = ListFilter.Unwatched in filters.on,
                    inProgress = ListFilter.InProgress in filters.on,
                    channelId = filters.pick,
                )
                .takeIf { model.error == null }
        }
    val downloadedOnly = nav.downloadedFilter.on
    val playable = rememberPlayable(downloadedOnly)
    // Favorites keeps only the videos starred themselves.
    val starred = nav.favorites.of(FavoriteKind.video).toSet()
    val videos =
        loaded.value?.filter {
            (playable == null || it.id in playable) &&
                (ListFilter.Favorites !in filters.on || it.id in starred)
        }
    val channels =
        model.channels?.filter { ListFilter.Unwatched !in filters.on || it.unwatchedCount > 0 }
    val reload: suspend () -> Unit = {
        coroutineScope {
            launch { model.loadChannels(channelSort, reversed.value) }
            launch { loaded.reload() }
        }
    }
    val controls =
        if (view == YouTubeView.Channels)
            nav.controls(
                list,
                ChannelSort.entries.map {
                    Option(it.label, it == channelSort) { channelSort = it }
                },
                listOf(ListFilter.Unwatched),
                "Show ${Format.plural(channels?.size ?: 0, "channel")}",
                downloaded = false,
                reverse = reversed,
            )
        else
            nav.controls(
                list,
                VideoSort.entries.map { Option(it.label, it == sort) { sort = it } },
                listOf(ListFilter.Unwatched, ListFilter.InProgress, ListFilter.Favorites),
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
        LazyVerticalGrid(
            GridCells.Adaptive(if (Wide) 240.dp else 168.dp),
            Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(if (Wide) 16.dp else 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            row {
                Column {
                    Header("YouTube", search = Route.YouTubeSearch) {
                        SelectButton(selection, selectKind)
                    }
                    ViewTabs(
                        YouTubeView.entries,
                        view,
                        { it.label },
                        trailing = if (Wide) null else ({ PhoneControls(controls) }),
                    ) {
                        view = it
                    }
                }
            }
            if (wide) row { WideControls(controls) }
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
                YouTubeView.Channels -> {
                    if (channels?.isEmpty() == true && filtered)
                        row { Text("You're all caught up.", color = Palette.dim) }
                    items(channels.orEmpty(), key = { it.id }) { channel ->
                        Column(
                            Modifier.pick(selection, channel.id) {
                                    nav.open(Route.Channel(channel.id))
                                }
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
                            Text(
                                channel.title,
                                Modifier.padding(top = 6.dp),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
                            )
                            Text(
                                Format.plural(channel.videoCount, "video"),
                                fontSize = 12.sp,
                                color = Palette.dim,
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
    // Back from one of its results, a search keeps the keyboard down.
    LaunchedEffect(Unit) { if (query.isEmpty()) focus.requestFocus() }
    LaunchedEffect(query, revision) {
        if (query.isBlank()) return@LaunchedEffect run { found = null }
        delay(SEARCH_PAUSE_MS)
        found = nav.youtube.search(query)
    }
    LazyVerticalGrid(
        GridCells.Adaptive(if (Wide) 240.dp else 168.dp),
        Modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(if (Wide) 16.dp else 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        row {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 64.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconAction(R.drawable.ic_back, "Back", { nav.back() })
                OutlinedTextField(
                    query,
                    { query = it },
                    Modifier.weight(1f).focusRequester(focus),
                    placeholder = { Text("Search YouTube") },
                    leadingIcon = { Icon(painterResource(R.drawable.ic_search), null) },
                    singleLine = true,
                    shape = RoundedCornerShape(24.dp),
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

/** How long typing must pause before a search is sent. */
private const val SEARCH_PAUSE_MS = 250L

/** The caption names the channel on the YouTube tab and the date on a channel. */
@Composable
private fun VideoTile(
    video: YouTubeVideo,
    channel: Boolean,
    selection: Selection? = null,
    changed: () -> Unit,
) {
    val nav = LocalNav.current
    val caption =
        if (channel) listOfNotNull(video.channelTitle, video.durationMs?.let(Format::minutes))
        else
            listOfNotNull(
                video.durationMs?.let(Format::minutes),
                video.publishedOn?.let { Format.published(it) },
            )
    val progress = video.resumeProgress()
    Hold(Held.Video(video, changed), selection, { nav.open(Route.Video(video.id)) }) { gesture ->
        Column(gesture.dimmedOffline(video.id)) {
            Art(
                video.posterUrl,
                artColor(video.id),
                Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(MaterialTheme.shapes.small),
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
            TileText(video.title, caption.joinToString(" · "))
        }
    }
}

@Composable
fun ChannelScreen(id: String) {
    val nav = LocalNav.current
    val model = nav.youtube
    val scope = rememberCoroutineScope()
    var version by remember { mutableIntStateOf(0) }
    val loaded = rememberLoaded(id, version, nav.app.live.watched) { model.channel(id) }
    val detail = loaded.value
    Refreshable(loaded::reload) {
        LazyVerticalGrid(
            GridCells.Adaptive(if (Wide) 240.dp else 168.dp),
            Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(if (Wide) 16.dp else 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            row {
                BackBar("Back") {
                    detail?.let {
                        DownloadMore(
                            DownloadAsk(DownloadTarget(itemId = id), it.channel.title, false),
                        )
                    }
                }
            }
            val d =
                detail
                    ?: return@LazyVerticalGrid row {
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
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    d.videos.firstOrNull()?.let { newest ->
                        Pill(
                            "Play newest",
                            { nav.play(newest.id, newest.positionMs, title = newest.title) },
                            primary = true,
                            icon = R.drawable.ic_play,
                        )
                    }
                    WatchedButton(d.status) {
                        scope.launch { if (model.setWatched(channel.id, it)) version++ }
                    }
                }
            }
            if (!nav.app.isKid)
                row {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text("For", Modifier.weight(1f))
                        // Unmarked, a channel is for adults.
                        val marked = channel.audience ?: Audience.adults
                        SingleChoiceSegmentedButtonRow {
                            Audience.entries.forEachIndexed { index, audience ->
                                SegmentedButton(
                                    audience == marked,
                                    {
                                        scope.launch {
                                            if (model.setAudience(channel.id, audience)) version++
                                        }
                                    },
                                    SegmentedButtonDefaults.itemShape(index, Audience.entries.size),
                                    colors =
                                        SegmentedButtonDefaults.colors(
                                            activeContainerColor = Palette.accent,
                                            activeContentColor = Palette.onAccent,
                                        ),
                                ) {
                                    Text(audience.label)
                                }
                            }
                        }
                    }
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
    val video by
        produceState<YouTubeVideo?>(null, id, version, nav.app.live.watched) {
            value = model.video(id)
        }
    val media by produceState<MediaSummary?>(null, id) { value = nav.catalog.media(id) }
    val verdict = verdict(id)
    val together = rememberTogether(id, video?.title)
    val more by
        produceState(emptyList<YouTubeVideo>(), video?.channelId) {
            val channel = video?.channelId ?: return@produceState
            value = model.channel(channel)?.videos.orEmpty().filter { it.id != id }.take(MORE)
        }
    val uri = LocalUriHandler.current
    androidx.compose.foundation.lazy.LazyColumn(
        Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item { BackBar("Back") }
        val v = video ?: return@LazyColumn item { model.error?.let { Text(it) } }
        item {
            Art(
                v.posterUrl,
                artColor(v.id),
                Modifier.widthIn(max = 720.dp)
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(16.dp)),
                PlaceholderKind.Video,
            ) {
                v.resumeProgress()?.let { TileBar(it) }
            }
        }
        item {
            Column(
                Modifier.widthIn(max = 720.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    Modifier.clickable { nav.open(Route.Channel(v.channelId)) },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Art(
                        v.channelArt,
                        artColor(v.channelId),
                        Modifier.size(20.dp).clip(CircleShape),
                        PlaceholderKind.Channel,
                    )
                    Text(v.channelTitle, color = Palette.accent, fontWeight = FontWeight.Medium)
                }
                Text(v.title, fontSize = 24.sp, fontWeight = FontWeight.Bold, lineHeight = 30.sp)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    listOfNotNull(
                            v.durationMs?.let(Format::minutes),
                            v.publishedOn?.let(Format::date),
                        )
                        .forEach { Text(it, color = Palette.dim) }
                    v.height?.let { Tag(Format.resolution(it * 16 / 9, it)) }
                }
                together?.let { TogetherLobby(it) }
                val resuming = v.positionMs > 0
                DetailActions(
                    { m ->
                        if (together?.inSync == true)
                            Pill(
                                "Play together",
                                { scope.launch { together.play() } },
                                m,
                                primary = true,
                                icon = R.drawable.ic_play,
                            )
                        else
                            Pill(
                                if (resuming) "Resume" else "Play",
                                {
                                    nav.play(
                                        v.id,
                                        if (resuming) v.positionMs else 0,
                                        title = v.title,
                                    )
                                },
                                m,
                                primary = true,
                                icon = R.drawable.ic_play,
                            )
                    },
                ) {
                    WatchedButton(v.status()) {
                        scope.launch { if (model.setWatched(v, it)) version++ }
                    }
                    FavoriteStar(v.id, FavoriteKind.video)
                    VideoMore(v, { version++ }) { close ->
                        if (resuming)
                            MenuAction("Start over") {
                                close()
                                nav.play(v.id, 0, title = v.title)
                            }
                        if (nav.app.isKid && resuming)
                            MenuAction("Dismiss") {
                                close()
                                scope.launch { if (model.dismiss(v)) version++ }
                            }
                        together?.let { TogetherEntry(it, close) }
                    }
                }
                v.overview
                    ?.takeIf { it.isNotBlank() }
                    ?.let { Text(it, color = Palette.secondary, lineHeight = 22.sp) }
                Column {
                    SectionTitle("Details", Modifier.padding(bottom = 6.dp))
                    val key = if (Wide) 74.dp else 92.dp
                    media
                        ?.chapterCount
                        ?.takeIf { it > 0 }
                        ?.let { KeyValue("Chapters", key) { Text("$it") } }
                    media
                        ?.takeIf { it.subtitles.isNotEmpty() }
                        ?.let { KeyValue("Subtitles", key) { Text(it.subtitleLine) } }
                    media?.videoLine?.let {
                        KeyValue("Video", key) { Text(verdictLine(it, verdict)) }
                    }
                    KeyValue("Added", key) { Text(added(v)) }
                    v.sourceUrl?.let { url ->
                        KeyValue("Source", key) {
                            Text(
                                "Open on YouTube",
                                Modifier.clickable { runCatching { uri.openUri(url) } },
                                color = Palette.accent,
                            )
                        }
                    }
                }
            }
        }
        item {
            Strip("More from ${v.channelTitle}", more) {
                Box(Modifier.width(170.dp)) { VideoTile(it, channel = false) { version++ } }
            }
        }
    }
}

/** `Nov 14, 2026, 6:12 AM` in this device's zone. */
private fun added(v: YouTubeVideo): String =
    v.addedAt
        .atZoneSameInstant(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("MMM d, yyyy, h:mm a", Locale.US))
