package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import enterprises.legitimate.rabbitears.api.models.Item
import enterprises.legitimate.rabbitears.api.models.MusicAlbum
import enterprises.legitimate.rabbitears.api.models.MusicArtist
import enterprises.legitimate.rabbitears.api.models.MusicSong
import enterprises.legitimate.rabbitears.api.models.Playlist
import enterprises.legitimate.rabbitears.api.models.PlaylistAccess
import enterprises.legitimate.rabbitears.api.models.PlaylistEntry
import enterprises.legitimate.rabbitears.api.models.PlaylistEntryKind
import enterprises.legitimate.rabbitears.api.models.PlaylistKind
import enterprises.legitimate.rabbitears.api.models.PlaylistPlayOrderItem

/**
 * Playlists, their entries and play order as the server answers them to the active profile for the
 * same rows. Totals count only the play order's rows the profile may see, as playlist.Repo's
 * visible clause does.
 */
internal object PlaylistRows {
    /** Sync schema 1's id of an owner the household may not see, which names no row. */
    const val NOBODY = "00000000-0000-7000-8000-000000000000"

    /** Whether the item in [column] is one the profile bound at ?1 may see. */
    fun seen(column: String) = "$column IN (SELECT item_id FROM profile_item WHERE account_id = ?1)"

    private val SEEN_ROWS =
        "FROM playlist_row r WHERE r.playlist_id = p.id AND ${seen("r.item_id")}"

    /**
     * Whether the profile bound at [me] may open playlist `p`, as playlist access decides: one
     * profile_playlist lists, or a station's own that it owns or that reaches it.
     */
    fun opens(me: String) =
        "(p.id IN (SELECT playlist_id FROM profile_playlist WHERE account_id = $me) " +
            "OR p.station_owned AND (p.owner_id = $me " +
            "OR p.id IN (SELECT playlist_id FROM playlist_reach WHERE account_id = $me)))"

    /** The playlists profile_playlist lists for the profile, by name, as listPlaylists answers. */
    fun playlists(db: SQLiteConnection, profile: ByteArray): List<Playlist> =
        playlists(
            db,
            profile,
            null,
            "p.id IN (SELECT playlist_id FROM profile_playlist WHERE account_id = ?1)",
        )

    /** One playlist the profile may open, as getPlaylist answers; null when it may not. */
    fun playlist(db: SQLiteConnection, profile: ByteArray, id: ByteArray): Playlist? =
        playlists(db, profile, id, "p.id = ?2 AND ${opens("?1")}").firstOrNull()

