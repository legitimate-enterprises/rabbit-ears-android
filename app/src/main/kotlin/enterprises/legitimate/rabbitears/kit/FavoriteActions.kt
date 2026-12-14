package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.FavoriteKind

/*
 * Stars, each applied to the replica as the server's favorite repository stores it and queued for
 * replay with the action's instant.
 */

/**
 * The replica table and id column a star of [kind] is kept in: items', a playlist's or a
 * collection's.
 */
private fun starTable(kind: FavoriteKind?): Pair<String, String> =
    when (kind) {
        FavoriteKind.playlist -> "favorite_playlist" to "playlist_id"
        FavoriteKind.collection -> "favorite_collection" to "collection_id"
        FavoriteKind.unknown_default_open_api ->
            throw ActionQueue.Failure.Unsendable("a favorite of a kind this app does not know")
        else -> "favorite" to "item_id"
    }

/** A title already starred keeps its first instant. */
suspend fun ActionQueue.putFavorite(item: String, profileId: String, kind: FavoriteKind? = null) =
    starTable(kind).let { (table, column) ->
        act(
            "putFavorite",
            profileId,
            listOf(touchedRow(table, profileId, item)),
            call = { at -> profiles.putFavorite(profileId = profileId, itemId = item, at = at) },
            apply = { db, at ->
                db.execute(
                    "INSERT INTO $table (account_id, $column, created_at) VALUES (?, ?, ?) " +
                        "ON CONFLICT (account_id, $column) DO NOTHING",
                    ReplicaRows.id(profileId),
                    ReplicaRows.id(item),
                    at,
                )
            },
        )
    }

/** A star made later than the action stays. */
suspend fun ActionQueue.deleteFavorite(
    item: String,
    profileId: String,
    kind: FavoriteKind? = null,
) =
    starTable(kind).let { (table, column) ->
        act(
            "deleteFavorite",
            profileId,
            listOf(touchedRow(table, profileId, item)),
            call = { at -> profiles.deleteFavorite(profileId = profileId, itemId = item, at = at) },
            apply = { db, at ->
                db.execute(
                    "DELETE FROM $table WHERE account_id = ? AND $column = ? AND created_at <= ?",
                    ReplicaRows.id(profileId),
                    ReplicaRows.id(item),
                    at,
                )
            },
        )
    }
