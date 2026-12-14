package enterprises.legitimate.rabbitears.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.currentCompositeKeyHash
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import enterprises.legitimate.rabbitears.api.models.Item
import enterprises.legitimate.rabbitears.api.models.MusicAlbum
import enterprises.legitimate.rabbitears.api.models.MusicSong
import enterprises.legitimate.rabbitears.api.models.YouTubeVideo
import enterprises.legitimate.rabbitears.kit.GoTo
import enterprises.legitimate.rabbitears.kit.MenuId
import enterprises.legitimate.rabbitears.kit.Selection
import enterprises.legitimate.rabbitears.kit.Subject
import enterprises.legitimate.rabbitears.kit.WatchStatus
import enterprises.legitimate.rabbitears.kit.resumeProgress
import enterprises.legitimate.rabbitears.kit.status
import enterprises.legitimate.rabbitears.ui.theme.Palette
import kotlinx.coroutines.launch

/** A movie, show, season, episode, video, album, artist or song that a tile or row stands for. */
sealed interface Held {
    val id: String

    /** [local] is an action only this row has, which follows the shared ones. */
    class Title(
        val item: Item,
        val local: (@Composable (close: () -> Unit) -> Unit)? = null,
    ) : Held {
        override val id
            get() = item.id
    }

    /** [changed] runs after a write to the video's watched state, for a list that shows it. */
    class Video(val video: YouTubeVideo, val changed: () -> Unit = {}) : Held {
        override val id
            get() = video.id
    }

    /** A song, whose menu stars, downloads and adds it; a tap plays it. */
    class Song(val song: MusicSong) : Held {
        override val id
            get() = song.id
    }

    /** An album, whose menu plays, shuffles and stars it. */
    class Album(val album: MusicAlbum) : Held {
        override val id
            get() = album.id
    }

    /** An artist, whose menu only stars them. */
    class Artist(override val id: String, val name: String) : Held
}

/** The watched status its tile or row marks; null for what is not watched. */
@Composable
fun Held.status(): WatchStatus? =
    when (this) {
        is Held.Title -> LocalNav.current.catalog.catalog.let { it.status(it.item(id) ?: item) }
        is Held.Video -> video.status()
        is Held.Song,
        is Held.Album,
        is Held.Artist -> null
    }

/** The watched fraction its tile or row shows, as its menu's Play would resume. */
@Composable
fun Held.progress(): Double? =
    when (this) {
        is Held.Title ->
            LocalNav.current.catalog.catalog.let { it.resumeProgress(it.item(id) ?: item) }
        is Held.Video -> video.resumeProgress()
        is Held.Song,
        is Held.Album,
        is Held.Artist -> null
    }

/**
 * A tile or row's long press opens the menu of what [held] offers, anchored to it: Select where the
 * screen has a [selection], Play or Resume, Mark watched and Favorite, then the More of its page.
 * [content] takes the gesture to put on its root; [open] is its tap. [details], for a tile whose
 * tap plays, adds Go to details. On a television the gesture lifts it when focused, as a list [row]
 * or a tile, a long press of the remote's center opens the menu, and the one that opened a screen
 * takes focus again as Back shows its tab.
 */
@Composable
fun Hold(
    held: Held,
    selection: Selection?,
    open: () -> Unit,
    modifier: Modifier = Modifier,
    details: (() -> Unit)? = null,
    openLabel: String? = null,
    row: Boolean = false,
    content: @Composable (gesture: Modifier) -> Unit,
) {
    var shown by remember { mutableStateOf(false) }
    val close = { shown = false }
    val tv = LocalTv.current
    val back = LocalTvReturn.current
    val place = currentCompositeKeyHash
    val focus = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    if (back != null) LaunchedEffect(Unit) { if (back.claims(place)) focus.requestFocus() }
    val opens =
        if (back == null) open
        else
            ({
                back.opened(place)
                open()
            })
    val gesture =
        if (!tv) Modifier
        else
            Modifier.focusRequester(focus)
                .onFocusChanged { focused = it.isFocused }
                .tvLift(true, row)
    Box(modifier) {
        CompositionLocalProvider(
            LocalContentColor provides
                if (row && focused) Palette.ground else LocalContentColor.current,
        ) {
            content(gesture.pick(selection, held.id, { shown = true }, openLabel, opens))
        }
        when (held) {
            is Held.Title -> TitleHold(held, selection, shown, close, details)
            is Held.Video -> VideoHold(held, selection, shown, close, details)
            is Held.Song -> SongHold(held, selection, shown, close)
            is Held.Album -> AlbumHold(held, selection, shown, close)
            is Held.Artist -> ArtistHold(held, selection, shown, close)
        }
    }
}

