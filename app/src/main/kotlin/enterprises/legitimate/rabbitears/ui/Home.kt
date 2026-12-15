package enterprises.legitimate.rabbitears.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import enterprises.legitimate.rabbitears.R
import enterprises.legitimate.rabbitears.api.models.HomeEntry
import enterprises.legitimate.rabbitears.api.models.HomeRowKind
import enterprises.legitimate.rabbitears.api.models.HomeRowSetting
import enterprises.legitimate.rabbitears.api.models.Item
import enterprises.legitimate.rabbitears.api.models.ItemKind
import enterprises.legitimate.rabbitears.api.models.YouTubeVideo
import enterprises.legitimate.rabbitears.kit.Catalog
import enterprises.legitimate.rabbitears.kit.Format
import enterprises.legitimate.rabbitears.kit.HomeCause
import enterprises.legitimate.rabbitears.kit.HomeRows
import enterprises.legitimate.rabbitears.kit.InContainer
import enterprises.legitimate.rabbitears.kit.OccasionShelf
import enterprises.legitimate.rabbitears.kit.PlaceholderKind
import enterprises.legitimate.rabbitears.kit.caption
import enterprises.legitimate.rabbitears.kit.inContainer
import enterprises.legitimate.rabbitears.kit.placeholderKind
import enterprises.legitimate.rabbitears.kit.resumeProgress
import enterprises.legitimate.rabbitears.ui.theme.Palette
import java.time.Duration
import java.time.LocalDate
import java.time.ZonedDateTime
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Home: the server's rows for the profile in its order: the title in progress with Also in
 * progress, then Next up, On now, a shelf for each occasion in season, Recently added and New from
 * your channels. Several in progress put the latest beside the others, one fills the width, none
 * leaves the row off.
 */