    private fun playlists(
        db: SQLiteConnection,
        profile: ByteArray,
        id: ByteArray?,
        condition: String,
    ): List<Playlist> {
        val me = Uid.text(profile)
        return db.rows(
                "SELECT q.*, ${ReplicaRows.art("poster_url", "q.art_item_id", "?1")} AS poster_url FROM (" +
                    "SELECT p.id, p.owner_id, p.name, p.kind, p.last_played_at, p.created_at, " +
                    "p.modified_at, p.created_by, p.modified_by, " +
                    "CASE WHEN p.owner_id = ?1 THEN 'owner' " +
                    "WHEN (SELECT MAX(ra.access = 'write') FROM playlist_reach ra " +
                    "WHERE ra.playlist_id = p.id AND ra.account_id = ?1) " +
                    "AND (SELECT kind FROM account WHERE id = ?1) <> 'kid' THEN 'write' " +
                    "ELSE 'read' END AS access, " +
                    "EXISTS (SELECT 1 FROM playlist_share s WHERE s.playlist_id = p.id) " +
                    "OR EXISTS (SELECT 1 FROM playlist_household_share s WHERE s.playlist_id = p.id) " +
                    "AS any_share, " +
                    "(SELECT COUNT(*) $SEEN_ROWS) AS item_count, " +
                    "(SELECT COALESCE(SUM(r.runtime_ms), 0) $SEEN_ROWS) AS duration_ms, " +
                    "(SELECT COUNT(*) $SEEN_ROWS AND NOT EXISTS (SELECT 1 FROM watch_state w " +
                    "WHERE w.account_id = ?1 AND w.item_id = r.item_id AND w.watched = 1)) " +
                    "AS unwatched_count, " +
                    "(SELECT a FROM (SELECT f.rank, f.id, " +
                    "COALESCE(CASE WHEN ${seen("f.item_id")} THEN f.item_id END, " +
                    "(SELECT item.id FROM collection_movie cm JOIN item ON item.id = cm.item_id " +
                    "WHERE cm.collection_id = f.collection_id AND ${seen("item.id")} " +
                    "ORDER BY ${CollectionRows.ORDER} LIMIT 1)) AS a " +
                    "FROM playlist_entry f WHERE f.playlist_id = p.id) " +
                    "WHERE a IS NOT NULL ORDER BY rank, id LIMIT 1) AS art_item_id, " +
                    "(SELECT c.id FROM cover c WHERE c.playlist_id = p.id AND (c.item_id IS NULL " +
                    "OR EXISTS (SELECT 1 FROM playlist_entry ce " +
                    "WHERE ce.playlist_id = p.id AND ce.item_id = c.item_id) " +
                    "AND ${seen("c.item_id")})) AS cover_id, " +
                    "(SELECT c.name FROM ${ReplicaRows.visibleCard("?1", "p.owner_id")}) AS owner_name, " +
                    "EXISTS (SELECT 1 FROM smart_list l WHERE l.playlist_id = p.id) AS smart " +
                    "FROM playlist p WHERE $condition) q " +
                    "ORDER BY q.name COLLATE NOCASE, q.id",
                *listOfNotNull(profile, id).toTypedArray(),
            ) {
                it.row()
            }
            .mapNotNull { row ->
                val kind =
                    PlaylistKind.entries.firstOrNull { it.value == row["kind"] }
                        ?: return@mapNotNull null
                val access =
                    PlaylistAccess.entries.firstOrNull { it.value == row["access"] }
                        ?: return@mapNotNull null
                val owned = access == PlaylistAccess.owner
                val playlistId = Uid.text(row["id"] as ByteArray)
                Playlist(
                    id = playlistId,
                    profileId = (row["owner_id"] as ByteArray?)?.let(Uid::text) ?: NOBODY,
                    name = row["name"] as String,
                    access = access,
                    kind = kind,
                    itemCount = (row["item_count"] as Long).toInt(),
                    durationMs = row["duration_ms"] as Long,
                    createdAt = ReplicaRows.instant(row["created_at"] as Long),
                    modifiedAt = ReplicaRows.instant(row["modified_at"] as Long),
                    shared = !owned || row["any_share"] == 1L,
                    smart = row["smart"] == 1L,
                    unwatchedCount =
                        (row["unwatched_count"] as Long).toInt().takeIf {
                            kind != PlaylistKind.music
                        },
                    ownerName = if (owned) null else row["owner_name"] as String?,
                    artItemId = (row["art_item_id"] as ByteArray?)?.let(Uid::text),
                    lastPlayedAt = (row["last_played_at"] as Long?)?.let(ReplicaRows::instant),
                    posterUrl = row["poster_url"] as String?,
                    imageUrl =
                        (row["cover_id"] as ByteArray?)?.let {
                            "/api/v2/profiles/$me/playlists/$playlistId/image?v=${Uid.text(it)}"
                        },
                    createdBy = (row["created_by"] as ByteArray?)?.let(Uid::text),
                    modifiedBy = (row["modified_by"] as ByteArray?)?.let(Uid::text),
                )
            }
    }

