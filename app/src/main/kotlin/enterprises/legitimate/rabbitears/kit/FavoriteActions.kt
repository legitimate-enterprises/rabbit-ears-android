package enterprises.legitimate.rabbitears.kit

/*
 * Stars, each applied to the replica as the server's favorite repository stores it and queued for
 * replay with the action's instant.
 */

/** A title already starred keeps its first instant. */
suspend fun ActionQueue.putFavorite(item: String, profileId: String) =
    act(
        "putFavorite",
        profileId,
        listOf(touchedRow("favorite", profileId, item)),
        call = { at -> profiles.putFavorite(profileId, item, at) },
        apply = { db, at ->
            db.execute(
                "INSERT INTO favorite (account_id, item_id, created_at) VALUES (?, ?, ?) " +
                    "ON CONFLICT (account_id, item_id) DO NOTHING",
                ReplicaRows.id(profileId),
                ReplicaRows.id(item),
                at,
            )
        },
    )

/** A star made later than the action stays. */
suspend fun ActionQueue.deleteFavorite(item: String, profileId: String) =
    act(
        "deleteFavorite",
        profileId,
        listOf(touchedRow("favorite", profileId, item)),
        call = { at -> profiles.deleteFavorite(profileId, item, at) },
        apply = { db, at ->
            db.execute(
                "DELETE FROM favorite WHERE account_id = ? AND item_id = ? AND created_at <= ?",
                ReplicaRows.id(profileId),
                ReplicaRows.id(item),
                at,
            )
        },
    )
