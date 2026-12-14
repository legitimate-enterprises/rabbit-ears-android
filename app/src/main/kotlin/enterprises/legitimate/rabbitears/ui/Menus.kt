package enterprises.legitimate.rabbitears.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import enterprises.legitimate.rabbitears.api.models.DownloadTarget
import enterprises.legitimate.rabbitears.api.models.Item
import enterprises.legitimate.rabbitears.api.models.ItemKind
import enterprises.legitimate.rabbitears.api.models.MusicSong
import enterprises.legitimate.rabbitears.api.models.PlaylistKind
import enterprises.legitimate.rabbitears.api.models.YouTubeChannel
import enterprises.legitimate.rabbitears.api.models.YouTubeVideo
import enterprises.legitimate.rabbitears.kit.Catalog
import enterprises.legitimate.rabbitears.kit.GoTo
import enterprises.legitimate.rabbitears.kit.MenuContext
import enterprises.legitimate.rabbitears.kit.MenuId
import enterprises.legitimate.rabbitears.kit.Subject
import enterprises.legitimate.rabbitears.kit.WatchTogetherModel
import kotlinx.coroutines.launch

/** The kind of playlist or station a movie, show, season or episode is filed in. */
fun filingKind(kind: ItemKind) =
    if (kind == ItemKind.movie) PlaylistKind.movies else PlaylistKind.tv

/**
 * The More menu of a movie, show, season or episode. [inProgress] says whether the item is being
 * watched (an edition's own position, say), else its watch state decides; [together] is the Watch
 * together of the title Play plays; [extras] are the page's own entries ahead of For.
 */
@Composable
fun itemMenu(
    item: Item,
    editionId: String? = null,
    inProgress: Boolean? = null,
    together: WatchTogetherModel? = null,
    extras: (@Composable (close: () -> Unit) -> Unit)? = null,
): MenuSpec {
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val c = nav.catalog.catalog
    val shown = c.item(item.id) ?: item
    val owner = c.audienceOwner(shown)
    val show = c.show(shown)?.takeIf { it.id != shown.id }
    val season =
        c.parent(shown)?.takeIf { shown.kind == ItemKind.episode && it.kind == ItemKind.season }
    val goTo =
        listOfNotNull(
            show?.let { GoTo(MenuId.GoToShow, it.id) },
            season?.let { GoTo(MenuId.GoToSeason, it.id) },
        )
    val subject = checkNotNull(Subject.of(shown.kind)) { "A page of an unknown kind has no menu." }
    val progress = inProgress ?: c.isInProgress(shown.id)
    return MenuSpec(
        subject,
        shown.id,
        Catalog.title(shown),
        filingKind(shown.kind),
        DownloadTarget(itemId = shown.id, editionId = editionId),
        MenuContext(
            adult = !nav.app.isKid,
            downloads = nav.downloads != null,
            tv = LocalTv.current,
            inProgress = progress,
            together = together != null,
            goTo = goTo,
            page = nav.page,
        ),
        mark = owner?.audience,
        editionId = editionId,
        on =
            buildMap {
                put(MenuId.StartOver) { nav.play(shown.id, 0, editionId = editionId) }
                put(MenuId.Dismiss) { scope.launch { nav.catalog.dismiss(shown) } }
                show?.let { put(MenuId.GoToShow) { nav.open(Route.Details(it.id)) } }
                season?.let { put(MenuId.GoToSeason) { nav.open(Route.Details(it.id)) } }
            },
        together = together,
        audience = { audience ->
            owner?.let {
                scope.launch {
                    if (audience == null) nav.catalog.useRating(it.id)
                    else nav.catalog.setAudience(it, audience)
                }
            }
        },
        extras = extras,
    )
}

/**
 * A YouTube video's More menu; [changed] runs after a write the page shows. Its For is its
 * channel's, read when the menu opens.
 */
@Composable
fun videoMenu(
    video: YouTubeVideo,
    changed: () -> Unit,
    together: WatchTogetherModel? = null,
    extras: (@Composable (close: () -> Unit) -> Unit)? = null,
): MenuSpec {
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    return MenuSpec(
        Subject.Video,
        video.id,
        video.title,
        PlaylistKind.youtube,
        DownloadTarget(itemId = video.id),
        MenuContext(
            adult = !nav.app.isKid,
            downloads = nav.downloads != null,
            tv = LocalTv.current,
            inProgress = video.positionMs > 0,
            together = together != null,
            goTo = listOf(GoTo(MenuId.GoToChannel, video.channelId)),
            page = nav.page,
        ),
        readMark = { nav.youtube.audience(video.channelId) },
        together = together,
        on =
            mapOf(
                MenuId.StartOver to { nav.play(video.id, 0, title = video.title) },
                MenuId.Dismiss to { scope.launch { if (nav.youtube.dismiss(video)) changed() } },
                MenuId.GoToChannel to { nav.open(Route.Channel(video.channelId)) },
            ),
        audience = { audience ->
            audience?.let {
                scope.launch { if (nav.youtube.setAudience(video.channelId, it)) changed() }
            }
        },
        extras = extras,
    )
}

/** A channel's More menu; [changed] runs after its mark is written. Unmarked, it is adults'. */
@Composable
fun channelMenu(channel: YouTubeChannel, changed: () -> Unit): MenuSpec {
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    return MenuSpec(
        Subject.Channel,
        channel.id,
        channel.title,
        PlaylistKind.youtube,
        DownloadTarget(itemId = channel.id),
        MenuContext(
            adult = !nav.app.isKid,
            downloads = nav.downloads != null,
            page = nav.page,
            tv = LocalTv.current,
        ),
        mark = channel.shownAudience,
        audience = { audience ->
            audience?.let {
                scope.launch { if (nav.youtube.setAudience(channel.id, it)) changed() }
            }
        },
    )
}

/** The More menu of a song, album, artist or music playlist [id] named [name]. */
@Composable
fun musicMenu(
    subject: Subject,
    id: String,
    name: String,
    goTo: List<GoTo> = emptyList(),
    on: Map<MenuId, () -> Unit> = emptyMap(),
    extras: (@Composable (close: () -> Unit) -> Unit)? = null,
): MenuSpec {
    val nav = LocalNav.current
    return MenuSpec(
        subject,
        id,
        name,
        PlaylistKind.music,
        DownloadTarget(itemId = id),
        MenuContext(
            adult = !nav.app.isKid,
            downloads = nav.downloads != null,
            tv = LocalTv.current,
            goTo = goTo,
            page = nav.page,
        ),
        on =
            goTo.associate { go ->
                go.id to
                    {
                        nav.open(
                            if (go.id == MenuId.GoToArtist) Route.Artist(go.target)
                            else Route.Album(go.target),
                        )
                    }
            } + on,
        extras = extras,
    )
}

/** [musicMenu] of a song, which goes to its artist and its album. */
@Composable
fun songMenu(song: MusicSong, extras: (@Composable (close: () -> Unit) -> Unit)? = null) =
    musicMenu(
        Subject.Song,
        song.id,
        song.title,
        listOf(GoTo(MenuId.GoToArtist, song.artistId), GoTo(MenuId.GoToAlbum, song.albumId)),
        extras = extras,
    )
