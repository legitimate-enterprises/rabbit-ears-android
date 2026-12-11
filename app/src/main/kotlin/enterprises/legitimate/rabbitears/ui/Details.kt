package enterprises.legitimate.rabbitears.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import enterprises.legitimate.rabbitears.R
import enterprises.legitimate.rabbitears.SystemCapabilities
import enterprises.legitimate.rabbitears.api.models.Edition
import enterprises.legitimate.rabbitears.api.models.FavoriteKind
import enterprises.legitimate.rabbitears.api.models.Item
import enterprises.legitimate.rabbitears.api.models.ItemCredits
import enterprises.legitimate.rabbitears.api.models.ItemKind
import enterprises.legitimate.rabbitears.api.models.ItemRelated
import enterprises.legitimate.rabbitears.api.models.PlaylistKind
import enterprises.legitimate.rabbitears.api.models.Track
import enterprises.legitimate.rabbitears.api.models.Verdict
import enterprises.legitimate.rabbitears.kit.CapabilityGroup
import enterprises.legitimate.rabbitears.kit.Catalog
import enterprises.legitimate.rabbitears.kit.Editions
import enterprises.legitimate.rabbitears.kit.Format
import enterprises.legitimate.rabbitears.kit.FormatIcon
import enterprises.legitimate.rabbitears.kit.FormatPart
import enterprises.legitimate.rabbitears.kit.MediaSummary
import enterprises.legitimate.rabbitears.kit.OccasionShelf
import enterprises.legitimate.rabbitears.kit.PlaceholderKind
import enterprises.legitimate.rabbitears.kit.PlayTarget
import enterprises.legitimate.rabbitears.kit.PlaylistRun
import enterprises.legitimate.rabbitears.kit.Subline
import enterprises.legitimate.rabbitears.kit.formatLine
import enterprises.legitimate.rabbitears.kit.mergeCrew
import enterprises.legitimate.rabbitears.kit.placeholderKind
import enterprises.legitimate.rabbitears.kit.playable
import enterprises.legitimate.rabbitears.ui.theme.Palette
import kotlinx.coroutines.launch

/** Movie, Show, Season or Episode details, by the item's kind. */
@Composable
fun Details(id: String) {
    val nav = LocalNav.current
    val known = nav.catalog.catalog.item(id)
    // A search can find a title the catalog has not loaded yet; only that one is asked of the
    // server. Null until the server answers, then the item or why not.
    val answer by
        produceState<Result<Item>?>(null, id, known == null) {
            if (known == null) value = runCatching { nav.catalog.api.call { items.getItem(id) } }
        }
    val editions by
        produceState(emptyList<Edition>(), id, nav.app.live.library) {
            value = nav.catalog.editions(id)
        }
    val fetched = answer?.getOrNull()
    val item =
        known
            ?: fetched
            ?: return Column {
                BackBar("Back")
                if (answer != null) Text("Not available", color = Palette.dim)
            }
    val cuts = editions.ifEmpty { fetched?.editions.orEmpty() }
    Refreshable(nav.catalog::reload) {
        when (item.kind) {
            ItemKind.movie -> Movie(item, cuts)
            ItemKind.show -> Show(item)
            ItemKind.season -> Season(item)
            ItemKind.episode -> Episode(item, cuts)
        }
    }
}

@Composable
private fun credits(id: String): ItemCredits? {
    val nav = LocalNav.current
    return produceState<ItemCredits?>(null, id) { value = nav.catalog.credits(id) }.value
}

@Composable
private fun occasionRows(id: String): List<OccasionShelf> {
    val nav = LocalNav.current
    return produceState(emptyList<OccasionShelf>(), id) { value = nav.occasions.containing(id) }
        .value
}

/** One row per occasion in season the title is in, each of its other titles. */
private fun LazyListScope.occasionStrips(rows: List<OccasionShelf>, width: @Composable () -> Dp) {
    rows.forEach { row ->
        item(key = "occasion-${row.occasion.id}") {
            val open = LocalNav.current
            Strip(row.occasion.name, row.items) {
                PosterTile(
                    it,
                    open.catalog.catalog.caption(it),
                    { open.open(Route.Details(it.id)) },
                    Modifier.width(width()),
                    kind = placeholderKind(it.kind.value),
                )
            }
        }
    }
}

