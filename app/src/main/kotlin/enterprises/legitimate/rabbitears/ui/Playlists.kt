package enterprises.legitimate.rabbitears.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import enterprises.legitimate.rabbitears.R
import enterprises.legitimate.rabbitears.api.models.DownloadTarget
import enterprises.legitimate.rabbitears.api.models.FavoriteKind
import enterprises.legitimate.rabbitears.api.models.Playlist
import enterprises.legitimate.rabbitears.api.models.PlaylistEntry
import enterprises.legitimate.rabbitears.api.models.PlaylistEntryKind
import enterprises.legitimate.rabbitears.api.models.PlaylistKind
import enterprises.legitimate.rabbitears.api.models.PlaylistShareAccess
import enterprises.legitimate.rabbitears.api.models.Station
import enterprises.legitimate.rabbitears.kit.Container
import enterprises.legitimate.rabbitears.kit.CustomImageModel
import enterprises.legitimate.rabbitears.kit.Editions
import enterprises.legitimate.rabbitears.kit.Format
import enterprises.legitimate.rabbitears.kit.ImageRequest
import enterprises.legitimate.rabbitears.kit.ImageTarget
import enterprises.legitimate.rabbitears.kit.MenuId
import enterprises.legitimate.rabbitears.kit.Place
import enterprises.legitimate.rabbitears.kit.PlaceholderKind
import enterprises.legitimate.rabbitears.kit.PlaylistRun
import enterprises.legitimate.rabbitears.kit.ProfileColors
import enterprises.legitimate.rabbitears.kit.SmartDraft
import enterprises.legitimate.rabbitears.kit.StatusMark
import enterprises.legitimate.rabbitears.kit.Subject
import enterprises.legitimate.rabbitears.kit.artId
import enterprises.legitimate.rabbitears.kit.artUrl
import enterprises.legitimate.rabbitears.kit.caption
import enterprises.legitimate.rabbitears.kit.editsRules
import enterprises.legitimate.rabbitears.kit.isCurrentEntry
import enterprises.legitimate.rabbitears.kit.isEditable
import enterprises.legitimate.rabbitears.kit.isOwned
import enterprises.legitimate.rabbitears.kit.isShared
import enterprises.legitimate.rabbitears.kit.isSmart
import enterprises.legitimate.rabbitears.kit.label
import enterprises.legitimate.rabbitears.kit.playSpan
import enterprises.legitimate.rabbitears.kit.sharedBy
import enterprises.legitimate.rabbitears.kit.status
import enterprises.legitimate.rabbitears.kit.title
import enterprises.legitimate.rabbitears.ui.theme.Palette
import kotlinx.coroutines.launch

/**
 * `12 songs · 48m`, `3 movies · 6h 10m`, `40 episodes · 28h` or `9 videos · 2h`: what playing it
 * plays.
 */
fun playlistCaption(p: Playlist): String =
    listOf(
            Format.plural(
                p.itemCount,
                when (p.kind) {
                    PlaylistKind.movies -> "movie"
                    PlaylistKind.tv -> "episode"
                    PlaylistKind.music -> "song"
                    PlaylistKind.youtube -> "video"
                    PlaylistKind.unknown_default_open_api -> "item"
                },
            ),
            Format.minutes(p.durationMs),
        )
        .joinToString(" · ")

@Composable
fun PlaylistTile(p: Playlist, modifier: Modifier = Modifier) {
    val nav = LocalNav.current
    var held by remember { mutableStateOf(false) }
    val opener = rememberTvOpener()
    val open = { nav.open(Route.Playlist(p.id)) }
    Box(modifier) {
        Column(
            Modifier.tvOpener(opener)
                .tvLift(LocalTv.current)
                .pick(null, p.id, { held = true }, open = opener?.opening(open) ?: open),
        ) {
            Art(
                p.imageUrl ?: p.artItemId?.let { p.posterUrl },
                artColor(p.id),
                Modifier.fillMaxWidth().aspectRatio(1f).clip(MaterialTheme.shapes.small),
                PlaceholderKind.Playlist,
            ) {
                StatusBadges(
                    isDownloaded(DownloadTarget(playlistId = p.id)),
                    shared = p.isShared,
                    smart = p.isSmart,
                )
            }
            TileText(p.name, listOfNotNull(playlistCaption(p), p.sharedBy).joinToString(" · "))
        }
        PlaylistHoldMenu(p, held) { held = false }
    }
}

