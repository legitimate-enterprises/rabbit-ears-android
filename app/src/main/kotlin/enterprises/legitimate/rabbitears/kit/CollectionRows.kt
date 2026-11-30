package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import enterprises.legitimate.rabbitears.api.models.Collection
import enterprises.legitimate.rabbitears.api.models.CollectionSource

/**
 * Movie collections as the server answers them to the active profile of the device's household for
 * the same rows.
 */
internal object CollectionRows {
    private const val RELEASED =
        "COALESCE((SELECT md.release_date FROM item_shown md WHERE md.item_id = item.id), " +
            "CAST(item.parsed_year AS TEXT))"

    /**
     * collection.Order over collection_movie cm and item: by position while they carry one, else by
     * release date (a bare year before full dates of that year, undated last), then sort title.
     */
    val ORDER =
        "cm.position IS NULL, cm.position, $RELEASED IS NULL, $RELEASED, " +
            "${ReplicaRows.sortTitle("item")} COLLATE NOCASE, item.id"

    /**
     * The [column] profile_collection_art names for collection `c` as the profile [me] is shown it.
     */
    fun art(column: String, me: String) =
        "(SELECT $column FROM profile_collection_art WHERE account_id = $me AND collection_id = c.id)"

    /** Whether rules choose collection `c`'s movies. */
    const val SMART = "EXISTS (SELECT 1 FROM smart_list l WHERE l.collection_id = c.id)"

    /**
     * The collections by id, whoever may see them, counting nothing, with the art [profile] is
     * shown, for a playlist entry to fill in.
     */
    fun collections(
        db: SQLiteConnection,
        ids: List<ByteArray>,
        profile: ByteArray,
    ): Map<String, Collection> =
        db.rows(
                "SELECT c.*, $SMART AS smart, ${art("poster_url", "?1")} AS poster_url, " +
                    "${art("backdrop_url", "?1")} AS backdrop_url " +
                    "FROM collection c WHERE c.id IN (SELECT unhex(value, '-') FROM json_each(?2))",
                profile,
                ReplicaRows.json(ids.map(Uid::text)),
            ) {
                collection(it.row(), 0, false)
            }
            .filterNotNull()
            .associateBy { it.id }

    private fun collection(row: Map<String, Any?>, count: Int, customOrder: Boolean): Collection? {
        val source =
            CollectionSource.entries.firstOrNull { it.value == row["source"] } ?: return null
        return Collection(
            id = Uid.text(row["id"] as ByteArray),
            source = source,
            name = row["name"] as String,
            movieCount = count,
            createdAt = ReplicaRows.instant(row["created_at"] as Long),
            modifiedAt = ReplicaRows.instant(row["modified_at"] as Long),
            overview = (row["overview"] as String?)?.takeIf { it.isNotEmpty() },
            householdId = (row["household_id"] as ByteArray?)?.let(Uid::text),
            tmdbId = row["tmdb_id"] as Long?,
            customOrder = customOrder,
            smart = row["smart"] == 1L,
            posterUrl = row["poster_url"] as String?,
            backdropUrl = row["backdrop_url"] as String?,
            createdBy = (row["created_by"] as ByteArray?)?.let(Uid::text),
            modifiedBy = (row["modified_by"] as ByteArray?)?.let(Uid::text),
        )
    }
}
