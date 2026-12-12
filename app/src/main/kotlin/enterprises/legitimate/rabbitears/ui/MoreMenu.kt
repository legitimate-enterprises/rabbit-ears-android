package enterprises.legitimate.rabbitears.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.painterResource
import enterprises.legitimate.rabbitears.R
import enterprises.legitimate.rabbitears.api.models.Audience
import enterprises.legitimate.rabbitears.api.models.DownloadTarget
import enterprises.legitimate.rabbitears.api.models.Item
import enterprises.legitimate.rabbitears.api.models.PlaylistKind
import enterprises.legitimate.rabbitears.api.models.YouTubeChannel
import enterprises.legitimate.rabbitears.api.models.YouTubeVideo
import enterprises.legitimate.rabbitears.kit.Catalog
import enterprises.legitimate.rabbitears.kit.TitleAction
import enterprises.legitimate.rabbitears.kit.TitleKind
import enterprises.legitimate.rabbitears.kit.titleActions
import enterprises.legitimate.rabbitears.ui.theme.Palette
import kotlinx.coroutines.launch

/**
 * The ⋮ menu of a page an adult can file: for a movie, show, season or episode [item], what
 * [titleActions] lists, then Add to playlist and Add to station, and last who a movie or show is
 * for. A page's own entries come first as [extras]. A kid has no menu unless the page has [extras].
 */
@Composable
fun MoreMenu(
    kind: PlaylistKind,
    id: String,
    item: Item? = null,
    collection: Boolean = false,
    editionId: String? = null,
    /** What Download names it in Preferences; a title [item] names itself. */
    name: String? = null,
    extras: (@Composable (close: () -> Unit) -> Unit)? = null,
) {
    val nav = LocalNav.current
    if (nav.app.isKid && extras == null && nav.downloads == null) return
    var open by remember { mutableStateOf(false) }
    Box {
        IconAction(R.drawable.ic_more, "More", { open = true })
        ActionMenu(
            open,
            { open = false },
            kind,
            id,
            item,
            collection,
            editionId,
            name,
            extras,
        )
    }
}

/**
 * The menu [MoreMenu] and a long press on a title share, with [extras] before and [after] what the
 * profile may do to it, and who it is for under them all. It stars the title and marks it watched
 * only when [favorite], as a long press's menu does; a page's star and watched button are beside
 * its Play. What its entries open is hosted here, outside the dropdown, so it outlives the menu
 * closing. Nothing is read until the menu opens.
 */