@Composable
private fun PlaylistHoldMenu(p: Playlist, shown: Boolean, close: () -> Unit) {
    val container = remember(p.id) { Container.OfPlaylist(p.id) }
    val nav = LocalNav.current
    ContainerHoldMenu(
        Subject.ofPlaylist(p.kind),
        container,
        p.name,
        p.kind,
        shown,
        close,
        play = { playPlaylist(nav, p, container) },
        owner = playlistOwnerActions(p, null),
    )
}

/** Plays a playlist from its place: music in the music player, the rest as a run that keeps it. */
private suspend fun playPlaylist(nav: Navigator, playlist: Playlist, container: Container) {
    if (playlist.kind == PlaylistKind.music) playFrom(nav, playlist, null, false)
    else playContainer(nav, container, playlist.name)
}

/** What a playlist's More menu ends with for its owner, and what each entry does. */
class OwnerActions(val ids: List<MenuId>, val on: Map<MenuId, () -> Unit>)

/**
 * A playlist's owner and rules actions: Share, Edit rules, Edit order through [onOrder], Rename,
 * Set image, Remove image and Delete, with the dialogs they open hosted where this is composed.
 * [onRules] runs once rules are saved, [onDeleted] once it is gone.
 */
@Composable
fun playlistOwnerActions(
    playlist: Playlist,
    onOrder: (() -> Unit)?,
    onRules: () -> Unit = {},
    onDeleted: () -> Unit = {},
): OwnerActions {
    val nav = LocalNav.current
    val model = nav.playlists
    val scope = rememberCoroutineScope()
    var sharing by remember { mutableStateOf(false) }
    if (sharing) ShareDialog(playlist) { sharing = false }
    var deleting by remember { mutableStateOf(false) }
    if (deleting)
        ConfirmDialog(
            "Delete “${playlist.name}”?",
            null,
            "Delete",
            { scope.launch { if (model.delete(playlist)) onDeleted() } },
        ) {
            deleting = false
        }
    var renaming by remember { mutableStateOf(false) }
    if (renaming)
        NameDialog(
            "Rename playlist",
            "Save",
            playlist.name,
            model.error,
            { model.rename(playlist, it) },
        ) {
            renaming = false
        }
    var ruling by remember { mutableStateOf(false) }
    if (ruling)
        EditRules(
            { model.draft(playlist.id, playlist.kind, playlist.name) },
            { model.saveRules(playlist.id, it).also { saved -> if (saved) onRules() } },
        ) {
            ruling = false
        }
    var imaging by remember { mutableStateOf<ImageRequest?>(null) }
    imaging?.let {
        ImageDialog(it) { changed ->
            imaging = null
            if (changed) scope.launch { model.load() }
        }
    }
    val owned = playlist.isOwned
    val ids =
        listOfNotNull(
            MenuId.Share.takeIf { owned },
            MenuId.EditRules.takeIf { playlist.editsRules },
            MenuId.EditOrder.takeIf { onOrder != null },
            MenuId.Rename.takeIf { owned },
            MenuId.SetImage.takeIf { owned },
            MenuId.RemoveImage.takeIf { owned && playlist.imageUrl != null },
            MenuId.Delete.takeIf { owned },
        )
    return OwnerActions(
        ids,
        mapOf(
            MenuId.Share to { sharing = true },
            MenuId.EditRules to { ruling = true },
            MenuId.EditOrder to { onOrder?.invoke() },
            MenuId.Rename to { renaming = true },
            MenuId.SetImage to { imaging = ImageRequest.of(playlist, model.profileId) },
            MenuId.RemoveImage to
                {
                    val target = ImageTarget.Playlist(model.profileId, playlist.id)
                    scope.launch { if (CustomImageModel(model.api).remove(target)) model.load() }
                },
            MenuId.Delete to { deleting = true },
        ),
    )
}

/** Where an item goes: a playlist, or a station's own contents, which are a playlist too. */
enum class AddTarget(val noun: String) {
    Playlist("playlist"),
    Station("station"),
}

private class AddOption(val name: String, val caption: String, val playlistId: String)

