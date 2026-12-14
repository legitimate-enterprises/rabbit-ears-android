package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.CollectionProgress
import enterprises.legitimate.rabbitears.api.models.ContainerProgressInput
import enterprises.legitimate.rabbitears.api.models.ContainerProgressStatus
import enterprises.legitimate.rabbitears.api.models.HomeEntry
import enterprises.legitimate.rabbitears.api.models.PlaylistEntryKind
import enterprises.legitimate.rabbitears.api.models.PlaylistPlayOrderItem
import enterprises.legitimate.rabbitears.api.models.PlaylistProgress
import java.time.OffsetDateTime
import kotlinx.coroutines.CancellationException

/**
 * A movies, tv or YouTube playlist, or a TMDB collection, each of which keeps a place per profile.
 */
sealed class Container(val id: String) {
    class OfPlaylist(id: String) : Container(id)

    class OfCollection(id: String) : Container(id)

    /** The replica table that holds the place, and the column naming the container in it. */
    internal val table: String
        get() = if (this is OfPlaylist) "playlist_progress" else "collection_progress"

    internal val column: String
        get() = if (this is OfPlaylist) "playlist_id" else "collection_id"
}

/** The row a profile is at in a [Container]: [index] of [count] from 0, [itemId] its item. */
data class Place(
    val status: ContainerProgressStatus,
    val index: Int,
    val count: Int,
    val itemId: String?,
    val entryId: String?,
) {
    val complete: Boolean
        get() = status == ContainerProgressStatus.complete

    /** Resume while the container was being played and is not finished. */
    val resuming: Boolean
        get() = !complete

    /** The row's item is in progress, so playing it resumes at its position. */
    val inProgress: Boolean
        get() = status == ContainerProgressStatus.resuming

    /** The row Play starts: the current one, the first when complete or never begun. */
    val startIndex: Int
        get() = if (complete) 0 else index
}

fun PlaylistProgress.place() = Place(status, index, count, itemId, entryId)

fun CollectionProgress.place() = Place(status, index, count, itemId, null)

/**
 * A place read from what the replica holds, which is the row last moved to, for a device the server
 * cannot be asked from: the anchor row as the server finds it (its entry with its item, else the
 * item's first row, else the old index), resuming while that item has a position. What was played
 * to the end is unknown here, so no row is skipped.
 */
fun anchoredPlace(
    entryId: String?,
    itemId: String?,
    seq: Int,
    rows: List<PlaylistPlayOrderItem>,
    positionMs: (String) -> Long,
): Place {
    val at =
        rows.indexOfFirst { it.entryId == entryId && it.itemId == itemId }.takeIf { it >= 0 }
            ?: rows.indexOfFirst { it.itemId == itemId }.takeIf { it >= 0 && itemId != null }
            ?: minOf(seq, rows.size)
    if (at >= rows.size)
        return Place(ContainerProgressStatus.complete, rows.size, rows.size, null, null)
    val row = rows[at]
    val status =
        if (positionMs(row.itemId) > 0) ContainerProgressStatus.resuming
        else ContainerProgressStatus.next
    return Place(status, at, rows.size, row.itemId, row.entryId)
}

/** The playlist or collection a Home entry is being played in, and the place it is at. */
class InContainer(val container: Container, val name: String, val place: Place) {
    /** `4 of 27 in MCU Chronological`. */
    val line: String
        get() = placeIn(place.index, place.count, name)
}

fun HomeEntry.inContainer(): InContainer? =
    playlist?.let { p ->
        playlistProgress?.let { InContainer(Container.OfPlaylist(p.id), p.name, it.place()) }
    }
        ?: collection?.let { c ->
            collectionProgress?.let {
                InContainer(Container.OfCollection(c.id), c.name, it.place())
            }
        }

/** The title a play-order row shows. */
val PlaylistPlayOrderItem.title: String
    get() = item?.let(Catalog::title) ?: song?.title ?: video?.title ?: ""

/**
 * What Play plays of [rows] from [place], as `4 of 27 · Captain Marvel`: the current row, the first
 * when there is no place or it is complete. Null for no rows.
 */
fun playSpan(place: Place?, rows: List<PlaylistPlayOrderItem>): String? {
    if (rows.isEmpty()) return null
    val at = (place?.startIndex ?: 0).coerceIn(0, rows.lastIndex)
    return rowSpan(at, rows.size, rows[at].title)
}

/** Whether row [index] of a container is the current one, which a finished place has none of. */
fun isCurrentRow(place: Place?, index: Int) =
    place != null && !place.complete && place.index == index

