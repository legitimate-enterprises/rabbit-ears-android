package enterprises.legitimate.rabbitears.kit

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.sqlite.SQLiteConnection
import enterprises.legitimate.rabbitears.api.models.Edition
import enterprises.legitimate.rabbitears.api.models.FavoriteKind
import enterprises.legitimate.rabbitears.api.models.Item
import enterprises.legitimate.rabbitears.api.models.ItemKind
import enterprises.legitimate.rabbitears.api.models.Playlist
import enterprises.legitimate.rabbitears.api.models.PlaylistAccess
import enterprises.legitimate.rabbitears.api.models.PlaylistEntry
import enterprises.legitimate.rabbitears.api.models.PlaylistEntryInput
import enterprises.legitimate.rabbitears.api.models.PlaylistEntryKind
import enterprises.legitimate.rabbitears.api.models.PlaylistKind
import enterprises.legitimate.rabbitears.api.models.PlaylistPlayOrderItem
import kotlin.random.Random

/**
 * The rest of a pass through a playlist's video rows: [rows] in play order and the [index] now
 * playing. The server expanded every container, so nothing here does. Shuffle's run has no
 * [playlistId], so its Up next is its own next row and never the server's.
 */
data class PlaylistRun(
    val playlistId: String?,
    val rows: List<PlaylistPlayOrderItem>,
    val index: Int = 0,
    /** A TMDB collection the rows are the movies of; with no [playlistId] either, a shuffle. */
    val collectionId: String? = null,
    /** The name of the playlist or collection, which Up next says the row is in. */
    val name: String? = null,
) {
    /** Where the row is in its playlist or collection, as `5 of 27 in Name`; null for a shuffle. */
    val place: String?
        get() =
            name
                ?.takeIf { playlistId != null || collectionId != null }
                ?.let { placeIn(index, rows.size, it) }

    val itemId: String
        get() = rows[index].itemId

    val editionId: String?
        get() = rows[index].editionId

    val editionName: String?
        get() = rows[index].editionName

    fun next(): PlaylistRun? = if (index + 1 < rows.size) copy(index = index + 1) else null

    /** Up next as the row at [index]. */
    val upNext: UpNextPlay
        get() =
            rows[index].let {
                UpNextPlay(
                    it.item?.let(Catalog::title) ?: it.song?.title ?: it.video?.title ?: "",
                    it.itemId,
                    this,
                    it.editionId,
                )
            }

    companion object {
        /**
         * Shuffle over [titles], movies or episodes: one uniformly random order of them all, each
         * in its default edition; null for none.
         */
        fun shuffled(titles: List<Item>, random: Random = Random): PlaylistRun? =
            titles
                .takeIf { it.isNotEmpty() }
                ?.shuffled(random)
                ?.map {
                    val kind =
                        if (it.kind == ItemKind.episode) PlaylistEntryKind.episode
                        else PlaylistEntryKind.movie
                    PlaylistPlayOrderItem(it.id, it.id, kind, item = it)
                }
                ?.let { PlaylistRun(null, it) }
    }
}

/** The entry's name: a season is named with its show, which alone does not say which. */
val PlaylistEntry.title: String
    get() =
        when (kind) {
            PlaylistEntryKind.artist -> artist?.name
            PlaylistEntryKind.album -> album?.title
            PlaylistEntryKind.song -> song?.title
            PlaylistEntryKind.season ->
                listOfNotNull(show, item).joinToString(" · ") { Catalog.title(it) }
            PlaylistEntryKind.collection -> collection?.name
            PlaylistEntryKind.video -> video?.title
            PlaylistEntryKind.channel -> channel?.title
            PlaylistEntryKind.unknown_default_open_api -> null
            else -> item?.let { Editions.titled(Catalog.title(it), editionName) }
        }.orEmpty()

/** What the entry stands for now: its episodes, songs or videos, or the one thing it is. */
fun PlaylistEntry.caption(catalog: Catalog): String =
    when (kind) {
        PlaylistEntryKind.artist,
        PlaylistEntryKind.album,
        PlaylistEntryKind.collection,
        PlaylistEntryKind.channel -> Format.plural(itemCount, Nouns.held(kind)!!)
        PlaylistEntryKind.song ->
            listOfNotNull(song?.artistName, song?.durationMs?.let(Format::length))
                .joinToString(" · ")
        PlaylistEntryKind.video ->
            listOfNotNull(video?.channelTitle, video?.durationMs?.let(Format::minutes))
                .joinToString(" · ")
        PlaylistEntryKind.episode ->
            Subline.episodeOut(item?.metadata?.runtimeMinutes, show?.let(Catalog::title))
        PlaylistEntryKind.unknown_default_open_api -> ""
        else -> item?.let { catalog.caption(catalog.item(it.id) ?: it) }.orEmpty()
    }