    /**
     * The playlist's entries in rank order, as listPlaylistEntries answers: positions count every
     * entry, and a kid, or an adult hiding kids' content, gets only those standing for a row it may
     * see.
     */
    fun entries(
        db: SQLiteConnection,
        profile: ByteArray,
        playlist: ByteArray,
    ): List<PlaylistEntry> {
        val totals =
            db.rows(
                    "SELECT r.entry_id, COUNT(*) AS n, COALESCE(SUM(r.runtime_ms), 0) AS ms " +
                        "FROM playlist_row r WHERE r.playlist_id = ?2 AND ${seen("r.item_id")} " +
                        "GROUP BY r.entry_id",
                    profile,
                    playlist,
                ) {
                    Uid.text(it.getBlob(0)) to (it.getLong(1).toInt() to it.getLong(2))
                }
                .toMap()
        val narrowed =
            db.rows("SELECT browse_mode FROM profile_audience WHERE account_id = ?", profile) {
                    it.getLong(0)
                }
                .firstOrNull() != 0L
        val rows =
            db.rows(
                    "SELECT e.id, e.playlist_id, e.item_id, e.collection_id, e.edition_id, e.rank, " +
                        "e.added_at, e.created_at, e.modified_at, e.created_by, e.modified_by, i.kind, " +
                        "ROW_NUMBER() OVER (ORDER BY e.rank, e.id) - 1 AS position " +
                        "FROM playlist_entry e LEFT JOIN item i ON i.id = e.item_id " +
                        "WHERE e.playlist_id = ? ORDER BY e.rank, e.id",
                    playlist,
                ) {
                    it.row()
                }
                .filter { !narrowed || totals[Uid.text(it["id"] as ByteArray)] != null }
        val itemIds = rows.mapNotNull { it["item_id"] as ByteArray? }
        val items = catalogItems(db, profile, itemIds)
        val songs = songs(db, profile, itemIds)
        val albums = albums(db, profile, itemIds)
        val artists = artists(db, profile, itemIds)
        val videos = YouTubeRows.videos(db, Uid.text(profile), itemIds.map(Uid::text))
        val collections =
            CollectionRows.collections(
                db,
                rows.mapNotNull { it["collection_id"] as ByteArray? },
                profile,
            )
        return rows.mapNotNull { row ->
            val id = Uid.text(row["id"] as ByteArray)
            val total = totals[id] ?: (0 to 0L)
            val entry =
                PlaylistEntry(
                    id = id,
                    playlistId = Uid.text(row["playlist_id"] as ByteArray),
                    position = (row["position"] as Long).toInt(),
                    kind = PlaylistEntryKind.movie,
                    itemCount = total.first,
                    durationMs = total.second,
                    addedAt = ReplicaRows.instant(row["added_at"] as Long),
                    createdAt = ReplicaRows.instant(row["created_at"] as Long),
                    modifiedAt = ReplicaRows.instant(row["modified_at"] as Long),
                    rank = row["rank"] as String?,
                    createdBy = (row["created_by"] as ByteArray?)?.let(Uid::text),
                    modifiedBy = (row["modified_by"] as ByteArray?)?.let(Uid::text),
                )
            (row["collection_id"] as ByteArray?)?.let { collectionId ->
                // One the replica lacks is gone, and the server's cascade takes its entries.
                val collection = collections[Uid.text(collectionId)] ?: return@mapNotNull null
                return@mapNotNull entry.copy(
                    kind = PlaylistEntryKind.collection,
                    collectionId = collection.id,
                    collection = collection.copy(movieCount = total.first),
                )
            }
            val itemBytes = row["item_id"] as ByteArray? ?: return@mapNotNull null
            val kind =
                PlaylistEntryKind.entries.firstOrNull { it.value == row["kind"] }
                    ?: return@mapNotNull null
            val itemId = Uid.text(itemBytes)
            val edition = row["edition_id"] as ByteArray?
            val named =
                entry.copy(
                    itemId = itemId,
                    kind = kind,
                    editionId = edition?.let(Uid::text),
                    editionName = edition?.let { Editions.name(it, itemBytes, db) },
                )
            when (kind) {
                PlaylistEntryKind.song -> named.copy(song = songs[itemId])
                PlaylistEntryKind.album -> named.copy(album = albums[itemId])
                PlaylistEntryKind.artist -> named.copy(artist = artists[itemId])
                PlaylistEntryKind.video -> named.copy(video = videos[itemId])
                PlaylistEntryKind.channel ->
                    named.copy(
                        channel =
                            YouTubeRows.channels(db, Uid.text(profile), id = itemId).firstOrNull(),
                    )
                else -> named.copy(item = items[itemId]?.first, show = items[itemId]?.second)
            }
        }
    }

    /** What playing the playlist plays to the profile, as listPlaylistPlayOrder answers. */
    fun playOrder(
        db: SQLiteConnection,
        profile: ByteArray,
        playlist: ByteArray,
    ): List<PlaylistPlayOrderItem> {
        val rows =
            db.rows(
                "SELECT r.entry_id, r.item_id, i.kind, r.edition_id, r.runtime_ms FROM playlist_row r " +
                    "JOIN item i ON i.id = r.item_id " +
                    "WHERE r.playlist_id = ?2 AND ${seen("r.item_id")} ORDER BY r.seq",
                profile,
                playlist,
            ) {
                it.row()
            }
        val ids = rows.map { it["item_id"] as ByteArray }
        val songs = songs(db, profile, ids)
        val items = catalogItems(db, profile, ids)
        val videos = YouTubeRows.videos(db, Uid.text(profile), ids.map(Uid::text))
        val names = mutableMapOf<String, String?>()
        return rows.mapNotNull { row ->
            val itemBytes = row["item_id"] as ByteArray
            val itemId = Uid.text(itemBytes)
            val kind =
                PlaylistEntryKind.entries.firstOrNull { it.value == row["kind"] }
                    ?: return@mapNotNull null
            val edition = (row["edition_id"] as ByteArray?)
            val editionId = edition?.let(Uid::text)
            val editionName = edition?.let { e ->
                names.getOrPut(Uid.text(e)) { Editions.name(e, itemBytes, db) }
            }
            val song = songs[itemId]
            val video = videos[itemId]
            val film = song == null && video == null
            PlaylistPlayOrderItem(
                entryId = Uid.text(row["entry_id"] as ByteArray),
                itemId = itemId,
                kind = kind,
                editionId = editionId,
                editionName = editionName,
                durationMs = if (song != null) song.durationMs else row["runtime_ms"] as Long?,
                item = if (film) items[itemId]?.first else null,
                show = if (film) items[itemId]?.second else null,
                song = song,
                video = video,
            )
        }
    }