@Composable
private fun related(id: String): ItemRelated? {
    val nav = LocalNav.current
    return produceState<ItemRelated?>(null, id) { value = nav.catalog.related(id) }.value
}

@Composable
private fun media(id: String, fileId: String? = null): MediaSummary? {
    val nav = LocalNav.current
    return produceState<MediaSummary?>(null, id, fileId) { value = nav.catalog.media(id, fileId) }
        .value
}

/** `1080p H.264 · Direct play` and [after], the verdict green when nothing is converted. */
fun verdictLine(line: String, verdict: Verdict?, after: String = "") = buildAnnotatedString {
    append(line)
    verdict ?: return@buildAnnotatedString
    append(" · ")
    val free = verdict == Verdict.direct_play
    withStyle(SpanStyle(if (free) Palette.ok else Palette.accent)) {
        append(Format.verdict(verdict))
    }
    append(after)
}

/** How play would go on this device, asked again when the network changes. */
@Composable
internal fun verdict(id: String): Verdict? {
    val nav = LocalNav.current
    val context = LocalContext.current
    val capabilities = remember { SystemCapabilities(context) }
    var path by remember { mutableIntStateOf(0) }
    DisposableEffect(capabilities) {
        capabilities.onChange = { if (it == CapabilityGroup.Network) path++ }
        onDispose { capabilities.close() }
    }
    return produceState<Verdict?>(null, id, path) {
            value = nav.catalog.verdict(id, capabilities.facts())
        }
        .value
}

/** A details page: Back and the page's menu, then the sections, scrolling as one. */
@Composable
private fun Page(
    back: String,
    menu: @Composable RowScope.() -> Unit = {},
    content: LazyListScope.() -> Unit,
) {
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item { BackBar(back, menu) }
        content()
        item { Box(Modifier.height(16.dp)) }
    }
}

private val Wide: Boolean
    @Composable get() = LocalWidth.current != WidthClass.Compact

@Composable
private fun Poster(item: Item, width: Dp, radius: Dp = 12.dp, progress: Double? = null) {
    Art(
        item.posterUrl,
        artColor(item.id),
        Modifier.width(width).height(width * 1.5f).clip(RoundedCornerShape(radius)),
        placeholderKind(item.kind.value),
    ) {
        progress?.let { TileBar(it) }
    }
}

class EyebrowLink(val text: String, val onClick: () -> Unit)

/**
 * Title block beside the poster: an optional eyebrow of links, the title with its rating badge, and
 * the [meta] lines.
 */
@Composable
private fun Titles(
    eyebrow: List<EyebrowLink>,
    title: String,
    rating: String?,
    meta: @Composable () -> Unit,
    big: Boolean,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (eyebrow.isNotEmpty())
            FlowRow(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                eyebrow.forEachIndexed { i, link ->
                    if (i > 0) Text(Subline.SEP, color = Palette.accent)
                    Text(
                        link.text,
                        Modifier.clickable(onClick = link.onClick),
                        color = Palette.accent,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                title,
                Modifier.weight(1f, fill = false),
                fontSize = if (big) 36.sp else 24.sp,
                lineHeight = if (big) 44.sp else 30.sp,
                fontWeight = FontWeight.Medium,
            )
            rating?.let { RatingBadge(it) }
        }
        meta()
    }
}

/**
 * The facts line, the format line when there is a file to describe, and the goldenrod time left.
 */
@Composable
private fun Meta(facts: @Composable () -> Unit, media: MediaSummary? = null, left: String? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        facts()
        media?.formatLine()?.takeIf { it.isNotEmpty() }?.let { FormatLine(it) }
        left?.let { Text(it, color = Palette.accent, fontWeight = FontWeight.Medium) }
    }
}

@Composable
private fun Facts(text: String) {
    if (text.isNotEmpty()) Text(text, color = Palette.dim)
}

/** What Play's file offers, each part a generic icon and its words. */
@Composable
internal fun FormatLine(parts: List<FormatPart>) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        parts.forEach {
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    painterResource(
                        when (it.icon) {
                            FormatIcon.Resolution -> R.drawable.ic_format_screen
                            FormatIcon.Hdr -> R.drawable.ic_format_hdr
                            FormatIcon.Audio -> R.drawable.ic_format_audio
                            FormatIcon.Subtitles -> R.drawable.ic_format_captions
                        },
                    ),
                    null,
                    Modifier.size(16.dp),
                    tint = Palette.dim,
                )
                Text(it.text, color = Palette.dim, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun Overview(item: Item) {
    item.metadata
        ?.overview
        ?.takeIf { it.isNotBlank() }
        ?.let {
            Text(
                it,
                color = Palette.secondary,
                style =
                    MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, lineHeight = 22.sp),
            )
        }
}