/**
 * A container, such as a show or an album, stays one entry; with [collection] the id is a
 * collection's. A title with several editions added without [editionId] asks which. [itemIds], a
 * library selection, goes in one request in place of [itemId], each title as its default edition.
 */
@Composable
fun AddTo(
    target: AddTarget,
    kind: PlaylistKind,
    itemId: String,
    collection: Boolean = false,
    editionId: String? = null,
    itemIds: List<String>? = null,
    onDone: () -> Unit,
) {
    val nav = LocalNav.current
    val model = nav.playlists
    val stations = nav.stations
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var chosen by remember { mutableStateOf<String?>(null) }
    var made by remember { mutableStateOf<String?>(null) }
    var rescheduling by remember { mutableStateOf<Station?>(null) }
    LaunchedEffect(model) {
        if (target == AddTarget.Playlist) model.load() else stations.load(kind)
    }
    val choices =
        if (target == AddTarget.Playlist)
            model.editable(kind).map { AddOption(it.name, playlistCaption(it), it.id) }
        else stations.mine(kind).map { AddOption(it.name, it.rating ?: "", it.playlistId) }
    val add = { playlistId: String, edition: String? ->
        busy = true
        chosen = playlistId
        scope.launch {
            val added =
                when {
                    itemIds != null -> model.add(itemIds, playlistId)
                    collection -> model.addCollection(itemId, playlistId)
                    else -> model.add(itemId, playlistId, edition)
                }
            busy = false
            // A station just made has nothing scheduled to keep.
            val station =
                stations.stations
                    .firstOrNull { it.playlistId == playlistId }
                    ?.takeIf { target == AddTarget.Station && playlistId != made }
            if (added && station != null) rescheduling = station else if (added) onDone()
        }
    }
    val create = {
        scope.launch {
            val playlistId =
                if (target == AddTarget.Playlist) model.create(name, kind)?.id
                else stations.create(name, kind)?.playlistId
            made = playlistId
            playlistId?.let { add(it, editionId) }
        }
    }
    rescheduling?.let {
        RescheduleQuestion(it, onDone)
        return
    }
    val asking = chosen?.takeIf { model.editions.isNotEmpty() }
    val error = if (target == AddTarget.Playlist) model.error else stations.error ?: model.error
    AlertDialog(
        onDone,
        confirmButton = {
            if (asking == null)
                TextButton({ create() }, enabled = name.isNotBlank() && !busy) {
                    Text("Create and add")
                }
        },
        dismissButton = { TextButton(onDone) { Text("Cancel") } },
        title = { Text(if (asking == null) "Add to ${target.noun}" else "Which edition?") },
        containerColor = Palette.raised,
        text = {
            if (asking != null)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    model.editions.forEach { e ->
                        Text(
                            Editions.label(e),
                            Modifier.fillMaxWidth()
                                .clickable(enabled = !busy) { add(asking, e.id) }
                                .padding(vertical = 10.dp),
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    model.error?.let { Text(it, color = Palette.accent) }
                }
            else
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    choices.forEach { c ->
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable(enabled = !busy) { add(c.playlistId, editionId) }
                                .padding(vertical = 10.dp),
                        ) {
                            Text(c.name, Modifier.weight(1f), fontWeight = FontWeight.Medium)
                            Text(c.caption, color = Palette.dim, fontSize = 13.sp)
                        }
                    }
                    OutlinedTextField(
                        name,
                        { name = it },
                        Modifier.fillMaxWidth().padding(top = 8.dp),
                        label = { Text("New ${target.noun}") },
                        singleLine = true,
                    )
                    error?.let { Text(it, color = Palette.accent) }
                }
        },
    )
}

/** Names a playlist; Smart continues into its rules, where the adult may change its [kind]. */
@Composable
fun NewPlaylist(kind: PlaylistKind, onDone: () -> Unit) {
    val nav = LocalNav.current
    val model = nav.playlists
    var smart by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf<SmartDraft?>(null) }
    draft?.let {
        SmartRulesDialog(
            "New smart playlist",
            it,
            { model.create(it) != null },
            kindLocked = false,
            onDone = onDone,
        )
        return
    }
    NameDialog(
        "New playlist",
        "Create",
        "",
        model.error,
        { name ->
            draft = SmartDraft.next(name, kind, smart, nav.app.offline)
            draft == null && model.create(name, kind) != null
        },
        extra = { SmartSwitch(smart) { smart = it } },
        onDone = onDone,
    )
}