@Composable
fun ActionMenu(
    open: Boolean,
    close: () -> Unit,
    kind: PlaylistKind,
    id: String,
    item: Item? = null,
    collection: Boolean = false,
    editionId: String? = null,
    name: String? = null,
    extras: (@Composable (close: () -> Unit) -> Unit)? = null,
    after: (@Composable (close: () -> Unit) -> Unit)? = null,
    favorite: Boolean = false,
) {
    val nav = LocalNav.current
    var adding by remember { mutableStateOf<AddTarget?>(null) }
    var downloading by remember { mutableStateOf<DownloadAsk?>(null) }
    var choosingFor by remember { mutableStateOf(false) }
    LaunchedEffect(open) { if (!open) choosingFor = false }
    val scope = rememberCoroutineScope()
    DropdownMenu(open, close) {
        val shown = item?.let { nav.catalog.catalog.item(it.id) ?: it }
        // A season's or episode's For is its show's.
        val marked = shown?.let { nav.catalog.catalog.audienceOwner(it) }
        if (choosingFor && marked != null) {
            AudienceLevel(
                marked.shownAudience ?: Audience.adults,
                { choosingFor = false },
                {
                    close()
                    scope.launch { nav.catalog.setAudience(marked, it) }
                },
                if (marked.audience != null) {
                    {
                        close()
                        scope.launch { nav.catalog.useRating(marked.id) }
                    }
                } else null,
            )
            return@DropdownMenu
        }
        val actions =
            titleActions(
                    item?.let { TitleKind.of(it.kind) },
                    !nav.app.isKid,
                    item != null && nav.catalog.catalog.isInProgress(item.id),
                )
                .filter { favorite || (it != TitleAction.Favorite && it != TitleAction.Watched) }
        val target =
            if (collection) DownloadTarget(collectionId = id)
            else DownloadTarget(itemId = id, editionId = editionId)
        val ask =
            DownloadAsk(
                target,
                name ?: item?.let(Catalog::title).orEmpty(),
                kind == PlaylistKind.music,
            )
        extras?.invoke(close)
        item?.let { ItemActions(it, actions) }
        DownloadMenuItem(ask, close) { downloading = it }
        if (TitleAction.Playlist in actions) {
            if (item != null) HorizontalDivider(color = Palette.divider)
            if (TitleAction.Playlist in actions)
                MenuAction("Add to playlist") {
                    close()
                    adding = AddTarget.Playlist
                }
            if (TitleAction.Station in actions)
                MenuAction("Add to station") {
                    close()
                    adding = AddTarget.Station
                }
        }
        after?.invoke(close)
        if (marked != null && TitleAction.KidsContent in actions)
            AudienceRow(marked.shownAudience ?: Audience.adults) { choosingFor = true }
    }
    adding?.let { AddTo(it, kind, id, collection, editionId) { adding = null } }
    downloading?.let { DownloadDialog(it) { downloading = null } }
}

/**
 * A video's menu: Download, while it is in progress Dismiss, Go to channel and, when [favorite], an
 * adult's Mark as watched and its star, and last, for an adult, who its channel is for. Each closes
 * the menu, since the video shown is not read again until [changed] runs.
 */
@Composable
fun VideoMenu(
    open: Boolean,
    close: () -> Unit,
    video: YouTubeVideo,
    changed: () -> Unit,
    favorite: Boolean = false,
    extras: (@Composable (close: () -> Unit) -> Unit)? = null,
) {
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    var downloading by remember { mutableStateOf<DownloadAsk?>(null) }
    var choosingFor by remember { mutableStateOf(false) }
    LaunchedEffect(open) { if (!open) choosingFor = false }
    val actions = titleActions(TitleKind.Video, !nav.app.isKid, video.positionMs > 0)
    // Who the channel is for, read only once the menu opens.
    val channelFor by
        produceState<Audience?>(null, open, video.channelId) {
            value =
                if (open && TitleAction.KidsContent in actions)
                    nav.youtube.audience(video.channelId)
                else null
        }
    DropdownMenu(open, close) {
        channelFor
            ?.takeIf { choosingFor }
            ?.let { shown ->
                AudienceLevel(
                    shown,
                    { choosingFor = false },
                    { audience ->
                        close()
                        scope.launch {
                            if (nav.youtube.setAudience(video.channelId, audience)) changed()
                        }
                    },
                )
                return@DropdownMenu
            }
        extras?.invoke(close)
        DownloadMenuItem(
            DownloadAsk(DownloadTarget(itemId = video.id), video.title, false),
            close,
        ) {
            downloading = it
        }
        if (favorite && TitleAction.Watched in actions)
            MenuAction(if (video.watched) "Mark as unwatched" else "Mark as watched") {
                close()
                scope.launch { if (nav.youtube.setWatched(video, !video.watched)) changed() }
            }
        if (TitleAction.Dismiss in actions)
            MenuAction("Dismiss") {
                close()
                scope.launch { if (nav.youtube.dismiss(video)) changed() }
            }
        MenuAction("Go to channel") {
            close()
            nav.open(Route.Channel(video.channelId))
        }
        if (favorite && TitleAction.Favorite in actions)
            FavoriteMenuItem(video.id, TitleKind.Video.favoriteKind)
        channelFor?.let { AudienceRow(it) { choosingFor = true } }
    }
    downloading?.let { DownloadDialog(it) { downloading = null } }
}