@Composable
fun Home() {
    val nav = LocalNav.current
    val model = nav.catalog
    val home = nav.home
    val rows = home.rows
    // Home's watch states, the server's or the replica's where newer, over the catalog's.
    val c =
        remember(model.catalog, rows) {
            model.catalog.with(rows.flatMap { r -> r.propertyEntries.mapNotNull { it.watchState } })
        }
    val wide = LocalWidth.current.wide
    val tv = LocalTv.current
    // A television shows Also in progress as a row, as the Apple TV app does.
    val beside = wide && !tv
    val tileWidth = if (tv) 190.dp else if (wide) 264.dp else 168.dp
    val open = { item: Item -> nav.open(Route.Details(item.id)) }
    HomeLoad(nav)
    val reload: suspend () -> Unit = {
        coroutineScope {
            launch { model.reload() }
            launch { home.load() }
        }
    }
    val poster: @Composable (Item) -> Unit = {
        TitleTile(it, Modifier.width(if (tv) 110.dp else if (wide) 160.dp else 112.dp))
    }

    Refreshable(reload) {
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            item { Header("Home") }
            model.error?.let { item { Text(it, color = Palette.accent) } }
            if (home.loaded && rows.isEmpty())
                item {
                    Text(
                        if (nav.app.me?.account?.isAdmin == true)
                            "Nothing here yet. Add a library in the admin console."
                        else "Nothing here yet.",
                        color = Palette.dim,
                    )
                }
            for (row in rows) {
                val entries = row.propertyEntries
                val items = entries.mapNotNull { it.item }
                when (row.kind) {
                    HomeRowKind.unknown_default_open_api -> Unit
                    HomeRowKind.continue_watching -> {
                        val hero = entries.first()
                        val also = entries.drop(1)
                        item {
                            if (also.isNotEmpty() && beside)
                                Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                                    Box(Modifier.weight(2f)) { EntryHero(c, hero, wide) }
                                    Column(
                                        Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        SectionTitle("Also in progress")
                                        also.forEach {
                                            val pick = it.pick(c, nav)
                                            MediaRow(
                                                pick.title,
                                                pick.caption,
                                                pick.open,
                                                {
                                                    Art(
                                                        pick.art,
                                                        artColor(pick.held.id),
                                                        Modifier.size(96.dp, 54.dp)
                                                            .clip(MaterialTheme.shapes.small),
                                                    )
                                                },
                                                downloaded = isDownloaded(pick.held.id),
                                                held = pick.held,
                                            )
                                        }
                                    }
                                }
                            else EntryHero(c, hero, wide)
                        }
                        if (!beside && also.isNotEmpty())
                            item {
                                Strip("Also in progress", also) {
                                    val pick = it.pick(c, nav)
                                    WideTile(
                                        pick.held,
                                        pick.art,
                                        pick.title,
                                        pick.caption,
                                        pick.open,
                                        Modifier.width(tileWidth),
                                        kind = pick.kind,
                                    )
                                }
                            }
                    }
                    HomeRowKind.next_up ->
                        item {
                            val scope = rememberCoroutineScope()
                            Strip(
                                HomeRows.name(HomeRowSetting.Kind.next_up),
                                entries.filter { it.item != null },
                            ) { entry ->
                                val it = entry.item!!
                                // A container's tile names its place where the show would be, and
                                // plays inside it.
                                val inside = entry.inContainer()
                                // Offline, a title the device lacks opens its page, where Play is
                                // disabled.
                                val playable =
                                    c.start(it)?.let { s -> nav.canPlay(s.itemId) } ?: true
                                WideTile(
                                    Held.Title(it),
                                    art(it),
                                    Catalog.title(it),
                                    inside?.line ?: c.caption(it),
                                    {
                                        // Plays as the title's menu does: resuming a position kept.
                                        val start = c.start(it)
                                        if (start == null || !playable) open(it)
                                        else if (inside != null)
                                            scope.launch {
                                                playContainer(nav, inside.container, inside.name)
                                            }
                                        else
                                            nav.play(
                                                start.itemId,
                                                start.positionMs,
                                                editionId = start.editionId,
                                            )
                                    },
                                    Modifier.width(tileWidth),
                                    kind = placeholderKind(it.kind),
                                    plays = c.playLabel(it).takeIf { playable },
                                    details = { open(it) },
                                )
                            }
                        }
                    HomeRowKind.on_now ->
                        item {
                            Strip(
                                HomeRows.name(HomeRowSetting.Kind.on_now),
                                entries.mapNotNull { it.station },
                            ) {
                                StationTile(it, Modifier.width(tileWidth), onNow = true)
                            }
                        }
                    HomeRowKind.occasion ->
                        row.occasion?.let { occasion ->
                            item(key = "occasion-${occasion.id}") {
                                Strip(
                                    OccasionShelf(occasion, items).title,
                                    items,
                                    SeeAll(occasion.name) { nav.open(Route.Occasion(occasion)) },
                                    poster,
                                )
                            }
                        }
                    HomeRowKind.recently_added ->
                        item {
                            Strip(
                                HomeRows.name(HomeRowSetting.Kind.recently_added),
                                items,
                                tile = poster,
                            )
                        }
                    HomeRowKind.new_videos ->
                        item {
                            Strip(
                                HomeRows.name(HomeRowSetting.Kind.new_videos),
                                entries.mapNotNull { it.video },
                            ) {
                                WideTile(
                                    Held.Video(it),
                                    it.posterUrl,
                                    it.title,
                                    it.caption(),
                                    { nav.open(Route.Video(it.id)) },
                                    Modifier.width(tileWidth),
                                    kind = PlaceholderKind.Video,
                                )
                            }
                        }
                }
            }
            item { Box(Modifier.height(8.dp)) }
        }
    }
}

/**
 * Asks the server for Home when it appears, the app returns to the foreground, the device's
 * calendar date turns, the profile's Hide kids' content changes, and the live counts of what its
 * rows hold move; for the watch rows alone on a watch change, at once for an item Home shows and at
 * most once a minute for any other, which may join Continue watching or Next up.
 */
@Composable
private fun HomeLoad(nav: Navigator) {
    var today by remember { mutableStateOf(LocalDate.now()) }
    var starts by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_START) {
        starts++
        today = LocalDate.now()
    }
    val live = nav.app.live
    // The revision counts from 0 on each showing, which loads Home whole.
    val showing = remember { Any() }
    val cause =
        HomeCause(
            rememberWatchRevision({ nav.home.shown }, aggregate = true, key = nav),
            listOf(
                showing,
                nav,
                starts,
                today,
                live.library,
                live.stations,
                live.household,
                live.progress,
                nav.catalog.hideKidsContent,
            ),
        )
    LaunchedEffect(cause) { nav.home.refresh(cause) }
    LaunchedEffect(today) {
        val midnight = today.plusDays(1).atStartOfDay(ZonedDateTime.now().zone)
        delay(maxOf(1_000L, Duration.between(ZonedDateTime.now(), midnight).toMillis()))
        today = LocalDate.now()
    }
}

