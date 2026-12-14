package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import enterprises.legitimate.rabbitears.api.models.DownloadTarget
import enterprises.legitimate.rabbitears.api.models.DownloadTitle
import enterprises.legitimate.rabbitears.api.models.FavoriteKind

/** One title a target stands for; [editionId] null plays the item's default edition. */
data class DownloadSeed(
    val itemId: String,
    val kind: DownloadTitle.Kind,
    val libraryId: String,
    val editionId: String? = null,
)

/**
 * [DownloadExpansion] over this replica. An empty replica has not loaded, so it answers nothing
 * rather than that every target is gone.
 */
fun Replica.downloadExpansion(): DownloadExpansion = { profile, target ->
    check(!isEmpty) { "The library has not loaded." }
    read { DownloadRows.expand(it, profile, target) }
}

/**
 * What a download target stands for to the profile, from the replica, once each in the server's
 * play order: a title itself, a show's, season's, album's, artist's or channel's episodes, songs or
 * videos, a collection's movies, and a playlist's play order. Only what the profile may see.
 */
internal object DownloadRows {
    private const val OPEN =
        "item.id IN (SELECT item_id FROM profile_item_open WHERE account_id = ?1)"
    private const val COLUMNS = "SELECT item.id, item.kind, item.library_id"
    private const val SONG_ORDER =
        "COALESCE(item.disc_number, 1), item.track_number IS NULL, item.track_number, " +
            "COALESCE(item.sort_title, item.parsed_title), item.id"

    /** A target the replica lacks, or the profile may not see, is a 404 not_found. */
    fun expand(db: SQLiteConnection, profile: String, target: DownloadTarget): List<DownloadSeed> {
        val me = ReplicaRows.id(profile)
        fun seeds(from: String, order: String, id: String, edition: String? = null) =
            db.rows("$COLUMNS $from AND $OPEN ORDER BY $order", me, ReplicaRows.id(id)) {
                    seed(it, edition)
                }
                .filterNotNull()
                .distinctBy { it.itemId }
        target.collectionId?.let { id ->
            db.rows("SELECT 1 FROM collection WHERE id = ?", ReplicaRows.id(id)) {}
                .ifEmpty { throw notFound() }
            return seeds(
                "FROM collection_movie cm JOIN item ON item.id = cm.item_id WHERE cm.collection_id = ?2",
                CollectionRows.ORDER,
                id,
            )
        }
        target.playlistId?.let { id ->
            val opens =
                db.rows(
                    "SELECT 1 FROM playlist p WHERE p.id = ?2 AND NOT p.station_owned " +
                        "AND ${PlaylistRows.opens("?1")}",
                    me,
                    ReplicaRows.id(id),
                ) {}
            if (opens.isEmpty()) throw notFound()
            return db.rows(
                    "$COLUMNS, r.edition_id FROM playlist_row r JOIN item ON item.id = r.item_id " +
                        "WHERE r.playlist_id = ?2 AND $OPEN ORDER BY r.seq",
                    me,
                    ReplicaRows.id(id),
                ) {
                    seed(it, if (it.isNull(3)) null else Uid.text(it.getBlob(3)))
                }
                .filterNotNull()
                .distinctBy { it.itemId }
        }
        val id = target.itemId ?: throw notFound()
        val kind =
            db.rows(
                    "SELECT item.kind FROM item WHERE item.id = ?2 AND $OPEN",
                    me,
                    ReplicaRows.id(id),
                ) {
                    it.getText(0)
                }
                .firstOrNull() ?: throw notFound()
        return when (replicaKind(kind)) {
            FavoriteKind.movie,
            FavoriteKind.episode,
            FavoriteKind.song,
            FavoriteKind.video ->
                db.rows(
                        "$COLUMNS FROM item WHERE item.id = ?2 AND $OPEN",
                        me,
                        ReplicaRows.id(id),
                    ) {
                        seed(it, target.editionId)
                    }
                    .filterNotNull()
            FavoriteKind.show ->
                seeds(
                    "FROM item se JOIN item ON item.parent_id = se.id AND " +
                        "item.kind = ${FavoriteKind.episode.sql} WHERE " +
                        "se.kind = ${FavoriteKind.season.sql} AND se.parent_id = ?2",
                    "COALESCE(se.season_number, 0) = 0, se.season_number, se.id, " +
                        "item.episode_number, item.id",
                    id,
                )
            FavoriteKind.season ->
                seeds(
                    "FROM item WHERE item.kind = ${FavoriteKind.episode.sql} AND item.parent_id = ?2",
                    "item.episode_number, item.id",
                    id,
                )
            FavoriteKind.album ->
                seeds(
                    "FROM item WHERE item.kind = ${FavoriteKind.song.sql} AND item.parent_id = ?2",
                    SONG_ORDER,
                    id,
                )
            FavoriteKind.artist ->
                seeds(
                    "FROM item JOIN item al ON al.id = item.parent_id WHERE " +
                        "item.kind = ${FavoriteKind.song.sql} " +
                        "AND (al.parent_id = ?2 OR item.artist_id = ?2)",
                    "al.parsed_year IS NULL, -al.parsed_year, " +
                        "COALESCE(al.sort_title, al.parsed_title), al.id, $SONG_ORDER",
                    id,
                )
            FavoriteKind.channel ->
                seeds(
                    "FROM item LEFT JOIN item_metadata m ON m.item_id = item.id " +
                        "AND m.source = 'local' WHERE item.kind = ${FavoriteKind.video.sql} AND " +
                        "item.parent_id = ?2",
                    VIDEO_ORDER,
                    id,
                )
            else -> throw notFound()
        }
    }

    /** Null for a kind this build does not know, which is not downloaded. */
    private fun seed(row: SQLiteStatement, edition: String?): DownloadSeed? {
        val kind =
            DownloadTitle.Kind.entries.firstOrNull {
                it.value == row.getText(1) && it != DownloadTitle.Kind.unknown_default_open_api
            } ?: return null
        return DownloadSeed(Uid.text(row.getBlob(0)), kind, Uid.text(row.getBlob(2)), edition)
    }

    private fun notFound() = ApiError(404, "not_found", "No longer available.")
}