/**
 * Whether the playlist entry [entryId] holds the current row, which a finished place has none of.
 */
fun isCurrentEntry(place: Place?, entryId: String) =
    place != null && !place.complete && place.entryId == entryId

/**
 * The watched status of a container's [rows]: a movie or episode by the profile's watch state in
 * [catalog], a video by its own flag; a container with no rows is watched.
 */
fun rowsStatus(rows: List<PlaylistPlayOrderItem>, catalog: Catalog): WatchStatus {
    fun watched(row: PlaylistPlayOrderItem) = row.video?.watched ?: catalog.isWatched(row.itemId)
    fun started(row: PlaylistPlayOrderItem) =
        !watched(row) && (row.video?.let { it.positionMs > 0 } ?: catalog.isInProgress(row.itemId))
    return watchStatus(rows.size, rows.count(::watched), rows.count(::started))
}

/** A collection's movies as the rows of a play order. */
fun collectionRows(movies: List<enterprises.legitimate.rabbitears.api.models.Item>) = movies.map {
    PlaylistPlayOrderItem(it.id, it.id, PlaylistEntryKind.movie, item = it)
}

/**
 * A profile's places in playlists and collections: asked of the server when it can be, else read
 * from the replica; written through the queue, so a move shows at once and reaches the server when
 * it can.
 */