/**
 * The item whose artwork stands for the entry, a song's being its album's; none for a collection.
 */
val PlaylistEntry.artId: String?
    get() = song?.albumId ?: itemId

/** The address of the entry's art that the object its kind names carries. */
val PlaylistEntry.artUrl: String?
    get() =
        item?.posterUrl
            ?: artist?.posterUrl
            ?: album?.posterUrl
            ?: song?.posterUrl
            ?: collection?.posterUrl
            ?: video?.posterUrl
            ?: channel?.posterUrl

/** Whether the profile owns the playlist, and so alone renames, deletes and shares it. */
val Playlist.isOwned: Boolean
    get() = access == PlaylistAccess.owner

/** Whether rules choose its entries; a copy stored without the flag is not smart. */
val Playlist.isSmart: Boolean
    get() = smart == true

/** Whether the profile may add, remove and reorder its entries; a smart one's follow its rules. */
val Playlist.isEditable: Boolean
    get() = (access == PlaylistAccess.owner || access == PlaylistAccess.write) && !isSmart

/** Whether the profile gets Edit rules: the server takes rules from the owner alone. */
val Playlist.editsRules: Boolean
    get() = isOwned && isSmart

/** Whether it carries the Shared badge; a copy stored without the flag is not shared. */
val Playlist.isShared: Boolean
    get() = shared == true

/** `Shared by Ana` on a playlist someone else owns. */
val Playlist.sharedBy: String?
    get() = ownerName?.takeUnless { isOwned }?.let { "Shared by $it" }

/**
 * The active profile's playlists and those shared with it, read from the replica. Each holds one
 * type, movies, tv, music or youtube, and its entries take that type's items; kids own none and
 * only read. Each write is queued, so it shows at once and reaches the server when the queue
 * flushes.
 */