@Composable
private fun WatchedAction(item: Item) {
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    WatchedButton(nav.catalog.catalog.status(item)) {
        scope.launch { nav.catalog.setWatched(it, item) }
    }
}

/** Previous and Next, each only when that neighbor exists, opening it in place of this page. */
@Composable
private fun NeighborEntries(related: ItemRelated?, episode: Boolean, close: () -> Unit) {
    val nav = LocalNav.current
    listOfNotNull(related?.previous?.let { "Previous" to it }, related?.next?.let { "Next" to it })
        .forEach { (word, neighbor) ->
            val name = if (episode) Format.episodeCode(neighbor) else Catalog.title(neighbor)
            MenuAction("$word: $name") {
                close()
                nav.replace(Route.Details(neighbor.id))
            }
        }
}

/** The editions, the one in use checked; a pick closes the menu. */
@Composable
private fun EditionEntries(
    editions: List<Edition>,
    current: Edition?,
    close: () -> Unit,
    onPick: (Edition) -> Unit,
) {
    Text(
        "Edition",
        Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        color = Palette.dim,
        style = MaterialTheme.typography.labelMedium,
    )
    editions.forEach {
        Checked(Editions.label(it), it.id == current?.id) {
            close()
            onPick(it)
        }
    }
}

/** With more than one audio track, a movie's pick of the one the player starts with. */
@Composable
private fun AudioEntries(
    media: MediaSummary,
    picked: String?,
    close: () -> Unit,
    onPick: (Track) -> Unit,
) {
    if (media.audioChoices.isEmpty()) return
    val current = media.audioTrack(picked)
    Text(
        "Audio",
        Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        color = Palette.dim,
        style = MaterialTheme.typography.labelMedium,
    )
    media.audioChoices.forEach {
        Checked(media.label(it), it.id == current?.id) {
            close()
            onPick(it)
        }
    }
}

/** Play or Resume of a show's or season's [target]; Resume keeps the saved position. */
@Composable
private fun PlayTargetPill(target: PlayTarget, modifier: Modifier) {
    val nav = LocalNav.current
    val t = target.item
    Pill(
        target.label,
        {
            nav.play(
                t.id,
                if (target.resuming) nav.catalog.catalog.watchState(t.id)?.positionMs ?: 0 else 0,
            )
        },
        modifier,
        primary = true,
        icon = R.drawable.ic_play,
        enabled = nav.canPlay(t.id),
    )
}

/** Shuffle over [titles] from the beginning of each; absent when none of them can play. */
@Composable
private fun ShuffleEntry(titles: List<Item>, close: () -> Unit) {
    val nav = LocalNav.current
    val playable = nav.catalog.offline.playable(titles)
    if (playable.isEmpty()) return
    MenuAction("Shuffle") {
        close()
        PlaylistRun.shuffled(playable)?.let { nav.play(it.itemId, 0, run = it) }
    }
}

/** Play for every member of a Watch together; the answer opens each one's player. */
@Composable
private fun PlayTogether(modifier: Modifier, onClick: () -> Unit) {
    Pill("Play together", onClick, modifier, primary = true, icon = R.drawable.ic_play)
}

private class Billed(val personId: String, val name: String, val photo: String?, val line: String?)

