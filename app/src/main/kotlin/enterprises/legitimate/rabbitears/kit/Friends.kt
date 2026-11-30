package enterprises.legitimate.rabbitears.kit

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import enterprises.legitimate.rabbitears.api.models.FriendRequestInput
import enterprises.legitimate.rabbitears.api.models.IncomingFriendRequest
import enterprises.legitimate.rabbitears.api.models.OutgoingFriendRequest
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * A friend, or a request's sender: their name and color, one with no color of its own wearing the
 * one its id picks.
 */
data class FriendCard(
    val id: String,
    val name: String,
    val color: String,
    /** The name of the friend's household, as share lists label them. */
    val household: String? = null,
)

/**
 * The active adult's friends and friend requests as the replica holds them, which are what
 * listFriendRequests and listFriends answer them; the replica is the household's, so rows of its
 * other members are left out. Accepting is made on the server at once, as it does not replay; the
 * rest is queued, and a send is too when the server cannot be reached. A kid [adult] false has none
 * of it. Nothing here tells whether an email belongs to anyone: every send taken answers alike, and
 * a sent request never shows a status.
 */
class FriendsModel(
    val api: Api,
    val replica: Replica,
    val queue: ActionQueue,
    val engine: SyncEngine?,
    val profileId: String,
    val adult: Boolean,
) {
    var friends by mutableStateOf<List<FriendCard>>(emptyList())
        private set

    private var unanswered by mutableStateOf<List<IncomingFriendRequest>>(emptyList())

    /** Requests the server said cannot be accepted, or were, until the replica drops them. */
    private var gone by mutableStateOf<Set<String>>(emptySet())

    val received: List<IncomingFriendRequest>
        get() = unanswered.filter { it.id !in gone }

    var sent by mutableStateOf<List<OutgoingFriendRequest>>(emptyList())
        private set

    var error by mutableStateOf<String?>(null)
        private set

    /** A line for the screen, as after a send. */
    var notice by mutableStateOf<String?>(null)
        private set

    /** The count beside Friends in Preferences: requests received. */
    val badge: Int
        get() = received.size

    private val me by lazy { ReplicaRows.id(profileId) }

    /**
     * Received leaves out what is expired, declined, from a friend, or from a sender whose card is
     * missing or revoked, which accepting would refuse. A purged row lags its expiry by up to an
     * hour. A replica that cannot be read holds none.
     */
    suspend fun load() {
        if (!adult) return
        val now = System.currentTimeMillis()
        val read = runCatching {
            replica.read { db ->
                Triple(
                    db.rows(
                        "SELECT r.id, r.from_id, c.name, c.color, r.created_at, r.expires_at " +
                            "FROM friend_request_in r " +
                            "JOIN account_card c ON c.id = r.from_id AND c.revoked_at IS NULL " +
                            "WHERE r.to_id = ?1 AND r.expires_at > ?2 " +
                            "AND NOT EXISTS (SELECT 1 FROM friend_request_decline d " +
                            "WHERE d.account_id = ?1 AND d.request_id = r.id) " +
                            "AND NOT EXISTS (SELECT 1 FROM friendship f " +
                            "WHERE (f.a_id = ?1 AND f.b_id = r.from_id) " +
                            "OR (f.b_id = ?1 AND f.a_id = r.from_id)) " +
                            "ORDER BY r.created_at DESC, r.id DESC",
                        me,
                        now,
                    ) {
                        val from = it.getBlob(1)
                        IncomingFriendRequest(
                            Uid.text(it.getBlob(0)),
                            Uid.text(from),
                            it.getText(2),
                            color(from, if (it.isNull(3)) null else it.getText(3)),
                            ReplicaRows.instant(it.getLong(4)),
                            ReplicaRows.instant(it.getLong(5)),
                        )
                    },
                    db.rows(
                        "SELECT id, email, created_at, expires_at FROM friend_request " +
                            "WHERE from_id = ? AND expires_at > ? ORDER BY created_at DESC, id DESC",
                        me,
                        now,
                    ) {
                        OutgoingFriendRequest(
                            Uid.text(it.getBlob(0)),
                            it.getText(1),
                            ReplicaRows.instant(it.getLong(2)),
                            ReplicaRows.instant(it.getLong(3)),
                        )
                    },
                    db.rows(
                        "SELECT c.id, c.name, c.color, h.name FROM friendship f " +
                            "JOIN account_card c ON c.id = CASE WHEN f.a_id = ?1 THEN f.b_id ELSE f.a_id END " +
                            "LEFT JOIN household h ON h.id = c.household_id " +
                            "WHERE (f.a_id = ?1 OR f.b_id = ?1) AND c.revoked_at IS NULL " +
                            "AND NOT COALESCE(c.pending, 0) ORDER BY c.name COLLATE NOCASE, c.id",
                        me,
                    ) {
                        val id = it.getBlob(0)
                        FriendCard(
                            Uid.text(id),
                            it.getText(1),
                            color(id, if (it.isNull(2)) null else it.getText(2)),
                            if (it.isNull(3)) null else it.getText(3),
                        )
                    },
                )
            }
        }
        val (r, s, f) = read.getOrNull() ?: Triple(emptyList(), emptyList(), emptyList())
        unanswered = r
        sent = s
        friends = f
    }

    /**
     * Asks whoever holds [email] to be friends. Null once it was taken, or when the adult's own
     * live request to the email stands, which is sent nothing; [notice] is then [SENT], the only
     * thing to say. Else the line under the field.
     */
    suspend fun send(email: String): String? {
        val trimmed = email.trim()
        if (!isEmail(trimmed)) return INVALID_EMAIL
        val standing = runCatching {
            replica.read { db ->
                db.rows(
                        "SELECT EXISTS (SELECT 1 FROM friend_request WHERE from_id = ? " +
                            "AND email = ? AND expires_at > ?)",
                        me,
                        trimmed,
                        System.currentTimeMillis(),
                    ) {
                        it.getLong(0) == 1L
                    }
                    .single()
            }
        }
        if (standing.getOrNull() != true) {
            try {
                post(trimmed)
                runCatching { engine?.catchUp() }
            } catch (e: Exception) {
                if (AppError.from(e, AppError.SignedOut) !== AppError.Unreachable)
                    return when (ApiError.from(e)?.code) {
                        "bad_request" -> INVALID_EMAIL
                        "too_many_requests" ->
                            "You've sent a lot of requests today. Try again later."
                        else -> AppError.from(e, AppError.SignedOut).message
                    }
                try {
                    queue.sendFriendRequest(newId(), trimmed, profileId)
                } catch (e: Exception) {
                    return AppError.from(e, AppError.SignedOut).message
                }
            }
        }
        notice = SENT
        load()
        return null
    }

    /**
     * A client id in use is the only conflict, so one more under a new id is taken whatever it
     * answers.
     */
    private suspend fun post(email: String) {
        for (retry in listOf(false, true)) {
            try {
                api.call { profiles.sendFriendRequest(FriendRequestInput(email, newId())) }
                return
            } catch (e: Exception) {
                if (ApiError.from(e)?.code != "conflict") throw e
                if (retry) return
            }
        }
    }

    /**
     * Online only. A request the server no longer lists goes silently; one whose sender can no
     * longer be a friend leaves with a [notice] saying so.
     */
    suspend fun accept(request: IncomingFriendRequest) {
        try {
            api.call { profiles.acceptFriendRequest(request.id) }
            gone += request.id
            error = null
            runCatching { engine?.catchUp() }
        } catch (e: Exception) {
            when (ApiError.from(e)?.status) {
                NOT_FOUND -> {
                    gone += request.id
                    error = null
                }
                CONFLICT -> {
                    gone += request.id
                    notice = "This person can no longer be added."
                    error = null
                }
                else -> error = AppError.from(e, AppError.SignedOut).message
            }
        }
        load()
    }

    suspend fun decline(request: IncomingFriendRequest) = queued {
        queue.declineFriendRequest(request.id, profileId)
    }

    suspend fun withdraw(request: OutgoingFriendRequest) = queued {
        queue.withdrawFriendRequest(request.id, profileId)
    }

    /** Ends the friendship; the friend is not told. */
    suspend fun remove(friend: FriendCard) = queued { queue.deleteFriend(friend.id, profileId) }

    private suspend fun queued(action: suspend () -> Unit) {
        if (!adult) return
        try {
            // A screen that closes mid-write must still read back what it did.
            withContext(NonCancellable) { action() }
            error = null
        } catch (e: Exception) {
            error = AppError.from(e, AppError.SignedOut).message
        }
        load()
    }

    companion object {
        const val SENT = "If they're on this server, they'll get your friend request."
        private const val NOT_FOUND = 404
        private const val CONFLICT = 409
        private val EMAIL = Regex("[^\\s@]+@[^\\s@]+\\.[^\\s@]+")
        private const val INVALID_EMAIL = "Enter a valid email address."

        private fun newId() = ClientErrors.uuid7(System.currentTimeMillis())

        /**
         * The stored color, else the palette color the id's last byte picks, as the server shows
         * it.
         */
        private fun color(id: ByteArray, color: String?) =
            color
                ?: ProfileColors.PALETTE[(id.last().toInt() and 0xFF) % ProfileColors.PALETTE.size]

        /** Whether [text] is shaped like an email; nothing else about it is checked. */
        fun isEmail(text: String) = EMAIL.matches(text.trim())

        /** A sent request's only line: when it was sent and when it expires. */
        fun sentLine(
            request: OutgoingFriendRequest,
            zone: ZoneId = ZoneId.systemDefault(),
            locale: Locale = Locale.getDefault(),
        ): String {
            val date = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)
            fun day(at: java.time.OffsetDateTime) = at.atZoneSameInstant(zone).format(date)
            return "Sent ${day(request.createdAt)} · Expires ${day(request.expiresAt)}"
        }
    }
}
