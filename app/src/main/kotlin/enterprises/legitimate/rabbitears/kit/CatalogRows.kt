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