/** A row of people, each a photo, a name and below it a character or their jobs. */
@Composable
private fun PeopleRow(title: String, people: List<Billed>) {
    val nav = LocalNav.current
    Strip(title, people) { person ->
        Column(
            Modifier.width(if (Wide) 112.dp else 84.dp).clickable {
                nav.open(Route.Person(person.personId))
            },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Art(
                person.photo,
                avatarColor(person.personId),
                Modifier.size(64.dp).clip(CircleShape),
                PlaceholderKind.Person,
            )
            Text(
                person.name,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center,
                lineHeight = 16.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            person.line?.let {
                Text(
                    it,
                    fontSize = 12.sp,
                    color = Palette.dim,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun Cast(credits: ItemCredits?) =
    PeopleRow(
        "Cast",
        credits?.cast.orEmpty().map { Billed(it.personId, it.name, it.headshotUrl, it.character) },
    )

/** Hidden when the server names no crew. */
@Composable
private fun Crew(credits: ItemCredits?) {
    val crew = mergeCrew(credits?.crew.orEmpty())
    if (crew.isNotEmpty())
        PeopleRow("Crew", crew.map { Billed(it.personId, it.name, it.headshotUrl, it.jobs) })
}

@Composable
private fun DetailLines(
    lines: List<Pair<String, String>>,
    media: MediaSummary?,
    episode: Boolean,
    title: Boolean = true,
    verdict: Verdict? = null,
    audio: String? = null,
) {
    if (lines.isEmpty() && media == null) return
    val key = if (Wide) 74.dp else 92.dp
    Column {
        if (title) SectionTitle("Details", Modifier.padding(bottom = 6.dp))
        lines.forEach { (k, v) -> KeyValue(k, key) { Text(v) } }
        media ?: return
        media.audioTrack(audio)?.let { KeyValue("Audio", key) { Text(media.label(it)) } }
        if (media.subtitles.isNotEmpty()) KeyValue("Subtitles", key) { Text(media.subtitleLine) }
        media.videoLine?.let { video ->
            KeyValue("Video", key) { Text(verdictLine(video, verdict, " on this device")) }
        }
        if (!episode) KeyValue("File", key) { Text(media.fileLine, color = Palette.secondary) }
    }
}

/**
 * With more than one edition, the edition picked starts as the one the saved position belongs to,
 * and Resume is offered only for it.
 */
@Composable
private fun Movie(item: Item, editions: List<Edition>) {
    // Poster beside the text needs the room of an expanded window.
    val wide = LocalWidth.current == WidthClass.Expanded
    val nav = LocalNav.current
    val c = nav.catalog.catalog
    val credits = credits(item.id)
    val related = related(item.id)
    val occasions = occasionRows(item.id)
    val together = rememberTogether(item.id)
    val watch = c.watchState(item.id)
    var picked by remember(item.id) { mutableStateOf<String?>(null) }
    // Watch together always plays the default edition, so neither member picks one.
    val choosing = editions.size > 1 && together?.current == null
    val edition =
        if (choosing)
            editions.firstOrNull { it.id == picked } ?: Editions.preselected(editions, watch)
        else Editions.default(editions)
    val editionId = Editions.requested(editions, edition).takeIf { choosing }
    val fileId = Editions.described(editions, edition)
    val media = media(item.id, fileId)
    val verdict = verdict(item.id)
    // An audio pick names a track of the described file, so it goes when the file does.
    var audio by remember(item.id, fileId) { mutableStateOf<String?>(null) }
    val resuming = Editions.resumes(editions, edition, watch)
    val position = watch?.positionMs ?: 0
    val progress = c.progress(item.id).takeIf { resuming }
    val scope = rememberCoroutineScope()
    val inCollections by
        produceState(emptyList(), item.id) { value = nav.collections.ofMovie(item.id) }
    val meta =
        @Composable {
            Meta(
                { Facts(c.facts(item)) },
                media,
                c.remainingMs(item.id)?.let(Format::remaining),
            )
        }
    val actions =
        @Composable {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                together?.let { TogetherLobby(it) }
                DetailActions(
                    { m ->
                        if (together?.inSync == true)
                            PlayTogether(m) { scope.launch { together.play() } }
                        else
                            Pill(
                                if (resuming) "Resume" else "Play",
                                {
                                    nav.play(
                                        item.id,
                                        if (resuming) position else 0,
                                        audio,
                                        editionId = editionId,
                                    )
                                },
                                m,
                                primary = true,
                                icon = R.drawable.ic_play,
                                enabled = nav.canPlay(item.id),
                            )
                    },
                ) {
                    WatchedAction(item)
                    FavoriteStar(item.id, FavoriteKind.movie)
                    MoreMenu(
                        PlaylistKind.movies,
                        item.id,
                        item,
                        editionId = editionId,
                        extras = { close ->
                            if (resuming)
                                MenuAction("Start over") {
                                    close()
                                    nav.play(item.id, 0, audio, editionId = editionId)
                                }
                            if (nav.app.isKid && c.isInProgress(item.id))
                                MenuAction("Dismiss") {
                                    close()
                                    scope.launch { nav.catalog.dismiss(item) }
                                }
                            if (choosing)
                                EditionEntries(editions, edition, close) { picked = it.id }
                            media?.let { AudioEntries(it, audio, close) { t -> audio = t.id } }
                            together?.let { TogetherEntry(it, close) }
                            NeighborEntries(related, episode = false, close)
                        },
                    )
                }
            }
        }
    val lines = emptyList<Pair<String, String>>()
    Page("Back") {
        if (wide)
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                    Poster(item, 240.dp, 16.dp, progress)
                    Column(
                        Modifier.widthIn(max = 680.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Titles(emptyList(), c.detailTitle(item), c.rating(item), meta, big = true)
                        actions()
                        Overview(item)
                        DetailLines(
                            lines,
                            media,
                            false,
                            title = false,
                            verdict = verdict,
                            audio = audio,
                        )
                    }
                }
            }
        else {
            item {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    Poster(item, 112.dp, progress = progress)
                    Titles(emptyList(), c.detailTitle(item), c.rating(item), meta, big = false)
                }
            }
            item { actions() }
            item { Overview(item) }
        }
        Catalog.related(related).forEach { row ->
            item {
                Strip(row.collection.name, row.items) {
                    PosterTile(
                        it,
                        c.caption(it),
                        { nav.open(Route.Details(it.id)) },
                        Modifier.width(if (Wide) 112.dp else 84.dp),
                        kind = PlaceholderKind.Movie,
                    )
                }
            }
        }
        occasionStrips(occasions) { if (Wide) 112.dp else 84.dp }
        item { Cast(credits) }
        item { Crew(credits) }
        item { MovieCollections(inCollections, if (Wide) 112.dp else 84.dp) }
        if (!wide) item { DetailLines(lines, media, false, verdict = verdict, audio = audio) }
    }
}

@Composable
private fun Show(item: Item) {
    val wide = LocalWidth.current == WidthClass.Expanded
    val nav = LocalNav.current
    val c = nav.catalog.catalog
    val credits = credits(item.id)
    val occasions = occasionRows(item.id)
    val target = c.resumeTarget(item.id)
    val play = c.playTarget(item.id)
    val seasons = c.children(item.id).filter { it.kind == ItemKind.season }
    val left = target?.let { t ->
        c.remainingMs(t.id)?.let { "${Format.remaining(it)} in ${Format.episodeCode(t)}" }
    }
    val meta =
        @Composable {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Meta({ Facts(c.facts(item)) }, null, left)
            }
        }
    Page("Back") {
        item {
            Row(
                horizontalArrangement = Arrangement.spacedBy(if (wide) 32.dp else 16.dp),
                verticalAlignment = if (wide) Alignment.Top else Alignment.Bottom,
            ) {
                Poster(item, if (wide) 200.dp else 112.dp, progress = c.resumeProgress(item))
                Column(
                    Modifier.widthIn(max = 680.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Titles(emptyList(), c.detailTitle(item), c.rating(item), meta, big = wide)
                    if (wide) ShowActions(item, play, seasons)
                    if (wide) Overview(item)
                }
            }
        }
        if (!wide) {
            item { ShowActions(item, play, seasons) }
            item { Overview(item) }
        }
        item {
            Strip("Seasons", seasons) { season ->
                PosterTile(
                    season,
                    c.caption(season),
                    { nav.open(Route.Details(season.id)) },
                    Modifier.width(if (wide) 140.dp else 104.dp),
                    kind = PlaceholderKind.Show,
                )
            }
        }
        occasionStrips(occasions) { if (wide) 140.dp else 104.dp }
        item { Cast(credits) }
        item { Crew(credits) }
    }
}

@Composable
private fun ShowActions(show: Item, play: PlayTarget?, seasons: List<Item>) {
    val nav = LocalNav.current
    val c = nav.catalog.catalog
    DetailActions(
        play?.let { { m -> PlayTargetPill(it, m) } },
    ) {
        WatchedAction(show)
        FavoriteStar(show.id, FavoriteKind.show)
        MoreMenu(
            PlaylistKind.tv,
            show.id,
            show,
            extras = { close ->
                ShuffleEntry(c.episodes(show.id), close)
                (seasons.firstOrNull { it.id == play?.item?.parentId } ?: seasons.firstOrNull())
                    ?.let { season ->
                        MenuAction("Episodes") {
                            close()
                            nav.open(Route.Details(season.id))
                        }
                    }
            },
        )
    }
}

/** Shuffle over [titles] from the beginning of each; absent when none of them can play. */
@Composable
internal fun ShufflePill(titles: List<Item>) {
    val nav = LocalNav.current
    val playable = nav.catalog.offline.playable(titles)
    if (playable.isEmpty()) return
    Pill(
        "Shuffle",
        { PlaylistRun.shuffled(playable)?.let { nav.play(it.itemId, 0, run = it) } },
        icon = R.drawable.ic_shuffle,
    )
}

@Composable
private fun Season(item: Item) {
    val nav = LocalNav.current
    val c = nav.catalog.catalog
    val show = c.show(item)
    val episodes = c.children(item.id)
    val target = c.resumeTarget(item.id)
    val scope = rememberCoroutineScope()
    val twoPanes = LocalWidth.current == WidthClass.Expanded
    val heading =
        @Composable {
            Titles(
                listOfNotNull(
                    show?.let { s ->
                        EyebrowLink(Catalog.title(s)) { nav.open(Route.Details(s.id)) }
                    },
                ),
                c.detailTitle(item),
                c.rating(item),
                { Meta({ Facts(c.facts(item)) }) },
                big = false,
            )
        }
    val actions =
        @Composable {
            DetailActions(
                c.playTarget(item.id)?.let { { m -> PlayTargetPill(it, m) } },
            ) {
                WatchedAction(item)
                FavoriteStar(item.id, FavoriteKind.season)
                MoreMenu(
                    PlaylistKind.tv,
                    item.id,
                    item,
                    extras = { close -> ShuffleEntry(c.episodes(item.id), close) },
                )
            }
        }
    val back = "Back to ${show?.let(Catalog::title) ?: "show"}"
    if (twoPanes) {
        Column {
            BackBar(back)
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(48.dp)) {
                Column(
                    Modifier.width(340.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Poster(item, 180.dp, 16.dp, c.resumeProgress(item))
                    heading()
                    actions()
                    Overview(item)
                }
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(episodes, key = { it.id }) {
                        EpisodeRow(it, current = it.id == target?.id, wide = true)
                    }
                    item { Box(Modifier.height(16.dp)) }
                }
            }
        }
        return
    }
    Page(back) {
        item {
            Row(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                Poster(item, 80.dp, 8.dp, c.resumeProgress(item))
                heading()
            }
        }
        item { actions() }
        item { Overview(item) }
        item { SectionTitle("Episodes") }
        items(episodes, key = { it.id }) {
            EpisodeRow(
                it,
                current = it.id == target?.id,
                wide = LocalWidth.current != WidthClass.Compact,
            )
        }
    }
}

@Composable
private fun EpisodeRow(item: Item, current: Boolean, wide: Boolean) {
    val nav = LocalNav.current
    val c = nav.catalog.catalog
    Hold(Held.Title(item), null, { nav.open(Route.Details(item.id)) }) { gesture ->
        Row(
            Modifier.fillMaxWidth()
                .clip(MaterialTheme.shapes.medium)
                .background(if (current) Palette.raised else Color.Transparent)
                .then(gesture)
                .dimmedOffline(item.id)
                .padding(if (wide) 12.dp else 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Art(
                item.posterUrl,
                artColor(item.id),
                Modifier.width(if (wide) 176.dp else 120.dp)
                    .height(if (wide) 99.dp else 68.dp)
                    .clip(MaterialTheme.shapes.small),
                placeholderKind(item.kind.value),
            ) {
                StatusDot(c.status(item))
                c.progress(item.id)?.let { TileBar(it) }
                StatusBadges(
                    isDownloaded(item.id),
                    downloadedLabel(item.id),
                    overBar = c.progress(item.id) != null,
                )
            }
            Column(Modifier.weight(1f)) {
                Text(
                    "${item.episodeNumber ?: 0}. ${Catalog.title(item)}",
                    fontSize = if (wide) 17.sp else 15.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    buildAnnotatedString {
                        val line = c.caption(item, inContext = true)
                        append(line)
                        c.remainingMs(item.id)?.let {
                            withStyle(SpanStyle(color = Palette.accent)) {
                                append(
                                    (if (line.isEmpty()) "" else Subline.SEP) +
                                        Format.remaining(it),
                                )
                            }
                        }
                    },
                    fontSize = 12.sp,
                    color = Palette.dim,
                )
                item.metadata?.overview?.let {
                    Text(
                        it,
                        fontSize = 12.sp,
                        color = Palette.secondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun Episode(item: Item, editions: List<Edition>) {
    val nav = LocalNav.current
    val c = nav.catalog.catalog
    val credits = credits(item.id)
    val verdict = verdict(item.id)
    val related = related(item.id)
    val season = c.parent(item)
    val show = c.show(item)
    val together = rememberTogether(item.id)
    val watch = c.watchState(item.id)
    var picked by remember(item.id) { mutableStateOf<String?>(null) }
    // Watch together always plays the default edition, so neither member picks one.
    val choosing = editions.size > 1 && together?.current == null
    val edition =
        if (choosing)
            editions.firstOrNull { it.id == picked } ?: Editions.preselected(editions, watch)
        else Editions.default(editions)
    val editionId = Editions.requested(editions, edition).takeIf { choosing }
    val media = media(item.id, Editions.described(editions, edition))
    val resuming = Editions.resumes(editions, edition, watch)
    val position = watch?.positionMs ?: 0
    val scope = rememberCoroutineScope()
    val lines = emptyList<Pair<String, String>>()
    Page("Back to ${season?.let(Catalog::title) ?: "season"}") {
        item {
            Art(
                item.posterUrl,
                artColor(item.id),
                Modifier.widthIn(max = 720.dp)
                    .fillMaxWidth()
                    .height(if (Wide) 360.dp else 214.dp)
                    .clip(RoundedCornerShape(16.dp)),
                placeholderKind(item.kind.value),
            ) {
                c.progress(item.id)?.let { TileBar(it) }
            }
        }
        item {
            Column(
                Modifier.widthIn(max = 720.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Titles(
                    listOfNotNull(
                        show?.let { s ->
                            EyebrowLink(Catalog.title(s)) { nav.open(Route.Details(s.id)) }
                        },
                        season?.let { s ->
                            EyebrowLink(c.seasonName(s)) { nav.open(Route.Details(s.id)) }
                        },
                    ),
                    c.detailTitle(item),
                    c.rating(item),
                    {
                        Meta(
                            { Facts(c.facts(item)) },
                            media,
                            c.remainingMs(item.id)?.let(Format::remaining),
                        )
                    },
                    big = false,
                )
                together?.let { TogetherLobby(it) }
                DetailActions(
                    { m ->
                        if (together?.inSync == true)
                            PlayTogether(m) { scope.launch { together.play() } }
                        else
                            Pill(
                                if (resuming) "Resume" else "Play",
                                {
                                    nav.play(
                                        item.id,
                                        if (resuming) position else 0,
                                        editionId = editionId,
                                    )
                                },
                                m,
                                primary = true,
                                icon = R.drawable.ic_play,
                                enabled = nav.canPlay(item.id),
                            )
                    },
                ) {
                    WatchedAction(item)
                    FavoriteStar(item.id, FavoriteKind.episode)
                    MoreMenu(
                        PlaylistKind.tv,
                        item.id,
                        item,
                        editionId = editionId,
                        extras = { close ->
                            if (resuming)
                                MenuAction("Start over") {
                                    close()
                                    nav.play(item.id, 0, editionId = editionId)
                                }
                            if (nav.app.isKid && c.isInProgress(item.id))
                                MenuAction("Dismiss") {
                                    close()
                                    scope.launch { nav.catalog.dismiss(item) }
                                }
                            if (choosing)
                                EditionEntries(editions, edition, close) { picked = it.id }
                            together?.let { TogetherEntry(it, close) }
                            NeighborEntries(related, episode = true, close)
                        },
                    )
                }
                Overview(item)
                DetailLines(lines, media, true, verdict = verdict)
            }
        }
        item { Cast(credits) }
        item { Crew(credits) }
        c.nextEpisodes(item)
            .takeIf { it.isNotEmpty() }
            ?.let { next ->
                item {
                    Column(Modifier.widthIn(max = 720.dp)) {
                        SectionTitle("Next episode", Modifier.padding(bottom = 6.dp))
                        next.forEach { EpisodeRow(it, current = false, wide = Wide) }
                    }
                }
            }
    }
}
