package enterprises.legitimate.rabbitears.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import enterprises.legitimate.rabbitears.api.models.DownloadTarget
import enterprises.legitimate.rabbitears.api.models.FavoriteKind
import enterprises.legitimate.rabbitears.api.models.PlaylistKind
import enterprises.legitimate.rabbitears.api.models.PlaylistPlayOrderItem
import enterprises.legitimate.rabbitears.kit.Container
import enterprises.legitimate.rabbitears.kit.MenuContext
import enterprises.legitimate.rabbitears.kit.MenuId
import enterprises.legitimate.rabbitears.kit.Place
import enterprises.legitimate.rabbitears.kit.PlaylistRun
import enterprises.legitimate.rabbitears.kit.Subject
import enterprises.legitimate.rabbitears.kit.WatchStatus
import enterprises.legitimate.rabbitears.kit.rowsStatus
import kotlinx.coroutines.launch

/**
 * The profile's place in [container], read again when [version] moves or the server says a place
 * moved; null for none, and always for a [container] that keeps none, as a music playlist.
 */
@Composable
fun rememberPlace(
    container: Container,
    keeps: Boolean,
    version: Int = 0,
    enabled: Boolean = true,
): Place? {
    val nav = LocalNav.current
    val heard = nav.app.live.progress
    return produceState<Place?>(null, container.id, keeps, version, heard, enabled) {
            value = if (keeps && enabled) nav.progress.place(container) else null
        }
        .value
}

/** The play order of [container], read again when [version] moves. */
@Composable
fun rememberRows(
    container: Container,
    version: Int = 0,
    enabled: Boolean = true,
): List<PlaylistPlayOrderItem> {
    val nav = LocalNav.current
    return produceState(emptyList<PlaylistPlayOrderItem>(), container.id, version, enabled) {
            if (enabled) value = nav.progress.rows(container).orEmpty()
        }
        .value
}

/** Marks every one of [rows] watched, or unwatched: titles through the catalog, videos apart. */
suspend fun markRows(nav: Navigator, rows: List<PlaylistPlayOrderItem>, watched: Boolean) {
    nav.catalog.setWatched(watched, rows.mapNotNull { it.item })
    rows
        .mapNotNull { it.video?.id }
        .takeIf { it.isNotEmpty() }
        ?.let { nav.youtube.setWatched(it, watched) }
}

/** The watched button of a container: a tap marks every one of [rows] watched, or unwatched. */
@Composable
fun RowsWatched(rows: List<PlaylistPlayOrderItem>, changed: () -> Unit) {
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    WatchedButton(rowsStatus(rows, nav.catalog.catalog)) { watched ->
        scope.launch {
            markRows(nav, rows, watched)
            changed()
        }
    }
}

/**
 * Plays [container] as a run that moves its place on: from row [index], or from the place it is at,
 * where an item in progress resumes at its position. Does nothing when its rows cannot be read.
 */
suspend fun playContainer(nav: Navigator, container: Container, name: String, index: Int? = null) {
    val place = if (index == null) nav.progress.place(container) else null
    val run = nav.progress.run(container, name, index ?: place?.startIndex) ?: return
    val row = run.rows[run.index]
    val position =
        if (place?.inProgress == true)
            row.video?.positionMs ?: nav.catalog.catalog.watchState(row.itemId)?.positionMs ?: 0
        else 0
    nav.play(run.itemId, position, title = row.video?.title, run = run, editionId = run.editionId)
}

/** Shuffle over [rows]: one random order of them, a run that keeps no place. */
fun shuffleRun(rows: List<PlaylistPlayOrderItem>): PlaylistRun? =
    rows.takeIf { it.isNotEmpty() }?.shuffled()?.let { PlaylistRun(null, it) }

/**
 * The More menu of a playlist or collection [id]: its place's own entries while [place] is set,
 * then Watch Together, Download, Add to, and its owner's [ownerIds] under [ownerOn]. [changed] runs
 * once a place has been written, after it reaches the server where it can.
 */
@Composable
fun containerMenu(
    subject: Subject,
    container: Container,
    name: String,
    kind: PlaylistKind,
    rows: List<PlaylistPlayOrderItem>,
    place: Place?,
    changed: () -> Unit,
    together: enterprises.legitimate.rabbitears.kit.WatchTogetherModel? = null,
    ownerIds: List<MenuId> = emptyList(),
    ownerOn: Map<MenuId, () -> Unit> = emptyMap(),
): MenuSpec {
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val collection = container is Container.OfCollection
    fun written(write: suspend () -> Unit) {
        scope.launch {
            write()
            nav.catalog.queue.flush()
            changed()
        }
    }
    val ids: suspend () -> List<String> = { rows.map { it.itemId } }
    val startOver: () -> Unit = {
        rows.firstOrNull()?.let { first -> written { nav.progress.startOver(container, first) } }
    }
    val skip: () -> Unit = {
        place
            ?.takeIf { it.index < rows.size }
            ?.let { written { nav.progress.skip(container, it.index, rows) } }
    }
    return MenuSpec(
        subject,
        container.id,
        name,
        kind,
        if (collection) DownloadTarget(collectionId = container.id)
        else DownloadTarget(playlistId = container.id),
        MenuContext(
            adult = !nav.app.isKid,
            downloads = nav.downloads != null,
            hasProgress = place != null,
            together = together != null,
            page = nav.page,
            owner = ownerIds,
            tv = LocalTv.current,
        ),
        collection = collection,
        on =
            mapOf(
                MenuId.StartOver to startOver,
                MenuId.SkipToNext to skip,
                MenuId.ClearProgress to { written { nav.progress.clear(container) } },
            ) + ownerOn,
        together = together,
        itemIds = ids.takeIf { !collection },
    )
}

/** What favorites a container as its subject names it. */
fun Container.favoriteKind() =
    if (this is Container.OfCollection) FavoriteKind.collection else FavoriteKind.playlist

/**
 * A container tile's long-press menu: Play or Resume, Mark as watched and Favorite, then its More.
 * Its place and rows are read once it first opens ([shown]), and its dialogs outlive it closing.
 */
@Composable
fun ContainerHoldMenu(
    subject: Subject,
    container: Container,
    name: String,
    kind: PlaylistKind,
    shown: Boolean,
    close: () -> Unit,
    play: suspend () -> Unit,
    owner: OwnerActions? = null,
) {
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    var version by remember { mutableIntStateOf(0) }
    val place = rememberPlace(container, subject.keepsProgress, version, shown)
    val rows = rememberRows(container, version, shown)
    val spec =
        containerMenu(
            subject,
            container,
            name,
            kind,
            rows,
            place,
            { version += 1 },
            ownerIds = owner?.ids.orEmpty(),
            ownerOn = owner?.on.orEmpty(),
        )
    SubjectMenu(shown, close, spec) { dismiss ->
        HoldTop(
            subject,
            resuming = place?.resuming == true,
            watched = rowsStatus(rows, nav.catalog.catalog) == WatchStatus.Watched,
            starred = container.id in nav.favorites,
            close = dismiss,
            play = { scope.launch { play() } },
            mark = { scope.launch { markRows(nav, rows, it) } },
            star = {
                scope.launch { nav.favorites.set(container.id, it, container.favoriteKind()) }
            },
        )
    }
}