/** What a tile or row of Also in progress shows. */
private class Pick(
    val held: Held,
    val art: String?,
    val title: String,
    val caption: String,
    val open: () -> Unit,
    val kind: PlaceholderKind,
)

/** A movie, episode or video in progress; an entry holds exactly one. */
private fun HomeEntry.pick(c: Catalog, nav: Navigator): Pick {
    val video =
        video
            ?: return item!!.let { item ->
                Pick(
                    Held.Title(item),
                    art(item),
                    c.heading(item),
                    listOfNotNull(c.leftCaption(item), inContainer()?.line).joinToString(" · "),
                    { nav.open(Route.Details(item.id)) },
                    placeholderKind(item.kind),
                )
            }
    return Pick(
        Held.Video(video),
        video.posterUrl,
        video.title,
        caption(video),
        { nav.open(Route.Video(video.id)) },
        PlaceholderKind.Video,
    )
}

@Composable
private fun EntryHero(c: Catalog, hero: HomeEntry, wide: Boolean) {
    val video = hero.video
    if (video != null) VideoHero(video, wide)
    else hero.item?.let { TitleHero(c, it, wide, hero.inContainer()) }
}

/** A wide tile's image: an episode's still, else the title's backdrop. */
private fun art(item: Item) =
    if (item.kind == ItemKind.episode) item.posterUrl else item.backdropUrl

/** A video's caption: `Workbench Weekly · 18m left`. */
private fun caption(video: YouTubeVideo) =
    listOfNotNull(
            video.channelTitle,
            video.durationMs?.let { Format.remaining(maxOf(0, it - video.positionMs)) },
        )
        .joinToString(" · ")

@Composable
private fun TitleHero(c: Catalog, item: Item, wide: Boolean, inside: InContainer?) {
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    Hero(
        Held.Title(item),
        art(item),
        c.heading(item),
        c.leftCaption(item, named = wide),
        c.progress(item.id),
        wide,
        details = { nav.open(Route.Details(item.id)) },
        play = {
            if (inside != null) scope.launch { playContainer(nav, inside.container, inside.name) }
            else {
                // The position belongs to one edition, which a resume plays.
                val watch = c.watchState(item.id)
                nav.play(item.id, watch?.positionMs ?: 0, editionId = watch?.editionId)
            }
        },
        playable = nav.canPlay(item.id),
        place = inside?.line,
    )
}

@Composable
private fun VideoHero(video: YouTubeVideo, wide: Boolean) {
    val nav = LocalNav.current
    Hero(
        Held.Video(video),
        video.posterUrl,
        video.title,
        caption(video),
        video.resumeProgress(),
        wide,
        details = { nav.open(Route.Video(video.id)) },
        play = { nav.play(video.id, video.positionMs, title = video.title) },
        playable = nav.canPlay(video.id),
        place = null,
    )
}

@Composable
private fun Hero(
    held: Held,
    art: String?,
    heading: String,
    caption: String,
    progress: Double?,
    wide: Boolean,
    details: () -> Unit,
    play: () -> Unit,
    playable: Boolean,
    place: String?,
) {
    // A television focuses the hero's buttons alone, and Resume again as Back shows Home.
    val opener = if (LocalTv.current) rememberTvOpener() else null
    val resume = Modifier.tvOpener(opener)
    Hold(held, null, details) { gesture ->
        Art(
            art,
            Color(0xFF17304A),
            Modifier.fillMaxWidth()
                .height(if (wide) 240.dp else 200.dp)
                .clip(MaterialTheme.shapes.large)
                .then(if (LocalTv.current) Modifier else gesture),
        ) {
            Box(
                Modifier.fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0.2f to Color(0x000A101A),
                            0.8f to Color(0xCC0A101A),
                        ),
                    )
                    .padding(if (wide) 32.dp else 20.dp),
                contentAlignment = Alignment.BottomStart,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        "Continue watching",
                        color = Palette.accent,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        heading,
                        fontSize = if (wide) 36.sp else 24.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(caption, color = Palette.secondary)
                    place?.let {
                        Text(
                            it,
                            color = Palette.secondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Row(
                        Modifier.padding(top = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Pill(
                            "Resume",
                            opener?.opening(play) ?: play,
                            resume,
                            primary = true,
                            icon = R.drawable.ic_play,
                            enabled = playable,
                        )
                        Pill("Details", opener?.opening(details) ?: details)
                    }
                }
            }
            progress?.let { TileBar(it, track = Color.White.copy(alpha = 0.18f)) }
        }
    }
}