private fun addHint(kind: PlaylistKind) =
    when (kind) {
        PlaylistKind.movies -> "Add movies from their details."
        PlaylistKind.tv -> "Add shows, seasons and episodes from their details."
        PlaylistKind.music -> "Add artists, albums and songs from their pages."
        PlaylistKind.youtube -> "Add videos and channels from their pages."
        PlaylistKind.unknown_default_open_api -> ""
    }

fun LazyGridScope.playlistCells(
    kind: PlaylistKind,
    nav: Navigator,
    onNew: () -> Unit,
) {
    val mine = nav.playlists.of(kind)
    if (!nav.app.isKid && !nav.tv)
        item(span = { GridItemSpan(maxLineSpan) }) {
            Pill("New playlist", onNew, icon = R.drawable.ic_playlist_add)
        }
    if (nav.playlists.loaded && mine.isEmpty())
        item(span = { GridItemSpan(maxLineSpan) }) {
            Text(
                "No playlists yet. " + addHint(kind),
                color = Palette.dim,
            )
        }
    nav.playlists.error?.let {
        item(span = { GridItemSpan(maxLineSpan) }) { Text(it, color = Palette.accent) }
    }
    items(mine, key = { it.id }) { PlaylistTile(it) }
}

@Composable
fun PlaylistScreen(id: String) {
    val nav = LocalNav.current
    val model = nav.playlists
    val scope = rememberCoroutineScope()
    LaunchedEffect(model) { if (!model.loaded) model.load() }
    val playlist = model.playlists.firstOrNull { it.id == id }
    var version by remember { mutableStateOf(0) }
    val loaded = rememberLoaded(id, version) { model.entries(id) }
    val entries = loaded.value
    val editable = model.adult && playlist?.isEditable == true
    val container = remember(id) { Container.OfPlaylist(id) }
    val subject = playlist?.let { Subject.ofPlaylist(it.kind) }
    val place = rememberPlace(container, subject?.keepsProgress == true, version)
    val rows = rememberRows(container, version)
    val together =
        if (subject?.together == true)
            rememberTogetherOf(rows.getOrNull(place?.startIndex ?: 0)?.itemId)
        else null
    var arranging by remember { mutableStateOf(false) }
    // The reload that follows a move clears the model's error, so a refusal is kept here.
    var refused by remember { mutableStateOf<String?>(null) }
    var moves by remember { mutableIntStateOf(0) }
    // Only the newest interaction's reload is applied, so an older one cannot undo a move since.
    val order =
        rememberOrdering<PlaylistEntry>(
            { it.id },
            { loaded.value.orEmpty() },
            { loaded.value = it },
            {
                refused = null
                moves += 1
            },
        ) { entry, from ->
            moves += 1
            val mine = moves
            val at = loaded.value.orEmpty().indexOfFirst { it.id == entry.id }
            scope.launch {
                if (at != from && !model.move(entry, at)) refused = model.error
                if (mine == moves) loaded.reload()
            }
        }
    val play = { entryId: String?, shuffled: Boolean ->
        playlist?.let { scope.launch { playFrom(nav, it, entryId, shuffled) } }
        Unit
    }
    val changed: () -> Unit = { version += 1 }
    val reload: suspend () -> Unit = {
        model.load()
        loaded.reload()
    }
    Refreshable(reload) {
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                BackBar("Back") {
                    if (arranging) TextButton({ arranging = false }) { Text("Done") }
                }
            }
            playlist ?: return@LazyColumn
            item {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            playlist.name,
                            Modifier.weight(1f, fill = false),
                            style = MaterialTheme.typography.headlineMedium,
                        )
                        if (playlist.isSmart) SmartBadge()
                    }
                    Text(playlistCaption(playlist), color = Palette.dim)
                    playlist.sharedBy?.let { Text(it, color = Palette.dim) }
                }
            }
            if (!arranging)
                item {
                    val owner =
                        playlistOwnerActions(
                            playlist,
                            { arranging = true }.takeIf { editable },
                            { version += 1 },
                        ) {
                            nav.back()
                        }
                    val menu =
                        containerMenu(
                            subject!!,
                            container,
                            playlist.name,
                            playlist.kind,
                            rows,
                            place,
                            changed,
                            together,
                            owner.ids,
                            owner.on,
                        )
                    // Offline, part of it on the device plays as it does; none of it cannot.
                    val playable =
                        entries?.any { it.itemId == null || nav.canPlay(it.itemId!!) } ?: true
                    val video = subject != Subject.MusicPlaylist
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        together?.let { TogetherLobby(it) }
                        val playButton: (@Composable () -> Unit)? =
                            if (playlist.itemCount > 0) {
                                {
                                    PlayButton(place?.resuming == true, together, playable) {
                                        scope.launch {
                                            if (video) playContainer(nav, container, playlist.name)
                                            else playFrom(nav, playlist, null, false)
                                        }
                                    }
                                }
                            } else null
                        val shuffleButton: (@Composable () -> Unit)? =
                            if (playlist.itemCount > 0) {
                                {
                                    ShuffleButton(
                                        {
                                            if (video)
                                                shuffleRun(rows)?.let {
                                                    nav.play(
                                                        it.itemId,
                                                        title = it.rows[it.index].video?.title,
                                                        run = it,
                                                    )
                                                }
                                            else play(null, true)
                                        },
                                        playable,
                                    )
                                }
                            } else null
                        ControlRow(
                            subject,
                            play = playButton,
                            span = playSpan(place, rows).takeIf { subject.keepsProgress },
                            shuffle = shuffleButton,
                            watched = { RowsWatched(rows, changed) },
                            favorite = { FavoriteStar(id, FavoriteKind.playlist) },
                            more = { SubjectMore(menu) },
                        )
                    }
                }
            if (arranging) {
                (refused ?: model.error)?.let { item { Text(it, color = Palette.accent) } }
                itemsIndexed(entries.orEmpty(), key = { _, e -> e.id }) { index, entry ->
                    OrderRow(order, entry, entry.id, index, entries.orEmpty().size, entry.title) {
                        entry.collectionId?.let { CollectionArt(it, entry.artUrl, 48.dp, 6.dp) }
                            ?: AlbumArt(entry.artId!!, entry.artUrl, 48.dp, 6.dp)
                        Column(Modifier.weight(1f)) {
                            Text(
                                entry.title,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                entry.caption(LocalNav.current.catalog.catalog),
                                fontSize = 12.sp,
                                color = Palette.dim,
                                maxLines = 1,
                            )
                        }
                    }
                }
                item {
                    Text(
                        "Drag to reorder. Everyone who can see this playlist sees your order.",
                        color = Palette.secondary,
                        fontSize = 13.sp,
                    )
                }
            } else
                entryRows(
                    nav,
                    entries,
                    { play(it.id, false) },
                    "Nothing in this playlist yet.",
                    editable = editable,
                    place = place,
                    onRemoved = { version += 1 },
                )
        }
    }
}

