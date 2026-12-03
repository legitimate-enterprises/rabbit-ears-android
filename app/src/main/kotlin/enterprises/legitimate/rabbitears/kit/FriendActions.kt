package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.FriendRequestInput
import enterprises.legitimate.rabbitears.api.models.ProfileOfferInput

/*
 * The active adult's friend and profile offer writes that replay, each made in the replica at once.
 * Accepting does not replay, so it is never queued.
 */

/** A request or offer lives 30 days from when it is sent. */
private const val REQUEST_LIFE_MS = 30 * 86_400_000L

suspend fun ActionQueue.sendFriendRequest(id: String, email: String, profileId: String) =
    act(
        "sendFriendRequest",
        profileId,
        listOf(touchedRow("friend_request", id)),
        call = { profiles.sendFriendRequest(FriendRequestInput(email, id)) },
        apply = { db, at ->
            db.execute(
                "INSERT INTO friend_request(id, from_id, email, created_at, expires_at) " +
                    "VALUES (?, ?, ?, ?, ?)",
                ReplicaRows.id(id),
                ReplicaRows.id(profileId),
                email,
                at,
                at + REQUEST_LIFE_MS,
            )
        },
    )

/** The sender's own request goes. */
suspend fun ActionQueue.withdrawFriendRequest(id: String, profileId: String) =
    act(
        "deleteFriendRequest",
        profileId,
        listOf(touchedRow("friend_request", id)),
        call = { profiles.deleteFriendRequest(id) },
        apply = { db, _ ->
            db.execute("DELETE FROM friend_request WHERE id = ?", ReplicaRows.id(id))
        },
    )

/** A request to the adult is declined, which only they ever see. */
suspend fun ActionQueue.declineFriendRequest(id: String, profileId: String) =
    act(
        "deleteFriendRequest",
        profileId,
        listOf(touchedRow("friend_request_decline", profileId, id)),
        call = { profiles.deleteFriendRequest(id) },
        apply = { db, at ->
            db.execute(
                "INSERT OR IGNORE INTO friend_request_decline(account_id, request_id, created_at) " +
                    "VALUES (?, ?, ?)",
                ReplicaRows.id(profileId),
                ReplicaRows.id(id),
                at,
            )
        },
    )

/**
 * A friendship is stored once, its ids in bytewise order, which a canonical lowercase id's text
 * order is.
 */
suspend fun ActionQueue.deleteFriend(friendId: String, profileId: String) {
    val (low, high) = listOf(profileId.lowercase(), friendId.lowercase()).sorted()
    act(
        "deleteFriend",
        profileId,
        listOf(touchedRow("friendship", low, high)),
        call = { profiles.deleteFriend(friendId) },
        apply = { db, _ ->
            db.execute(
                "DELETE FROM friendship WHERE (a_id = ?1 AND b_id = ?2) OR (a_id = ?2 AND b_id = ?1)",
                ReplicaRows.id(low),
                ReplicaRows.id(high),
            )
        },
    )
}

/** An offer of [offered], a profile of the replica's household. */
suspend fun ActionQueue.sendProfileOffer(
    id: String,
    offered: String,
    email: String,
    profileId: String,
) =
    act(
        "sendProfileOffer",
        profileId,
        listOf(touchedRow("profile_offer", id)),
        call = { profiles.sendProfileOffer(ProfileOfferInput(offered, email, id)) },
        apply = { db, at ->
            db.execute(
                "INSERT INTO profile_offer(id, profile_id, household_id, from_id, email, " +
                    "created_at, expires_at, modified_at, created_by, modified_by) " +
                    "SELECT ?1, ?2, household_id, ?3, ?4, ?5, ?6, ?5, ?3, ?3 FROM replica_meta",
                ReplicaRows.id(id),
                ReplicaRows.id(offered),
                ReplicaRows.id(profileId),
                email,
                at,
                at + REQUEST_LIFE_MS,
            )
        },
    )

/** The household's own offer goes. */
suspend fun ActionQueue.withdrawProfileOffer(id: String, profileId: String) =
    act(
        "deleteProfileOffer",
        profileId,
        listOf(touchedRow("profile_offer", id)),
        call = { profiles.deleteProfileOffer(id) },
        apply = { db, _ ->
            db.execute("DELETE FROM profile_offer WHERE id = ?", ReplicaRows.id(id))
        },
    )

/** An offer to the adult is declined, which only they ever see. */
suspend fun ActionQueue.declineProfileOffer(id: String, profileId: String) =
    act(
        "deleteProfileOffer",
        profileId,
        listOf(touchedRow("profile_offer_decline", profileId, id)),
        call = { profiles.deleteProfileOffer(id) },
        apply = { db, at ->
            db.execute(
                "INSERT OR IGNORE INTO profile_offer_decline(account_id, offer_id, created_at) " +
                    "VALUES (?, ?, ?)",
                ReplicaRows.id(profileId),
                ReplicaRows.id(id),
                at,
            )
        },
    )