    /** Movies, shows, seasons and episodes by id, each with the show above a season or episode. */
    private fun catalogItems(
        db: SQLiteConnection,
        profile: ByteArray,
        ids: List<ByteArray>,
    ): Map<String, Pair<Item, Item?>> {
        val shows =
            db.rows(
                    "SELECT i.id, COALESCE((SELECT p.parent_id FROM item p " +
                        "WHERE p.id = i.parent_id AND p.kind = 'season'), i.parent_id) AS show_id " +
                        "FROM item i WHERE i.kind IN ('season', 'episode') " +
                        "AND i.id IN (SELECT unhex(value, '-') FROM json_each(?))",
                    ReplicaRows.json(ids.map(Uid::text)),
                ) {
                    if (it.isNull(1)) null else Uid.text(it.getBlob(0)) to Uid.text(it.getBlob(1))
                }
                .filterNotNull()
                .toMap()
        val items =
            ReplicaRows.items(db, ids.map(Uid::text) + shows.values, Uid.text(profile))
                .associateBy { it.id }
        return items.mapValues { (id, item) -> item to shows[id]?.let(items::get) }
    }

    /** Songs by id, as the server's music views read them with nothing left out. */
    fun songs(
        db: SQLiteConnection,
        profile: ByteArray,
        ids: List<ByteArray>,
    ): Map<String, MusicSong> =
        db.rows(
                "SELECT ${MusicRows.songColumns("?1")} FROM music_song m JOIN item s ON s.id = m.item_id " +
                    "WHERE m.item_id IN (SELECT unhex(value, '-') FROM json_each(?2))",
                profile,
                ReplicaRows.json(ids.map(Uid::text)),
            ) {
                MusicRows.song(it.row())
            }
            .associateBy { it.id }

    /**
     * Albums by id, counting every song. shortcut: lastPlayedAt stays null, as the server reads it
     * from playback sessions the replica lacks.
     */
    fun albums(
        db: SQLiteConnection,
        profile: ByteArray,
        ids: List<ByteArray>,
    ): Map<String, MusicAlbum> {
        val rows =
            db.rows(
                "SELECT al.id, al.library_id, al.parent_id, al.parsed_title, al.parsed_year, " +
                    "al.added_at, ma.artist_name, ma.song_count, ma.duration_ms, ma.lossless, " +
                    "${ReplicaRows.art("poster_url", "al.id", "?1")} AS poster_url " +
                    "FROM music_album ma JOIN item al ON al.id = ma.item_id " +
                    "WHERE ma.item_id IN (SELECT unhex(value, '-') FROM json_each(?2))",
                profile,
                ReplicaRows.json(ids.map(Uid::text)),
            ) {
                it.row()
            }
        val extras = MusicRows.extras(db, rows)
        return rows
            .map { MusicRows.album(it, extras[Uid.text(it["id"] as ByteArray)]) }
            .associateBy { it.id }
    }

    /** Artists by id, counting every album and song. */
    fun artists(
        db: SQLiteConnection,
        profile: ByteArray,
        ids: List<ByteArray>,
    ): Map<String, MusicArtist> {
        val rows =
            db.rows(
                "SELECT a.id, a.library_id, a.parsed_title, a.sort_title, a.added_at, " +
                    "mr.album_count, mr.song_count, " +
                    "${ReplicaRows.art("poster_url", "a.id", "?1")} AS poster_url " +
                    "FROM music_artist mr JOIN item a ON a.id = mr.item_id " +
                    "WHERE mr.item_id IN (SELECT unhex(value, '-') FROM json_each(?2))",
                profile,
                ReplicaRows.json(ids.map(Uid::text)),
            ) {
                it.row()
            }
        val extras = MusicRows.extras(db, rows)
        return rows
            .map { MusicRows.artist(it, extras[Uid.text(it["id"] as ByteArray)]) }
            .associateBy { it.id }
    }
}
