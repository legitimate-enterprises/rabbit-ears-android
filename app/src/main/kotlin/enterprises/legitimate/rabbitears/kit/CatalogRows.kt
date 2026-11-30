package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import enterprises.legitimate.rabbitears.api.models.Item

/*
 * The server's catalog audiences over the replica, as item.Repo writes them.
 */

/**
 * A profile may see an item the way the server's AudienceFor decides, which Hide kids' content does
 * not narrow.
 */
internal const val SEEN_BY = "IN (SELECT item_id FROM profile_item_open WHERE account_id = ?)"

/** A profile browses an item the way the server's BrowseAudienceFor decides. */
internal const val BROWSED_BY = "IN (SELECT item_id FROM profile_item WHERE account_id = ?)"

/**
 * A movie's TMDB collection while the metadata settings use remote data, as collection.franchise.
 */
internal const val FRANCHISE =
    "FROM collection_movie cm JOIN item ON item.id = cm.item_id " +
        "WHERE cm.collection_id = (SELECT x.collection_id FROM collection_movie x " +
        "JOIN collection xc ON xc.id = x.collection_id " +
        "WHERE x.item_id = ?1 AND xc.source = 'tmdb' AND (SELECT use_remote FROM metadata_setting))"

/** An episode's show's episodes, as item.episodes. */
internal const val SHOW_EPISODES =
    "FROM item JOIN item se ON se.id = item.parent_id WHERE +item.kind = 'episode' " +
        "AND se.parent_id = (SELECT ps.parent_id FROM item pe JOIN item ps ON ps.id = pe.parent_id " +
        "WHERE pe.id = ?1)"

/** Seasons by number with specials (0 or none) last, then episodes by number. */
internal const val EPISODE_ORDER =
    "COALESCE(se.season_number, 0) = 0, se.season_number, se.id, item.episode_number, item.id"

/**
 * item.Repo.Neighbors: the nearest item on each side of [of] among [from], a FROM clause aliasing
 * the candidates `item` and ending in its WHERE, that [profile] browses; null for none.
 */
internal fun ReplicaRows.neighbors(
    db: SQLiteConnection,
    from: String,
    order: String,
    of: String,
    profile: String,
): Pair<String?, String?> =
    db.rows(
            "WITH o AS (SELECT item.id, LAG(item.id) OVER w AS prev, LEAD(item.id) OVER w AS next $from " +
                "AND (item.id = ?1 OR item.id IN (SELECT item_id FROM profile_item WHERE account_id = ?2)) " +
                "WINDOW w AS (ORDER BY $order)) SELECT prev, next FROM o WHERE id = ?1",
            id(of),
            id(profile),
        ) {
            (it.value(0) as ByteArray?)?.let(Uid::text) to
                (it.value(1) as ByteArray?)?.let(Uid::text)
        }
        .firstOrNull() ?: (null to null)

/**
 * A collection as the server answers it to the profile bound at the first parameter, over
 * `collection c`.
 */
internal val COLLECTION_SQL =
    "SELECT c.id, c.source, c.household_id, c.tmdb_id, c.name, c.overview, c.created_at, c.modified_at, " +
        "c.created_by, c.modified_by, " +
        "(SELECT COUNT(*) FROM collection_movie cm WHERE cm.collection_id = c.id " +
        "AND cm.item_id IN (SELECT item_id FROM profile_item WHERE account_id = a.account_id)) AS movie_count, " +
        "c.source = 'custom' AND EXISTS (SELECT 1 FROM collection_movie o WHERE o.collection_id = c.id " +
        "AND o.position IS NOT NULL) AS custom_order, ${CollectionRows.SMART} AS smart, " +
        "${CollectionRows.art("poster_url", "a.account_id")} AS poster_url, " +
        "${CollectionRows.art("backdrop_url", "a.account_id")} AS backdrop_url " +
        "FROM collection c JOIN profile_audience a ON a.account_id = ?"

/** Catalog items in the order of [ids], each once. */
fun ReplicaRows.items(db: SQLiteConnection, ids: List<String>, profile: String): List<Item> {
    val found =
        items(
                db,
                "i.id IN (SELECT unhex(value, '-') FROM json_each(?))",
                listOf(json(ids)),
                profile,
            )
            .associateBy { it.id }
    return ids.distinct().mapNotNull { found[it] }
}

/**
 * What [alias] sorts by: a movie or show its sort title, else, where the server sent none, the
 * title shown; anything else its parsed title.
 */
internal fun ReplicaRows.sortTitle(alias: String) =
    "CASE WHEN $alias.kind IN ('movie', 'show') THEN COALESCE($alias.sort_title, " +
        "(SELECT st.title FROM item_shown st WHERE st.item_id = $alias.id), $alias.parsed_title) " +
        "ELSE $alias.parsed_title END"