fun LazyListScope.entryRows(
    nav: Navigator,
    entries: List<PlaylistEntry>?,
    onSong: (PlaylistEntry) -> Unit,
    empty: String,
    editable: Boolean = true,
    place: Place? = null,
    onRemoved: () -> Unit,
) {
    val model = nav.playlists
    model.error?.let { item { Text(it, color = Palette.accent) } }
    if (entries?.isEmpty() == true) item { Text(empty, color = Palette.dim) }
    itemsIndexed(entries.orEmpty(), key = { _, e -> e.id }) { index, entry ->
        val scope = rememberCoroutineScope()
        EntryRow(
            entry,
            editable,
            current = isCurrentEntry(place, entry.id),
            onOpen = {
                val itemId = entry.itemId
                val collectionId = entry.collectionId
                when {
                    entry.kind == PlaylistEntryKind.song -> onSong(entry)
                    collectionId != null -> nav.open(Route.Collection(collectionId))
                    itemId == null || entry.kind == PlaylistEntryKind.unknown_default_open_api ->
                        Unit
                    entry.kind == PlaylistEntryKind.artist -> nav.open(Route.Artist(itemId))
                    entry.kind == PlaylistEntryKind.album -> nav.open(Route.Album(itemId))
                    entry.kind == PlaylistEntryKind.video -> nav.open(Route.Video(itemId))
                    entry.kind == PlaylistEntryKind.channel -> nav.open(Route.Channel(itemId))
                    else -> nav.open(Route.Details(itemId))
                }
            },
            onRemove = {
                scope.launch {
                    model.remove(entry)
                    onRemoved()
                }
            },
        )
        if (index == entries.orEmpty().lastIndex) Box(Modifier.height(16.dp))
    }
}

