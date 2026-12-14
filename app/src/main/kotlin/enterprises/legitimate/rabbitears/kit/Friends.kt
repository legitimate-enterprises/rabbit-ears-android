package enterprises.legitimate.rabbitears.kit

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import enterprises.legitimate.rabbitears.api.models.FriendRequestInput
import enterprises.legitimate.rabbitears.api.models.IncomingFriendRequest
import enterprises.legitimate.rabbitears.api.models.IncomingProfileOffer
import enterprises.legitimate.rabbitears.api.models.OutgoingFriendRequest
import enterprises.legitimate.rabbitears.api.models.OutgoingProfileOffer
import enterprises.legitimate.rabbitears.api.models.ProfileOfferInput
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * A friend, a request's sender, or a profile to offer: their name and color, one with no color of
 * its own wearing the one its id picks.
 */
data class FriendCard(
    val id: String,
    val name: String,
    val color: String,
    /** A friend's email, when the replica holds it. */
    val email: String? = null,
    /** When the friendship began. */
    val since: Instant? = null,
    /** The friend's picture, which only the server knows: the replica holds none. */
    val avatarUrl: String? = null,
)

/**
 * The active adult's friends and friend requests, and the profile offers they received and their
 * household sent, as the replica holds them, which are what listFriendRequests, listFriends and
 * listProfileOffers answer them; the replica is the household's, so rows of its other members are
 * left out, but for the household's own offers. Accepting is made on the server at once, as it does
 * not replay; the rest is queued, and a send is too when the server cannot be reached. A kid
 * [adult] false has none of it. Nothing here tells whether an email belongs to anyone: every send
 * taken answers alike, and a sent request or offer never shows a status.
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

    private var offersUnanswered by mutableStateOf<List<IncomingProfileOffer>>(emptyList())

    val offersReceived: List<IncomingProfileOffer>
        get() = offersUnanswered.filter { it.id !in gone }

    /** The household's offers, for an adult whose own household it is; a visitor has none. */
    var offersSent by mutableStateOf<List<OutgoingProfileOffer>>(emptyList())
        private set

    /**
     * What the adult may offer, as sendProfileOffer takes it: a joined, unrevoked kid of the
     * household, or an adult whose own household it is. A visiting adult may offer none.
     */
    var offerable by mutableStateOf<List<FriendCard>>(emptyList())
        private set

    var error by mutableStateOf<String?>(null)
        private set

    /** A line for the screen, as after a send. */
    var notice by mutableStateOf<String?>(null)
        private set

    /** The count beside Friends in Preferences: requests received. */
    val badge: Int
        get() = received.size

    /** The count beside Household in Preferences: offers received. */
    val offerBadge: Int
        get() = offersReceived.size

    private val me by lazy { ReplicaRows.id(profileId) }

    /**
     * Received leaves out what is expired, declined, from a friend, or from a sender whose card is
     * missing or revoked, which accepting would refuse; an offer received leaves out the same of
     * its own, and one of a profile revoked or not joined. A purged row lags its expiry by up to an
     * hour. A replica that cannot be read holds none.
     */
    suspend fun load() {
        if (!adult) return
        val now = System.currentTimeMillis()
        val read = runCatching {
            replica.read { db ->
                val manages =
                    db.rows(
                            "SELECT EXISTS (SELECT 1 FROM account a, replica_meta m " +
                                "WHERE a.id = ? AND a.household_id = m.household_id)",
                            me,
                        ) {
                            it.getLong(0) == 1L
                        }
                        .single()
                Read(
                    db.rows(
                        "SELECT r.id, r.from_id, c.name, c.color, r.created_at, r.expires_at " +
                            "FROM friend_request_in r " +
                            "JOIN account_visible v ON v.profile_id = ?1 AND v.account_id = r.from_id " +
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
                            ProfileColors.shown(from, if (it.isNull(3)) null else it.getText(3)),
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
                        "SELECT c.id, c.name, c.color, fc.email, f.created_at FROM friendship f " +
                            "JOIN account_card c ON c.id = CASE WHEN f.a_id = ?1 THEN f.b_id ELSE f.a_id END " +
                            "JOIN account_visible v ON v.profile_id = ?1 AND v.account_id = c.id " +
                            "LEFT JOIN friend_card fc ON fc.id = c.id " +
                            "WHERE (f.a_id = ?1 OR f.b_id = ?1) AND c.revoked_at IS NULL " +
                            "AND NOT COALESCE(c.pending, 0) ORDER BY c.name COLLATE NOCASE, c.id",
                        me,
                    ) {
                        val id = it.getBlob(0)
                        FriendCard(
                            Uid.text(id),
                            it.getText(1),
                            ProfileColors.shown(id, if (it.isNull(2)) null else it.getText(2)),
                            if (it.isNull(3)) null else it.getText(3),
                            if (it.isNull(4)) null else Instant.ofEpochMilli(it.getLong(4)),
                        )
                    },
                    db.rows(
                            "SELECT o.id, o.profile_id, p.name, p.kind, o.household_id, " +
                                "COALESCE(h.name, ''), o.from_id, f.name, f.color, o.created_at, " +
                                "o.expires_at FROM profile_offer_in o " +
                                "JOIN account_card p ON p.id = o.profile_id AND p.revoked_at IS NULL " +
                                "AND NOT COALESCE(p.pending, 0) " +
                                "JOIN account_card f ON f.id = o.from_id " +
                                "JOIN account_visible vp ON vp.profile_id = ?1 AND vp.account_id = p.id " +
                                "JOIN account_visible vf ON vf.profile_id = ?1 AND vf.account_id = f.id " +
                                "LEFT JOIN household h ON h.id = o.household_id AND h.id IN " +
                                "(SELECT household_id FROM membership WHERE account_id = ?1 " +
                                "UNION SELECT c.household_id FROM account_visible hv " +
                                "JOIN account_card c ON c.id = hv.account_id WHERE hv.profile_id = ?1 " +
                                "UNION SELECT m.household_id FROM account_visible hv " +
                                "JOIN account_card c ON c.id = hv.account_id " +
                                "JOIN membership m ON m.account_id = c.id WHERE hv.profile_id = ?1) " +
                                "WHERE o.to_id = ?1 AND o.expires_at > ?2 " +
                                "AND NOT EXISTS (SELECT 1 FROM profile_offer_decline d " +
                                "WHERE d.account_id = ?1 AND d.offer_id = o.id) " +
                                "ORDER BY o.created_at DESC, o.id DESC",
                            me,
                            now,
                        ) {
                            val from = it.getBlob(6)
                            val kind = ReplicaRows.accountKind(it.getText(3)) ?: return@rows null
                            IncomingProfileOffer(
                                Uid.text(it.getBlob(0)),
                                Uid.text(it.getBlob(1)),
                                it.getText(2),
                                kind,
                                Uid.text(it.getBlob(4)),
                                it.getText(5),
                                Uid.text(from),
                                it.getText(7),
                                ProfileColors.shown(
                                    from,
                                    if (it.isNull(8)) null else it.getText(8),
                                ),
                                ReplicaRows.instant(it.getLong(9)),
                                ReplicaRows.instant(it.getLong(10)),
                            )
                        }
                        .filterNotNull(),
                    if (!manages) emptyList()
                    else
                        db.rows(
                                "SELECT o.id, o.profile_id, p.name, p.kind, o.from_id, " +
                                    "COALESCE(f.name, ''), o.email, o.created_at, o.expires_at " +
                                    "FROM profile_offer o JOIN account p ON p.id = o.profile_id " +
                                    "AND (p.id = ?1 OR p.id IN " +
                                    "(SELECT account_id FROM account_visible WHERE profile_id = ?1)) " +
                                    "LEFT JOIN account f ON f.id = o.from_id AND (f.id = ?1 OR f.id IN " +
                                    "(SELECT account_id FROM account_visible WHERE profile_id = ?1)) " +
                                    "WHERE o.expires_at > ?2 ORDER BY o.created_at DESC, o.id DESC",
                                me,
                                now,
                            ) {
                                val kind =
                                    ReplicaRows.accountKind(it.getText(3)) ?: return@rows null
                                OutgoingProfileOffer(
                                    Uid.text(it.getBlob(0)),
                                    Uid.text(it.getBlob(1)),
                                    it.getText(2),
                                    kind,
                                    Uid.text(it.getBlob(4)),
                                    it.getText(5),
                                    it.getText(6),
                                    ReplicaRows.instant(it.getLong(7)),
                                    ReplicaRows.instant(it.getLong(8)),
                                )
                            }
                            .filterNotNull(),
                    if (!manages) emptyList()
                    else
                        db.rows(
                            "SELECT id, name, color FROM account WHERE revoked_at IS NULL " +
                                "AND NOT COALESCE(pending, 0) AND (kind = 'kid' " +
                                "OR household_id = (SELECT household_id FROM replica_meta)) " +
                                "AND (id = ?1 OR id IN " +
                                "(SELECT account_id FROM account_visible WHERE profile_id = ?1)) " +
                                "ORDER BY name COLLATE NOCASE, id",
                            me,
                        ) {
                            val id = it.getBlob(0)
                            FriendCard(
                                Uid.text(id),
                                it.getText(1),
                                ProfileColors.shown(id, if (it.isNull(2)) null else it.getText(2)),
                            )
                        },
                )
            }
        }
        val got = read.getOrNull() ?: Read()
        val pictures = pictures()
        unanswered = got.received.map { it.copy(fromAvatarUrl = pictures[it.fromProfileId]) }
        sent = got.sent
        friends = got.friends.map { it.copy(avatarUrl = pictures[it.id]) }
        offersUnanswered =
            got.offersReceived.map { it.copy(fromAvatarUrl = pictures[it.fromProfileId]) }
        offersSent = got.offersSent
        offerable = got.offerable
    }

    /**
     * Pictures by person, from the server, as the replica holds none; they go only on people the
     * replica shows. A list the server does not answer adds none.
     */
    private suspend fun pictures(): Map<String, String> {
        suspend fun <T> got(list: suspend () -> List<T>) = runCatching {
            list()
        }
            .getOrDefault(emptyList())
        val friends = got {
            pages { o ->
                api.call { profiles.listFriends(limit = Paging.PAGE, offset = o ?: 0) }
                    .let { it.items to it.nextOffset }
            }
        }
        val requests = got { api.call { profiles.listFriendRequests() }.incoming }
        val offers = got { api.call { profiles.listProfileOffers() }.incoming }
        return buildMap {
            friends.forEach { f -> f.avatarUrl?.let { put(f.id, it) } }
            requests.forEach { r -> r.fromAvatarUrl?.let { put(r.fromProfileId, it) } }
            offers.forEach { o -> o.fromAvatarUrl?.let { put(o.fromProfileId, it) } }
        }
    }

    private class Read(
        val received: List<IncomingFriendRequest> = emptyList(),
        val sent: List<OutgoingFriendRequest> = emptyList(),
        val friends: List<FriendCard> = emptyList(),
        val offersReceived: List<IncomingProfileOffer> = emptyList(),
        val offersSent: List<OutgoingProfileOffer> = emptyList(),
        val offerable: List<FriendCard> = emptyList(),
    )

    /**
     * Asks whoever holds [email] to be friends. Null once it was taken, or when the adult's own
     * live request to the email stands, which is sent nothing; [notice] is then [SENT], the only
     * thing to say. Else the line under the field.
     */
    suspend fun send(email: String): String? =
        sendTo(
            email,
            "SELECT EXISTS (SELECT 1 FROM friend_request WHERE from_id = ?1 " +
                "AND email = ?2 AND expires_at > ?3)",
            me,
            SENT,
            "You’ve sent a lot of requests today. Try again later.",
            conflict = null,
            request = { id, to -> profiles.sendFriendRequest(FriendRequestInput(to, id)) },
            enqueue = { id, to -> queue.sendFriendRequest(id, to, profileId) },
        )

    /**
     * Offers [profile] to whoever holds [email], as [send] asks them to be friends; the household's
     * live offer of it to the email stands for a new one. A conflict past a client id in use is a
     * profile no longer to be had.
     */
    suspend fun offer(profile: FriendCard, email: String): String? =
        sendTo(
            email,
            "SELECT EXISTS (SELECT 1 FROM profile_offer WHERE profile_id = ?1 " +
                "AND email = ?2 AND expires_at > ?3)",
            ReplicaRows.id(profile.id),
            OFFERED,
            "You’ve sent a lot of offers today. Try again later.",
            conflict = "${profile.name} can no longer be shared.",
            request = { id, to ->
                profiles.sendProfileOffer(ProfileOfferInput(profile.id, to, id))
            },
            enqueue = { id, to -> queue.sendProfileOffer(id, profile.id, to, profileId) },
        )

    /** [standing] is asked ?1 [owner], ?2 the email and ?3 now. */
    private suspend fun sendTo(
        email: String,
        standing: String,
        owner: ByteArray,
        taken: String,
        tooMany: String,
        conflict: String?,
        request: Api.(id: String, email: String) -> Unit,
        enqueue: suspend (id: String, email: String) -> Unit,
    ): String? {
        val trimmed = email.trim()
        if (!isEmail(trimmed)) return INVALID_EMAIL
        val stands = runCatching {
            replica.read { db ->
                db.rows(standing, owner, trimmed, System.currentTimeMillis()) {
                        it.getLong(0) == 1L
                    }
                    .single()
            }
        }
        if (stands.getOrNull() != true) {
            try {
                post(conflict == null) { request(it, trimmed) }
                runCatching { engine?.catchUp() }
            } catch (e: Exception) {
                if (AppError.from(e, AppError.SignedOut) !== AppError.Unreachable)
                    return when (ApiError.from(e)?.code) {
                        "bad_request" -> INVALID_EMAIL
                        "too_many_requests" -> tooMany
                        "conflict" -> conflict
                        else -> null
                    } ?: AppError.from(e, AppError.SignedOut).message
                try {
                    enqueue(newId(), trimmed)
                } catch (e: Exception) {
                    return AppError.from(e, AppError.SignedOut).message
                }
            }
        }
        notice = taken
        load()
        return null
    }

    /**
     * A client id in use is a conflict, so one more is sent under a new id; a second is taken
     * whatever it answers when [conflictTaken].
     */
    private suspend fun post(conflictTaken: Boolean, call: Api.(id: String) -> Unit) {
        for (retry in listOf(false, true)) {
            try {
                api.call { call(newId()) }
                return
            } catch (e: Exception) {
                if (ApiError.from(e)?.code != "conflict") throw e
                if (retry) if (conflictTaken) return else throw e
            }
        }
    }

    /**
     * Online only. A request the server no longer lists goes silently; one whose sender can no
     * longer be a friend leaves with a [notice] saying so.
     */
    suspend fun accept(request: IncomingFriendRequest) =
        answer(request.id, "This person can no longer be added.") {
            profiles.acceptFriendRequest(request.id)
        }

    /** Online only, as [accept]; the profile joins the adult's own household. */
    suspend fun acceptOffer(offer: IncomingProfileOffer) =
        answer(offer.id, "${offer.profileName} can no longer be added.") {
            profiles.acceptProfileOffer(offer.id)
        }

    private suspend fun answer(id: String, conflict: String, call: Api.() -> Unit) {
        try {
            api.call(call)
            gone += id
            error = null
            runCatching { engine?.catchUp() }
        } catch (e: Exception) {
            when (ApiError.from(e)?.status) {
                NOT_FOUND -> {
                    gone += id
                    error = null
                }
                CONFLICT -> {
                    gone += id
                    notice = conflict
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

    suspend fun declineOffer(offer: IncomingProfileOffer) = queued {
        queue.declineProfileOffer(offer.id, profileId)
    }

    suspend fun withdrawOffer(offer: OutgoingProfileOffer) = queued {
        queue.withdrawProfileOffer(offer.id, profileId)
    }

    /** Ends the friendship; the friend is not told. */
    suspend fun remove(friend: FriendCard) = queued { queue.deleteFriend(friend.id, profileId) }

    private suspend fun queued(action: suspend () -> Unit) {
        if (!adult) return
        // A screen that closes mid-write must still read back what it did.
        attempt({ error = it }) { withContext(NonCancellable) { action() } }
        load()
    }

    companion object {
        const val SENT = "If they’re on this server, they’ll get your friend request."
        const val OFFERED = "If they’re on this server, they’ll get your offer."
        private const val NOT_FOUND = 404
        private const val CONFLICT = 409
        private val EMAIL = Regex("[^\\s@]+@[^\\s@]+\\.[^\\s@]+")
        private const val INVALID_EMAIL = "Enter a valid email address."

        private fun newId() = ClientErrors.uuid7(System.currentTimeMillis())

        /** Whether [text] is shaped like an email; nothing else about it is checked. */
        fun isEmail(text: String) = EMAIL.matches(text.trim())

        /**
         * How long a friendship that began at [since] has lasted at [now]: whole days elapsed, none
         * before it began, then whole years of 365 days.
         */
        fun friendsFor(since: Instant, now: Instant = Instant.now()): String {
            val days = maxOf(0, Math.floorDiv(now.toEpochMilli() - since.toEpochMilli(), DAY_MS))
            return when {
                days == 0L -> "Friends today"
                days < 365 -> "Friends ${days}d"
                else -> "Friends ${days / 365}y"
            }
        }

        private const val DAY_MS = 86_400_000L

        /** A sent request's only line: when it was sent and when it expires. */
        fun sentLine(
            request: OutgoingFriendRequest,
            zone: ZoneId = ZoneId.systemDefault(),
            locale: Locale = Locale.getDefault(),
        ) = sentLine(request.createdAt, request.expiresAt, zone, locale)

        /** A sent offer's only line: the profile, then when it was sent and when it expires. */
        fun sentLine(
            offer: OutgoingProfileOffer,
            zone: ZoneId = ZoneId.systemDefault(),
            locale: Locale = Locale.getDefault(),
        ) = "${offer.profileName} · ${sentLine(offer.createdAt, offer.expiresAt, zone, locale)}"

        private fun sentLine(
            created: OffsetDateTime,
            expires: OffsetDateTime,
            zone: ZoneId,
            locale: Locale,
        ): String {
            fun day(at: OffsetDateTime) =
                Format.date(at.atZoneSameInstant(zone).toLocalDate(), locale)
            return "Sent ${day(created)} · Expires ${day(expires)}"
        }
    }
}
