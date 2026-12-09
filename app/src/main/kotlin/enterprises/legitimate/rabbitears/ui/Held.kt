package enterprises.legitimate.rabbitears.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import enterprises.legitimate.rabbitears.api.models.FavoriteKind
import enterprises.legitimate.rabbitears.api.models.Item
import enterprises.legitimate.rabbitears.api.models.ItemKind
import enterprises.legitimate.rabbitears.api.models.MusicAlbum
import enterprises.legitimate.rabbitears.api.models.MusicSong
import enterprises.legitimate.rabbitears.api.models.PlaylistKind
import enterprises.legitimate.rabbitears.api.models.YouTubeVideo
import enterprises.legitimate.rabbitears.kit.Selection
import enterprises.legitimate.rabbitears.kit.TitleKind
import enterprises.legitimate.rabbitears.kit.WatchStatus
import enterprises.legitimate.rabbitears.kit.resumeProgress
import enterprises.legitimate.rabbitears.kit.status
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
    class Artist(override val id: String) : Held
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
 * screen has a [selection], Play, then the actions of the title's page. [content] takes the gesture
 * to put on its root; [open] is its tap.
 */
@Composable
fun Hold(
    held: Held,
    selection: Selection?,
    open: () -> Unit,
    modifier: Modifier = Modifier,
    details: (() -> Unit)? = null,
    openLabel: String? = null,
    content: @Composable (gesture: Modifier) -> Unit,
) {
    var shown by remember { mutableStateOf(false) }
    val close = { shown = false }
    Box(modifier) {
        content(Modifier.pick(selection, held.id, { shown = true }, openLabel, open))
        when (held) {
            is Held.Title -> {
                val item = held.item
                ActionMenu(
                    shown,
                    close,
                    TitleKind.of(item.kind).playlistKind!!,
                    item.id,
                    item,
                    extras = { dismiss ->
                        SelectEntry(selection, held.id, dismiss)
                        PlayEntry(item, dismiss)
                        details?.let {
                            MenuAction("Go to details") {
                                dismiss()
                                it()
                            }
                            GoToShow(item, dismiss)
                        }
                    },
                    after = held.local,
                    favorite = true,
                )
            }
            is Held.Video ->
                VideoMenu(shown, close, held.video, held.changed, favorite = true) { dismiss ->
                    SelectEntry(selection, held.id, dismiss)
                    PlayEntry(held.video, dismiss)
                }
            is Held.Song ->
                ActionMenu(
                    shown,
                    close,
                    PlaylistKind.music,
                    held.id,
                    name = held.song.title,
                    extras = { dismiss ->
                        SelectEntry(selection, held.id, dismiss)
                        FavoriteMenuItem(held.id, FavoriteKind.song)
                    },
                )
            is Held.Album ->
                DropdownMenu(shown, close) {
                    SelectEntry(selection, held.id, close)
                    PlayEntry(held.album, false, close)
                    PlayEntry(held.album, true, close)
                    FavoriteMenuItem(held.id, FavoriteKind.album)
                }
            is Held.Artist ->
                DropdownMenu(shown, close) {
                    SelectEntry(selection, held.id, close)
                    FavoriteMenuItem(held.id, FavoriteKind.artist)
                }
        }
    }
}

/** An episode's show, from a tile that plays the episode. */
@Composable
private fun GoToShow(item: Item, close: () -> Unit) {
    val nav = LocalNav.current
    if (item.kind != ItemKind.episode) return
    val show = nav.catalog.catalog.show(item) ?: return
    MenuAction("Go to show") {
        close()
        nav.open(Route.Details(show.id))
    }
}

/** What a long press did before the menu: begin selecting with this one picked. */
@Composable
private fun SelectEntry(selection: Selection?, id: String, close: () -> Unit) {
    if (selection == null) return
    MenuAction("Select") {
        close()
        selection.begin(id)
    }
}

@Composable
private fun PlayEntry(item: Item, close: () -> Unit) {
    val nav = LocalNav.current
    val start = nav.catalog.catalog.let { it.start(it.item(item.id) ?: item) } ?: return
    MenuAction(
        if (start.positionMs > 0) "Resume" else "Play",
        nav.canPlay(start.itemId),
        "Needs the server".takeUnless { nav.canPlay(start.itemId) },
    ) {
        close()
        nav.play(start.itemId, start.positionMs, editionId = start.editionId)
    }
}

@Composable
private fun PlayEntry(album: MusicAlbum, shuffled: Boolean, close: () -> Unit) {
    val nav = LocalNav.current
    MenuAction(
        if (shuffled) "Shuffle" else "Play",
        nav.canPlay(album.id),
        "Needs the server".takeUnless { nav.canPlay(album.id) },
    ) {
        close()
        val music = nav.music ?: return@MenuAction
        music.scope.launch {
            val songs = nav.musicLibrary.album(album.id)?.songs ?: return@launch
            music.play(songs, source = album.title, shuffled = shuffled)
        }
    }
}

@Composable
private fun PlayEntry(video: YouTubeVideo, close: () -> Unit) {
    val nav = LocalNav.current
    MenuAction(
        if (video.positionMs > 0) "Resume" else "Play",
        nav.canPlay(video.id),
        "Needs the server".takeUnless { nav.canPlay(video.id) },
    ) {
        close()
        nav.play(video.id, video.positionMs, title = video.title)
    }
}