/** The ⋮ of a video's page; [changed] runs after its watched state is written. */
@Composable
fun VideoMore(
    video: YouTubeVideo,
    changed: () -> Unit,
    extras: (@Composable (close: () -> Unit) -> Unit)? = null,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconAction(R.drawable.ic_more, "More", { open = true })
        VideoMenu(open, { open = false }, video, changed, extras = extras)
    }
}

/** A title's own settings, which stay open so several can be set at once. */
@Composable
private fun ItemActions(shown: Item, actions: List<TitleAction>) {
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val item = nav.catalog.catalog.item(shown.id) ?: shown
    if (TitleAction.Watched in actions) {
        val watched = nav.catalog.catalog.unwatchedCount(item.id) == 0
        MenuAction(if (watched) "Mark as unwatched" else "Mark as watched") {
            scope.launch { nav.catalog.setWatched(!watched, item) }
        }
    }
    if (TitleAction.Dismiss in actions)
        MenuAction("Dismiss") { scope.launch { nav.catalog.dismiss(item) } }
    if (TitleAction.Favorite in actions)
        FavoriteMenuItem(item.id, TitleKind.of(item.kind).favoriteKind)
}

/**
 * A menu's last row, under a divider: who it is for, [shown], opening [AudienceLevel] in its place.
 */
@Composable
fun AudienceRow(shown: Audience, divided: Boolean = true, open: () -> Unit) {
    if (divided) HorizontalDivider(color = Palette.divider)
    DropdownMenuItem(
        { Text("For: ${shown.label}") },
        open,
        leadingIcon = { Icon(painterResource(R.drawable.ic_people), null) },
        trailingIcon = { Icon(painterResource(R.drawable.ic_chevron_right), null) },
    )
}

/**
 * The menu turned to who it is for: back to the rest, then the three audiences with [shown]
 * checked, and Use rating when [useRating] clears a mark.
 */
@Composable
fun AudienceLevel(
    shown: Audience,
    back: () -> Unit,
    choose: (Audience) -> Unit,
    useRating: (() -> Unit)? = null,
) {
    DropdownMenuItem(
        { Text("For") },
        back,
        leadingIcon = { Icon(painterResource(R.drawable.ic_chevron_left), "Back") },
    )
    HorizontalDivider(color = Palette.divider)
    Audience.entries.forEach { Checked(it.label, it == shown) { choose(it) } }
    useRating?.let {
        HorizontalDivider(color = Palette.divider)
        MenuAction("Use rating", onClick = it)
    }
}

/**
 * The ⋮ of a channel's page: Download, and for an adult who the channel is for; [changed] runs
 * after a mark is written. Unmarked, a channel is for adults.
 */
@Composable
fun ChannelMore(channel: YouTubeChannel, changed: () -> Unit) {
    val nav = LocalNav.current
    val adult = !nav.app.isKid
    if (!adult && nav.downloads == null) return
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    var choosingFor by remember { mutableStateOf(false) }
    var downloading by remember { mutableStateOf<DownloadAsk?>(null) }
    val close = {
        open = false
        choosingFor = false
    }
    val shown = channel.shownAudience
    Box {
        IconAction(R.drawable.ic_more, "More", { open = true })
        DropdownMenu(open, close) {
            if (choosingFor)
                AudienceLevel(
                    shown,
                    { choosingFor = false },
                    { audience ->
                        close()
                        scope.launch {
                            if (nav.youtube.setAudience(channel.id, audience)) changed()
                        }
                    },
                )
            else {
                DownloadMenuItem(
                    DownloadAsk(DownloadTarget(itemId = channel.id), channel.title, false),
                    close,
                ) {
                    downloading = it
                }
                if (adult) AudienceRow(shown, nav.downloads != null) { choosingFor = true }
            }
        }
    }
    downloading?.let { DownloadDialog(it) { downloading = null } }
}