@Composable
private fun TitleHold(
    held: Held.Title,
    selection: Selection?,
    shown: Boolean,
    close: () -> Unit,
    details: (() -> Unit)?,
) {
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val c = nav.catalog.catalog
    val item = c.item(held.id) ?: held.item
    val subject = Subject.of(item.kind)
    val start = c.start(item)
    val spec = itemMenu(item, extras = held.local?.let { local -> { dismiss -> local(dismiss) } })
    SubjectMenu(shown, close, spec) { dismiss ->
        HoldTop(
            subject,
            resuming = (start?.positionMs ?: 0) > 0,
            watched = c.status(item) == WatchStatus.Watched,
            starred = item.id in nav.favorites,
            close = dismiss,
            play = { start?.let { nav.play(it.itemId, it.positionMs, editionId = it.editionId) } },
            mark = { scope.launch { nav.catalog.setWatched(it, item) } },
            star = { scope.launch { nav.favorites.set(item.id, it) } },
            select = selection?.let { s -> { s.begin(held.id) } },
            enabled = start?.let { nav.canPlay(it.itemId) } ?: false,
        )
        details?.let {
            MenuAction("Go to details") {
                dismiss()
                it()
            }
        }
    }
}

@Composable
private fun VideoHold(
    held: Held.Video,
    selection: Selection?,
    shown: Boolean,
    close: () -> Unit,
    details: (() -> Unit)?,
) {
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val video = held.video
    val spec = videoMenu(video, held.changed)
    SubjectMenu(shown, close, spec) { dismiss ->
        HoldTop(
            Subject.Video,
            resuming = video.positionMs > 0,
            watched = video.watched,
            starred = video.id in nav.favorites,
            close = dismiss,
            play = { nav.play(video.id, video.positionMs, title = video.title) },
            mark = { scope.launch { if (nav.youtube.setWatched(video, it)) held.changed() } },
            star = { scope.launch { nav.favorites.set(video.id, it) } },
            select = selection?.let { s -> { s.begin(held.id) } },
            enabled = nav.canPlay(video.id),
        )
        details?.let {
            MenuAction("Go to details") {
                dismiss()
                it()
            }
        }
    }
}

@Composable
private fun SongHold(held: Held.Song, selection: Selection?, shown: Boolean, close: () -> Unit) {
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val spec = songMenu(held.song)
    SubjectMenu(shown, close, spec) { dismiss ->
        HoldTop(
            Subject.Song,
            resuming = false,
            watched = false,
            starred = held.id in nav.favorites,
            close = dismiss,
            play = { playSong(nav, held.song) },
            mark = {},
            star = { scope.launch { nav.favorites.set(held.id, it) } },
            select = selection?.let { s -> { s.begin(held.id) } },
            enabled = nav.canPlay(held.id),
        )
    }
}

@Composable
private fun AlbumHold(held: Held.Album, selection: Selection?, shown: Boolean, close: () -> Unit) {
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val album = held.album
    val spec =
        musicMenu(
            Subject.Album,
            album.id,
            album.title,
            listOf(GoTo(MenuId.GoToArtist, album.artistId)),
        )
    SubjectMenu(shown, close, spec) { dismiss ->
        HoldTop(
            Subject.Album,
            resuming = false,
            watched = false,
            starred = held.id in nav.favorites,
            close = dismiss,
            play = { playAlbum(nav, album, false) },
            mark = {},
            star = { scope.launch { nav.favorites.set(held.id, it) } },
            select = selection?.let { s -> { s.begin(held.id) } },
            enabled = nav.canPlay(album.id),
        )
    }
}

@Composable
private fun ArtistHold(
    held: Held.Artist,
    selection: Selection?,
    shown: Boolean,
    close: () -> Unit,
) {
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val spec = musicMenu(Subject.Artist, held.id, held.name)
    SubjectMenu(shown, close, spec) { dismiss ->
        HoldTop(
            Subject.Artist,
            resuming = false,
            watched = false,
            starred = held.id in nav.favorites,
            close = dismiss,
            play = { playArtist(nav, held.id, held.name) },
            mark = {},
            star = { scope.launch { nav.favorites.set(held.id, it) } },
            select = selection?.let { s -> { s.begin(held.id) } },
            enabled = nav.canPlay(held.id),
        )
    }
}

/** Plays one song, on the music player's scope: a start outlives this screen. */
internal fun playSong(nav: Navigator, song: MusicSong) {
    val music = nav.music ?: return
    music.scope.launch { music.play(listOf(song), source = song.albumTitle) }
}

internal fun playAlbum(nav: Navigator, album: MusicAlbum, shuffled: Boolean) {
    val music = nav.music ?: return
    music.scope.launch {
        val songs = nav.musicLibrary.album(album.id)?.songs ?: return@launch
        music.play(songs, source = album.title, shuffled = shuffled)
    }
}

internal fun playArtist(nav: Navigator, id: String, name: String, shuffled: Boolean = false) {
    val music = nav.music ?: return
    music.scope.launch {
        music.play(nav.musicLibrary.songsBy(id), source = name, shuffled = shuffled)
    }
}