/** Plays the playlist's play order from the first row of [entryId], or the top. */
private suspend fun playFrom(
    nav: Navigator,
    playlist: Playlist,
    entryId: String?,
    shuffled: Boolean,
) {
    val rows = nav.playlists.playOrder(playlist.id)?.takeIf { it.isNotEmpty() } ?: return
    if (playlist.kind == PlaylistKind.music) {
        val songs = rows.filter { it.song != null }
        val start = songs.indexOfFirst { it.entryId == entryId }.coerceAtLeast(0)
        // On the music player's scope: a start outlives this screen.
        nav.music?.let {
            it.scope.launch {
                it.play(
                    songs.mapNotNull { row -> row.song },
                    start,
                    playlist.name,
                    playlistId = playlist.id,
                    shuffled = shuffled,
                )
            }
        }
    } else {
        val start = rows.indexOfFirst { it.entryId == entryId }.coerceAtLeast(0)
        nav.play(
            rows[start].itemId,
            title = rows[start].video?.title,
            run = PlaylistRun(playlist.id, rows, start),
        )
    }
}

private val TITLE_ENTRIES =
    setOf(
        PlaylistEntryKind.movie,
        PlaylistEntryKind.show,
        PlaylistEntryKind.season,
        PlaylistEntryKind.episode,
    )

@Composable
private fun EntryRow(
    entry: PlaylistEntry,
    editable: Boolean,
    current: Boolean,
    onOpen: () -> Unit,
    onRemove: () -> Unit,
) {
    val catalog = LocalNav.current.catalog.catalog
    val item = entry.itemId?.takeIf { entry.kind in TITLE_ENTRIES }?.let(catalog::item)
    MediaRow(
        entry.title,
        entry.caption(catalog),
        onOpen,
        {
            entry.collectionId?.let { CollectionArt(it, entry.artUrl, 48.dp, 6.dp) }
                ?: AlbumArt(entry.artId!!, entry.artUrl, 48.dp, 6.dp)
        },
        "Remove from playlist".takeIf { editable },
        downloaded =
            isDownloaded(
                entry.collectionId?.let { DownloadTarget(collectionId = it) }
                    ?: DownloadTarget(itemId = entry.itemId),
            ),
        onRemove = onRemove,
        current = current,
        held =
            item?.let {
                Held.Title(
                    it,
                    if (editable) {
                        { close ->
                            MenuAction("Remove from playlist") {
                                close()
                                onRemove()
                            }
                        }
                    } else null,
                )
            } ?: entry.video?.let { Held.Video(it) },
    )
}