class ProgressModel(
    private val api: Api,
    private val replica: Replica,
    private val queue: ActionQueue,
    private val profileId: String,
    private val playlists: PlaylistsModel,
    private val collections: CollectionsModel,
) {
    private val me by lazy { ReplicaRows.id(profileId) }

    /** The place in [container]; null for none, as before the first play. */
    suspend fun place(container: Container): Place? =
        try {
            api.call {
                when (container) {
                    is Container.OfPlaylist ->
                        profiles
                            .getPlaylistProgress(profileId = profileId, playlistId = container.id)
                            .place()
                    is Container.OfCollection ->
                        profiles
                            .getCollectionProgress(
                                profileId = profileId,
                                collectionId = container.id,
                            )
                            .place()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (ApiError.from(e)?.status == 404) null else heldPlace(container)
        }

    /** What the replica holds of the place; null for none or unread. */
    private suspend fun heldPlace(container: Container): Place? = runCatching {
        val anchor =
            replica.read { db ->
                db.rows(
                        "SELECT entry_id, item_id, seq FROM ${container.table} " +
                            "WHERE account_id = ? AND ${container.column} = ?",
                        me,
                        ReplicaRows.id(container.id),
                    ) {
                        Triple(
                            if (container is Container.OfPlaylist && !it.isNull(0))
                                Uid.text(it.getBlob(0))
                            else null,
                            if (it.isNull(1)) null else Uid.text(it.getBlob(1)),
                            it.getLong(2).toInt(),
                        )
                    }
                    .firstOrNull()
            } ?: return@runCatching null
        val rows = rows(container) ?: return@runCatching null
        val positions = replica.read { db ->
            db.rows(
                    "SELECT item_id, position_ms FROM watch_state WHERE account_id = ?",
                    me,
                ) {
                    Uid.text(it.getBlob(0)) to it.getLong(1)
                }
                .toMap()
        }
        anchoredPlace(anchor.first, anchor.second, anchor.third, rows) { positions[it] ?: 0 }
    }
        .getOrNull()

    /** The container's play order for the profile, first row first; null when unread. */
    suspend fun rows(container: Container): List<PlaylistPlayOrderItem>? =
        when (container) {
            is Container.OfPlaylist -> playlists.playOrder(container.id)
            is Container.OfCollection -> collections.movies(container.id)?.let(::collectionRows)
        }

    /**
     * What plays [container] from [index], or from the place it is at: the run that moves the place
     * on as each row ends. Null when its rows cannot be read or it has none.
     */
    suspend fun run(container: Container, name: String?, index: Int? = null): PlaylistRun? {
        val rows = rows(container)?.takeIf { it.isNotEmpty() } ?: return null
        val start = (index ?: place(container)?.startIndex ?: 0).coerceIn(0, rows.lastIndex)
        return when (container) {
            is Container.OfPlaylist -> PlaylistRun(container.id, rows, start, name = name)
            is Container.OfCollection ->
                PlaylistRun(null, rows, start, collectionId = container.id, name = name)
        }
    }

    /** Start over: a new run from the first row. */
    suspend fun startOver(container: Container, first: PlaylistPlayOrderItem) =
        queue.putContainerProgress(profileId, container, 0, first, restart = true)

    /** Skip to next: the place moves to the row after [current] of [rows]. */
    suspend fun skip(container: Container, current: Int, rows: List<PlaylistPlayOrderItem>) =
        queue.putContainerProgress(
            profileId,
            container,
            current,
            rows[current],
            skip = true,
            next = rows.getOrNull(current + 1),
        )

    /** Clear progress: the container has no place. */
    suspend fun clear(container: Container) = queue.deleteContainerProgress(profileId, container)
}

/**
 * putPlaylistProgress or putCollectionProgress: moves the place to row [index], [row] its item;
 * [restart] begins a new run, and [skip] moves it to [next], the row after, instead: none when it
 * was the last, which leaves nothing current. The replica holds the row moved to, and a run kept
 * unless restarted.
 */
suspend fun ActionQueue.putContainerProgress(
    profileId: String,
    container: Container,
    index: Int,
    row: PlaylistPlayOrderItem,
    restart: Boolean = false,
    skip: Boolean = false,
    next: PlaylistPlayOrderItem? = null,
) =
    act(
        if (container is Container.OfPlaylist) "putPlaylistProgress" else "putCollectionProgress",
        profileId,
        listOf(touchedRow(container.table, profileId, container.id)),
        call = { at ->
            val input =
                ContainerProgressInput(
                    index,
                    row.itemId,
                    restart = restart.takeIf { it },
                    skip = skip.takeIf { it },
                    at = at,
                )
            when (container) {
                is Container.OfPlaylist ->
                    profiles.putPlaylistProgress(
                        profileId = profileId,
                        playlistId = container.id,
                        containerProgressInput = input,
                    )
                is Container.OfCollection ->
                    profiles.putCollectionProgress(
                        profileId = profileId,
                        collectionId = container.id,
                        containerProgressInput = input,
                    )
            }
        },
        apply = { db, at ->
            val moved = if (skip) next else row
            val seq = if (skip) index + 1 else index
            val account = ReplicaRows.id(profileId)
            val target = ReplicaRows.id(container.id)
            if (restart)
                db.execute(
                    "DELETE FROM ${container.table} WHERE account_id = ? AND ${container.column} = ?",
                    account,
                    target,
                )
            val entry = moved?.entryId?.let(ReplicaRows::id)
            val item = moved?.itemId?.let(ReplicaRows::id)
            val playlist = container is Container.OfPlaylist
            db.execute(
                "INSERT INTO ${container.table} (account_id, ${container.column}, " +
                    (if (playlist) "entry_id, " else "") +
                    "item_id, seq, started_at, changed_at) VALUES (?, ?, " +
                    (if (playlist) "?, " else "") +
                    "?, ?, ?, ?) ON CONFLICT (account_id, ${container.column}) DO UPDATE SET " +
                    (if (playlist) "entry_id = excluded.entry_id, " else "") +
                    "item_id = excluded.item_id, seq = excluded.seq, " +
                    "changed_at = excluded.changed_at " +
                    "WHERE ${container.table}.changed_at <= excluded.changed_at",
                *buildList<Any?> {
                        add(account)
                        add(target)
                        if (playlist) add(entry)
                        add(item)
                        add(seq.toLong())
                        add(at)
                        add(at)
                    }
                    .toTypedArray(),
            )
        },
    )

/** deletePlaylistProgress or deleteCollectionProgress: a place moved later stays. */
suspend fun ActionQueue.deleteContainerProgress(profileId: String, container: Container) =
    act(
        if (container is Container.OfPlaylist) "deletePlaylistProgress"
        else "deleteCollectionProgress",
        profileId,
        listOf(touchedRow(container.table, profileId, container.id)),
        call = { at: OffsetDateTime ->
            when (container) {
                is Container.OfPlaylist ->
                    profiles.deletePlaylistProgress(
                        profileId = profileId,
                        playlistId = container.id,
                        at = at,
                    )
                is Container.OfCollection ->
                    profiles.deleteCollectionProgress(
                        profileId = profileId,
                        collectionId = container.id,
                        at = at,
                    )
            }
        },
        apply = { db, at ->
            db.execute(
                "DELETE FROM ${container.table} WHERE account_id = ? AND ${container.column} = ? " +
                    "AND changed_at <= ?",
                ReplicaRows.id(profileId),
                ReplicaRows.id(container.id),
                at,
            )
        },
    )