class PlaylistsModel(
    val api: Api,
    val replica: Replica,
    val queue: ActionQueue,
    val profileId: String,
    val adult: Boolean = true,
) {
    var playlists by mutableStateOf<List<Playlist>>(emptyList())
        private set

    var loaded by mutableStateOf(false)
        private set

    var error by mutableStateOf<String?>(null)
        private set

    /** The editions to ask between after an add that named none of a title's several. */
    var editions by mutableStateOf<List<Edition>>(emptyList())
        private set

    private val me by lazy { ReplicaRows.id(profileId) }

    fun shares(playlistId: String) = PlaylistSharesModel(api, replica, queue, profileId, playlistId)

    fun of(kind: PlaylistKind) = playlists.filter { it.kind == kind }

    /** Whether the profile gets a Playlists view of [kind]: an adult always, a kid once shared. */
    fun offersView(kind: PlaylistKind) = adult || of(kind).isNotEmpty()

    /** The playlists of [kind] an adult may add to: their own and those shared for write. */
    fun editable(kind: PlaylistKind) = if (adult) of(kind).filter { it.isEditable } else emptyList()

    /** Before the replica's first snapshot nothing is loaded. */
    suspend fun load() {
        write {
            try {
                reload()
                loaded = true
            } catch (e: Replica.Failure.Empty) {}
        }
    }

    /** Queued, so it shows at once under the id made here, which the server keeps. */
    suspend fun create(name: String, kind: PlaylistKind): Playlist? {
        val trimmed = name(name) ?: return null
        val id = newId()
        var created: Playlist? = null
        write {
            queue.createPlaylist(profileId, id, trimmed, kind)
            reload()
            created = playlists.firstOrNull { it.id == id }
        }
        return created
    }

    /**
     * Makes a smart playlist: the queued create is sent first, so the rules have a playlist to land
     * on, then its rules. A playlist the server never took or whose rules it refused is deleted
     * again, so none is left without them, and [draft] carries why.
     */
    suspend fun create(draft: SmartDraft): Playlist? {
        val kind = draft.kind
        if (!adult || !draft.validate()) return null
        val id = newId()
        return draft.submit {
            queue.createPlaylist(profileId, id, name(draft.name)!!, kind)
            try {
                if (queue.flush() != ActionQueue.Flush.Done) throw AppError.Unreachable
                api.call {
                    playlists.replacePlaylistRules(
                        profileId = profileId,
                        playlistId = id,
                        smartRules = draft.rules(),
                    )
                }
            } catch (e: Exception) {
                runCatching { queue.deletePlaylist(profileId, id) }
                queue.flush()
                reload()
                throw e
            }
            reload()
            playlists.firstOrNull { it.id == id }
        }
    }

    /**
     * A smart playlist's rules as a draft to edit, named [name]; null when they could not be read.
     */
    suspend fun draft(playlistId: String, kind: PlaylistKind, name: String): SmartDraft? {
        var draft: SmartDraft? = null
        write {
            val rules = api.call {
                playlists.getPlaylistRules(profileId = profileId, playlistId = playlistId)
            }
            draft = SmartDraft(kind, name, rules)
        }
        return draft
    }

    /**
     * Replaces a playlist's rules, renaming a listed one whose name changed. A station's own
     * playlist is listed nowhere, so it takes the rules alone.
     */
    suspend fun saveRules(playlistId: String, draft: SmartDraft): Boolean {
        if (!draft.validate()) return false
        return draft.submit {
            api.call {
                playlists.replacePlaylistRules(
                    profileId = profileId,
                    playlistId = playlistId,
                    smartRules = draft.rules(),
                )
            }
            val listed = playlists.firstOrNull { it.id == playlistId } ?: return@submit
            val trimmed = name(draft.name)
            if (trimmed != null && trimmed != listed.name)
                queue.renamePlaylist(profileId, playlistId, trimmed, listed.kind)
            reload()
        } != null
    }

    suspend fun rename(playlist: Playlist, name: String): Boolean {
        val trimmed = name(name) ?: return false
        return write {
            queue.renamePlaylist(profileId, playlist.id, trimmed, playlist.kind)
            reload()
        }
    }

    /** False when it was refused, as while one of the owner's stations plays the playlist. */
    suspend fun delete(playlist: Playlist): Boolean = write {
        queue.deletePlaylist(profileId, playlist.id)
        reload()
    }

    /** The entries top to bottom; null when they could not be read. */
    suspend fun entries(playlistId: String): List<PlaylistEntry>? {
        var entries: List<PlaylistEntry>? = null
        write { entries = readPlaylist(playlistId) { db, id -> PlaylistRows.entries(db, me, id) } }
        return entries
    }

    /**
     * What "Pick a title's artwork" offers from the playlist's entries; empty when none or unread.
     */
    suspend fun artChoices(playlistId: String): List<ArtChoice> =
        CustomImage.choices(
            runCatching { readPlaylist(playlistId) { db, id -> PlaylistRows.entries(db, me, id) } }
                .getOrNull()
                .orEmpty(),
        )

    /**
     * What playing the playlist plays, first to last; null when it could not be read. Containers
     * are expanded as the server expands them, so this is the only source of what plays.
     */
    suspend fun playOrder(playlistId: String): List<PlaylistPlayOrderItem>? {
        var rows: List<PlaylistPlayOrderItem>? = null
        write { rows = readPlaylist(playlistId) { db, id -> PlaylistRows.playOrder(db, me, id) } }
        return rows
    }

    /**
     * Adds an item last; false when refused, as the server refuses a song in a movies playlist. A
     * title of several editions added without one is not refused: it fills [editions] and answers
     * false, and adding it again with one of them adds it.
     */
    suspend fun add(itemId: String, playlistId: String, editionId: String? = null): Boolean {
        var asked = emptyList<Edition>()
        val added = write {
            val (entry, several) =
                replica.read<Pair<PlaylistEntryInput?, List<Edition>>> { db ->
                    val target = ReplicaRows.id(playlistId)
                    val item = ReplicaRows.id(itemId)
                    val kind = kind(db, item, playlist(db, me, target))
                    var edition = editionId
                    if (edition == null && kind in TITLES) {
                        // The server takes a title's only edition, and refuses one of several
                        // unnamed.
                        val all = Editions.of(item, db)
                        if (all.size > 1) return@read null to all
                        edition = all.firstOrNull()?.id
                    }
                    val rank = PlaylistRows.rank(db, target, null, Int.MAX_VALUE)
                    PlaylistEntryInput(
                        id = newId(),
                        itemId = itemId,
                        rank = rank,
                        editionId = edition,
                    ) to emptyList()
                }
            if (entry != null) insert(entry, playlistId) else asked = several
        }
        editions = asked
        return added && asked.isEmpty()
    }

    /** Adds a collection as one entry, last; only a movies playlist takes one. */
    suspend fun addCollection(collectionId: String, playlistId: String): Boolean = write {
        val entry = replica.read { db ->
            val target = ReplicaRows.id(playlistId)
            if (playlist(db, me, target).kind != PlaylistKind.movies) throw AppError(WRONG_KIND)
            PlaylistEntryInput(
                id = newId(),
                collectionId = collectionId,
                rank = PlaylistRows.rank(db, target, null, Int.MAX_VALUE),
            )
        }
        insert(entry, playlistId)
    }

    /**
     * Appends a selection in one request, to a playlist or a station's own; a title of several
     * editions takes its default one.
     */
    suspend fun add(itemIds: List<String>, playlistId: String): Boolean = write {
        if (itemIds.isEmpty()) return@write
        val entries = replica.read { db ->
            val playlist = playlist(db, me, ReplicaRows.id(playlistId))
            val last =
                db.rows(
                        "SELECT rank FROM playlist_entry WHERE playlist_id = ? " +
                            "ORDER BY rank DESC, id DESC LIMIT 1",
                        ReplicaRows.id(playlistId),
                    ) {
                        it.getText(0)
                    }
                    .firstOrNull()
            val ranks = FractionalIndex.keys(last, null, itemIds.size)
            itemIds.zip(ranks).map { (itemId, rank) ->
                val item = ReplicaRows.id(itemId)
                val kind = kind(db, item, playlist)
                val edition =
                    if (kind in TITLES) Editions.of(item, db).firstOrNull { it.isDefault }?.id
                    else null
                PlaylistEntryInput(id = newId(), itemId = itemId, rank = rank, editionId = edition)
            }
        }
        queue.addEntries(profileId, playlistId, entries)
        reload()
    }

    private suspend fun insert(entry: PlaylistEntryInput, playlistId: String) {
        queue.addEntry(profileId, playlistId, entry)
        reload()
    }

    suspend fun remove(entry: PlaylistEntry) = write {
        queue.removeEntry(profileId, entry)
        reload()
    }

    /** Moves an entry to [position], counted from 0 at the top. */
    suspend fun move(entry: PlaylistEntry, position: Int) = write {
        val rank = replica.read { db ->
            PlaylistRows.rank(
                db,
                ReplicaRows.id(entry.playlistId),
                ReplicaRows.id(entry.id),
                position,
            )
        }
        queue.rankEntry(profileId, entry, rank)
        reload()
    }

    private suspend fun reload() {
        playlists = replica.read { PlaylistRows.playlists(it, me) }
    }

    /**
     * Reads what [body] reads of a playlist the profile owns or that reaches it; one it cannot see
     * is not found.
     */
    private suspend fun <T> readPlaylist(id: String, body: (SQLiteConnection, ByteArray) -> T): T =
        replica.read { db ->
            val target = ReplicaRows.id(id)
            PlaylistRows.playlist(db, me, target) ?: throw AppError("not found")
            body(db, target)
        }

    private suspend fun write(block: suspend () -> Unit): Boolean =
        attempt({ error = it }, block = block) != null

    companion object {
        /** The kinds of item whose entry plays one edition. */
        private val TITLES = setOf(FavoriteKind.movie, FavoriteKind.episode, FavoriteKind.song)
        private const val NAME_MAX = 100
        private const val WRONG_KIND = "The item does not belong in this kind of playlist."

        private val HOLDS =
            mapOf(
                PlaylistKind.movies to setOf(FavoriteKind.movie),
                PlaylistKind.tv to
                    setOf(FavoriteKind.show, FavoriteKind.season, FavoriteKind.episode),
                PlaylistKind.music to
                    setOf(FavoriteKind.artist, FavoriteKind.album, FavoriteKind.song),
                PlaylistKind.youtube to setOf(FavoriteKind.video, FavoriteKind.channel),
            )

        private fun name(name: String): String? =
            name.trim().ifEmpty { null }?.let { ClientErrors.bounded(it, NAME_MAX) }

        private fun newId() = ClientErrors.uuid7(System.currentTimeMillis())

        /**
         * The playlist the profile may add to, as the server refuses one it may only read; one it
         * cannot see is not found.
         */
        private fun playlist(db: SQLiteConnection, profile: ByteArray, id: ByteArray): Playlist {
            val playlist = PlaylistRows.playlist(db, profile, id) ?: throw AppError("not found")
            if (!playlist.isEditable)
                throw AppError("Your access to this playlist does not allow that.")
            return playlist
        }

        /** The kind of an item the playlist holds, as service.Holds decides. */
        private fun kind(db: SQLiteConnection, item: ByteArray, playlist: Playlist): FavoriteKind {
            val kind =
                replicaKind(
                    db.rows("SELECT kind FROM item WHERE id = ?", item) { it.getText(0) }
                        .firstOrNull() ?: throw AppError("not found"),
                )
            if (kind == null || HOLDS[playlist.kind]?.contains(kind) != true)
                throw AppError(WRONG_KIND)
            return kind
        }
    }
}