@Composable
private fun ShareDialog(playlist: Playlist, onDone: () -> Unit) {
    val nav = LocalNav.current
    val model = remember(playlist.id) { nav.playlists.shares(playlist.id) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(model) { model.load() }
    AlertDialog(
        onDone,
        confirmButton = { TextButton(onDone) { Text("Done") } },
        title = {
            Column {
                Text("Share")
                Text(playlist.name, color = Palette.dim, fontSize = 13.sp)
            }
        },
        containerColor = Palette.raised,
        text = {
            LazyColumn {
                item { SectionTitle("Households") }
                items(model.households, key = { "h${it.id}" }) { h ->
                    ShareRow(
                        h.name,
                        Format.plural(h.profiles, "profile"),
                        model.access(h),
                        listOf(null) +
                            PlaylistShareAccess.entries.filter {
                                it != PlaylistShareAccess.unknown_default_open_api
                            },
                        { scope.launch { model.set(h, it) } },
                    ) {
                        Icon(painterResource(R.drawable.ic_home), null, Modifier.size(18.dp))
                    }
                }
                item { SectionTitle("Profiles", Modifier.padding(top = 18.dp)) }
                if (model.profiles.isEmpty())
                    item { Text("No one else to share with yet.", color = Palette.dim) }
                items(model.profiles, key = { "p${it.profileId}" }) { p ->
                    ShareRow(
                        p.name,
                        p.subtitle,
                        p.access,
                        p.choices,
                        { scope.launch { model.set(p, it) } },
                    ) {
                        Avatar(
                            p.name,
                            p.color ?: ProfileColors.shown(p.profileId),
                            p.avatarUrl,
                            36.dp,
                        )
                    }
                }
                model.error?.let { item { Text(it, color = Palette.accent) } }
            }
        },
    )
}

/** A household or profile with the menu that sets its access; null is Not shared. */
@Composable
private fun ShareRow(
    name: String,
    subtitle: String,
    access: PlaylistShareAccess?,
    choices: List<PlaylistShareAccess?>,
    onChange: (PlaylistShareAccess?) -> Unit,
    badge: @Composable () -> Unit,
) {
    val label = { a: PlaylistShareAccess? -> a?.label ?: "Not shared" }
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier.size(36.dp).background(Palette.tonal, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            badge()
        }
        Column(Modifier.weight(1f)) {
            Text(
                name,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotEmpty())
                Text(subtitle, color = Palette.dim, fontSize = 13.sp, maxLines = 1)
        }
        Box {
            var open by remember { mutableStateOf(false) }
            TextButton(
                { open = true },
                Modifier.semantics { contentDescription = "$name: ${label(access)}" },
            ) {
                Text(label(access), color = if (access == null) Palette.dim else Palette.text)
                Icon(
                    painterResource(R.drawable.ic_chevron_down),
                    null,
                    Modifier.size(14.dp),
                    tint = Palette.dim,
                )
            }
            DropdownMenu(open, { open = false }) {
                choices.forEach { c ->
                    DropdownMenuItem(
                        { Text(label(c)) },
                        {
                            open = false
                            if (c != access) onChange(c)
                        },
                        trailingIcon =
                            if (c == access)
                                ({
                                    Icon(
                                        painterResource(R.drawable.ic_check),
                                        null,
                                        tint = Palette.accent,
                                    )
                                })
                            else null,
                    )
                }
            }
        }
    }
}

@Composable
fun MediaRow(
    title: String,
    caption: String,
    onOpen: () -> Unit,
    art: @Composable () -> Unit,
    removeLabel: String? = null,
    downloaded: Boolean = false,
    onRemove: () -> Unit = {},
    /**
     * A movie, show, season, episode or video the row stands for, whose menu a long press opens.
     */
    held: Held? = null,
    /** The row a container's place is at, marked as the current episode of a season is. */
    current: Boolean = false,
) {
    // A television lifts the row whole, so its lift is not clipped.
    val tv = LocalTv.current
    val row =
        @Composable { gesture: Modifier ->
            Row(
                Modifier.fillMaxWidth()
                    .then(if (tv) gesture else Modifier)
                    .clip(MaterialTheme.shapes.medium)
                    .background(if (current) Palette.raised else Color.Transparent)
                    .then(if (tv) Modifier else gesture),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val progress = held?.progress()
                val status = held?.status()
                // Over the art, as wide as the art: the bar alone would fill the row.
                if (progress == null && status == null) art()
                else
                    Box(Modifier.width(IntrinsicSize.Min).clip(TvCorner)) {
                        art()
                        status?.let { StatusDot(it, inset = 2.dp, size = 12.dp) }
                        progress?.let { TileBar(it) }
                    }
                Column(Modifier.weight(1f)) {
                    Text(
                        title,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(caption, fontSize = 12.sp, color = rowDetail(Palette.dim), maxLines = 1)
                }
                if (downloaded)
                    DownloadedMark(
                        held?.let { downloadedLabel(it.id) } ?: StatusMark.Downloaded.label,
                    )
                removeLabel?.let { IconAction(R.drawable.ic_close, it, onRemove) }
            }
        }
    if (held != null) return Hold(held, null, onOpen, row = true, content = row)
    var focused by remember { mutableStateOf(false) }
    LitContent(tv && focused) {
        row(
            Modifier.onFocusChanged { focused = it.isFocused }
                .tvLift(tv, row = true)
                .clickable(null, tvIndication(tv), onClick = onOpen),
        )
    }
}

@Composable
fun MenuAction(
    label: String,
    enabled: Boolean = true,
    note: String? = null,
    leading: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) =
    DropdownMenuItem(
        {
            Column {
                Text(label)
                note?.let {
                    Text(it, color = Palette.dim, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        onClick,
        leadingIcon = leading,
        enabled = enabled,
    )
