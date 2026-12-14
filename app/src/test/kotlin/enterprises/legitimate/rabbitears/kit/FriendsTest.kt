package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** A profile of another household as its card shows it. */
fun SQLiteConnection.friend(
    id: Int,
    name: String,
    color: String? = null,
    revoked: Boolean = false,
    pending: Boolean = false,
) =
    execute(
        "INSERT INTO account_card(id, name, kind, color, household_id, revoked_at, pending) " +
            "VALUES (?, ?, 'adult', ?, ?, ?, ?)",
        idBytes(id),
        name,
        color,
        idBytes(8),
        if (revoked) 1000L else null,
        pending,
    )

fun SQLiteConnection.friendship(first: Int, second: Int) =
    execute("INSERT INTO friendship VALUES (?, ?, 1000)", idBytes(first), idBytes(second))

fun SQLiteConnection.requestIn(
    id: Int,
    from: Int,
    to: Int,
    created: String,
    expires: String = "2099-01-01T00:00:00Z",
) =
    execute(
        "INSERT INTO friend_request_in VALUES (?, ?, ?, ?, ?)",
        idBytes(id),
        idBytes(from),
        ms(created),
        ms(expires),
        idBytes(to),
    )

fun SQLiteConnection.requestOut(
    id: Int,
    from: Int,
    email: String,
    created: String,
    expires: String = "2099-01-01T00:00:00Z",
) =
    execute(
        "INSERT INTO friend_request VALUES (?, ?, ?, ?, ?)",
        idBytes(id),
        idBytes(from),
        email,
        ms(created),
        ms(expires),
    )

fun SQLiteConnection.decline(request: Int, by: Int) =
    execute(
        "INSERT INTO friend_request_decline VALUES (?, ?, 1000)",
        idBytes(by),
        idBytes(request),
    )

/**
 * Friends and friend requests of the active adult, read from the replica and written through the
 * queue, or the server where it does not replay.
 */
class FriendsTest {
    private lateinit var synced: SyncedReplica
    private lateinit var model: FriendsModel

    @Before
    fun setUp() = runBlocking {
        synced = SyncedReplica.open { db ->
            db.account(1, "Avery")
            db.account(2, "Robin", kind = "kid")
            db.account(3, "Cy")
            db.execute(
                "INSERT INTO household(id, name, adult_id, created_at, modified_at) " +
                    "VALUES (?, 'The Zeds', ?, 0, 0)",
                idBytes(8),
                idBytes(10),
            )
            db.friend(10, "zed", color = "#2E6B5B")
            db.friend(11, "Bea")
            db.friend(12, "Gone", revoked = true)
            db.friend(13, "Invited", pending = true)
            db.friend(14, "Dana")
            db.friend(15, "Eli", revoked = true)
            db.friend(16, "Fay")
            db.friend(17, "Gus")
            db.friend(18, "Hal")
            db.friend(19, "Unseen")
            db.visible(1, 10, 11, 12, 13, 14, 15, 16, 17, 99)
            db.visible(3, 18)
            // Stored either way round.
            db.friendship(1, 10)
            db.friendship(11, 1)
            db.friendship(1, 12)
            db.friendship(13, 1)
            db.friendship(3, 18)
            db.friendship(1, 19)
            db.friendship(99, 1)
            db.execute("INSERT INTO friend_card VALUES (?, 'zed@example.test')", idBytes(10))
            db.requestIn(40, from = 14, to = 1, created = "2026-02-01T00:00:00Z")
            db.requestIn(41, from = 16, to = 1, created = "2026-03-01T00:00:00Z")
            db.requestIn(42, from = 15, to = 1, created = "2026-03-02T00:00:00Z")
            db.requestIn(43, from = 11, to = 1, created = "2026-03-03T00:00:00Z")
            db.requestIn(44, from = 17, to = 1, created = "2026-03-04T00:00:00Z")
            db.requestIn(
                45,
                from = 17,
                to = 1,
                created = "2025-12-01T00:00:00Z",
                expires = "2025-12-31T00:00:00Z",
            )
            db.requestIn(46, from = 18, to = 3, created = "2026-03-05T00:00:00Z")
            db.requestIn(47, from = 99, to = 1, created = "2026-03-06T00:00:00Z")
            db.requestIn(48, from = 19, to = 1, created = "2026-03-07T00:00:00Z")
            db.decline(44, by = 1)
            db.decline(46, by = 3)
            db.requestOut(50, 1, "pat@example.test", created = "2026-02-01T00:00:00Z")
            db.requestOut(51, 1, "Lee@Example.test", created = "2026-04-01T00:00:00Z")
            db.requestOut(
                52,
                1,
                "old@example.test",
                created = "2025-12-01T00:00:00Z",
                expires = "2025-12-31T00:00:00Z",
            )
            db.requestOut(53, 3, "cys@example.test", created = "2026-05-01T00:00:00Z")
        }
        model = friends(1)
        model.load()
        synced.server.calls.clear()
    }

    @After fun tearDown() = runBlocking { synced.remove() }

    /** As the app makes it, [profile] active. */
    private fun friends(profile: Int, adult: Boolean = true): FriendsModel {
        synced.replica.profile = uid(profile)
        return FriendsModel(
            synced.server.api(),
            synced.replica,
            synced.queue,
            null,
            uid(profile),
            adult,
        )
    }

    /** Every request fails before the server sees it. */
    private fun offline() {
        synced.server.before = { throw IOException("offline") }
    }

    private fun posted() = synced.server.called("POST /friend-requests")

    private suspend fun touched() =
        synced.read(
            "SELECT t.table_name || ' ' || t.key1 || COALESCE('/' || t.key2, '') " +
                "FROM queue.action_touch t ORDER BY t.action, t.rowid",
        ) {
            it.getText(0)
        }

    @Test
    fun receivedAreTheActiveAdultsOwnLiveRequestsNewestFirst() {
        assertEquals(
            "not another member's, expired, declined, from a friend, a revoked card or one missing",
            listOf(41, 40).map(::uid),
            model.received.map { it.id },
        )
        assertEquals(listOf("Fay", "Dana"), model.received.map { it.fromName })
        assertEquals(listOf(16, 14).map(::uid), model.received.map { it.fromProfileId })
        assertEquals(
            "no color is the server's by id",
            ProfileColors.PALETTE[16 % 8],
            model.received.first().fromColor,
        )
        assertEquals(2, model.badge)
    }

    @Test
    fun sentAreTheActiveAdultsOwnUnexpiredRequestsNewestFirstWithNoStatus() {
        assertEquals(listOf(51, 50).map(::uid), model.sent.map { it.id })
        assertEquals(listOf("Lee@Example.test", "pat@example.test"), model.sent.map { it.email })
        assertEquals(
            "Sent Feb 1, 2026 · Expires Jan 1, 2099",
            FriendsModel.sentLine(model.sent[1], ZoneOffset.UTC, Locale.US),
        )
    }

    @Test
    fun friendsAreEitherSideOfAFriendshipJoinedNotRevokedByNameIgnoringCase() {
        assertEquals(listOf("Bea", "zed"), model.friends.map { it.name })
        assertEquals("#2E6B5B", model.friends.last().color)
        assertEquals(ProfileColors.PALETTE[11 % 8], model.friends.first().color)
    }

    @Test
    fun noOneShowsWhoIsNotVisibleToTheProfileOrWhoseAccountIsGone() {
        val hidden = listOf(19, 99).map(::uid)
        assertTrue(model.friends.none { it.id in hidden })
        assertTrue(model.received.none { it.fromProfileId in hidden })
    }

    @Test
    fun picturesComeFromTheServerForPeopleTheReplicaShows() = runBlocking {
        val t = Json.T
        fun request(id: Int, from: Int, name: String, picture: String) =
            """{"id":"${uid(id)}","fromProfileId":"${uid(from)}","fromName":"$name",""" +
                """"fromColor":"#2E6B5B","createdAt":"$t","expiresAt":"2099-01-01T00:00:00Z",""" +
                """"fromAvatarUrl":"$picture"}"""
        fun friend(id: Int, name: String, picture: String) =
            Json.account("\"${uid(id)}\"", name).dropLast(1) + ""","avatarUrl":"$picture"}"""
        synced.server.on(
            "GET /friends",
            body = Json.page(friend(10, "zed", "/a/10"), friend(19, "Unseen", "/a/19")),
        )
        synced.server.on(
            "GET /friend-requests",
            body = """{"incoming":[${request(41, 16, "Fay", "/a/16")}],"outgoing":[]}""",
        )
        model.load()
        assertEquals(listOf(null, "/a/10"), model.friends.map { it.avatarUrl })
        assertEquals(listOf("/a/16", null), model.received.map { it.fromAvatarUrl })
        assertTrue("no one the replica hides", model.friends.none { it.id == uid(19) })
    }

    @Test
    fun aPictureOnALaterPageOfTheServersFriendsStillShows() = runBlocking {
        fun friend(id: Int, name: String, picture: String) =
            Json.account("\"${uid(id)}\"", name).dropLast(1) + ""","avatarUrl":"$picture"}"""
        synced.server.on("GET /friend-requests", body = """{"incoming":[],"outgoing":[]}""")
        synced.server.respond = { request ->
            if (request.url.encodedPath.endsWith("/friends")) {
                val second = request.url.queryParameter("offset") == "1"
                val item = if (second) friend(11, "Bea", "/a/11") else friend(10, "zed", "/a/10")
                200 to
                    """{"items":[$item],"total":2""" + (if (second) "}" else ""","nextOffset":1}""")
            } else {
                null
            }
        }
        model.load()
        assertEquals(listOf("/a/11", "/a/10"), model.friends.map { it.avatarUrl })
    }

    @Test
    fun aFriendCarriesTheirEmailWhereKnownAndWhenTheFriendshipBegan() {
        assertEquals(listOf(null, "zed@example.test"), model.friends.map { it.email })
        assertEquals(
            listOf(Instant.ofEpochMilli(1000), Instant.ofEpochMilli(1000)),
            model.friends.map { it.since },
        )
    }

    @Test
    fun aFriendshipsAgeIsWholeDaysThenWholeYears() {
        val start = Instant.parse("2026-01-01T12:00:00Z")
        fun age(days: Long, extraMs: Long = 0) =
            FriendsModel.friendsFor(start, start.plusMillis(days * 86_400_000 + extraMs))
        assertEquals("Friends today", age(0, 86_399_999))
        assertEquals("Friends today", age(-3))
        assertEquals("Friends 1d", age(1))
        assertEquals("Friends 364d", age(364, 86_399_999))
        assertEquals("Friends 1y", age(365))
        assertEquals("Friends 2y", age(800))
    }

    @Test
    fun aKidHasNoFriendsRequestsOrCounts() = runBlocking {
        val kid = friends(2, adult = false)
        kid.load()
        assertTrue(kid.friends.isEmpty() && kid.received.isEmpty() && kid.sent.isEmpty())
        assertEquals(0, kid.badge)
        kid.remove(model.friends.first())
        assertTrue(synced.server.calls.isEmpty())
        assertEquals(emptyList<String>(), synced.queued())
    }

    @Test
    fun sendingToOnesOwnLiveRequestSendsNothingAndSaysTheSame() = runBlocking {
        assertNull(model.send("  PAT@example.test "))
        assertEquals(FriendsModel.SENT, model.notice)
        assertTrue(posted().isEmpty())
        assertEquals(emptyList<String>(), synced.queued())
        assertEquals(2, model.sent.size)
    }

    @Test
    fun everyAcceptedSendSaysTheSameLineWhateverTheAnswer() = runBlocking {
        for ((email, answered) in listOf("new@example.test" to 60, "other@example.test" to 50)) {
            synced.server.on(
                "POST /friend-requests",
                202,
                """{"id":"${uid(answered)}","email":"$email","createdAt":"2026-06-01T00:00:00Z",""" +
                    """"expiresAt":"2026-07-01T00:00:00Z"}""",
            )
            assertNull(model.send(" $email"))
            assertEquals(
                "If they’re on this server, they’ll get your friend request.",
                model.notice,
            )
            assertTrue(posted().last().body.contains(""""email":"$email""""))
        }
        assertEquals("the server's own row comes by sync", 2, model.sent.size)
        assertEquals(emptyList<String>(), synced.queued())
    }

    @Test
    fun aMalformedEmailIsRefusedHereAndByTheServerWithTheSameLine() = runBlocking {
        listOf("", "pat", "pat@", "@example.test", "pat@example", "p at@example.test").forEach {
            assertFalse(it, FriendsModel.isEmail(it))
        }
        assertTrue(FriendsModel.isEmail(" pat@example.test "))
        assertEquals("Enter a valid email address.", model.send("pat@"))
        assertTrue(posted().isEmpty())
        synced.server.error("POST /friend-requests", 400, "bad_request", "email is not an email")
        assertEquals("Enter a valid email address.", model.send("pat@example.invalid"))
        assertNull(model.notice)
    }

    @Test
    fun tooManySendsSaysSoInline() = runBlocking {
        synced.server.error("POST /friend-requests", 429, "too_many_requests")
        assertEquals(
            "You’ve sent a lot of requests today. Try again later.",
            model.send("new@example.test"),
        )
        assertNull(model.notice)
    }

    @Test
    fun aClientIdInUseIsSentOnceMoreUnderANewOneThenSaysTheSame() = runBlocking {
        synced.server.error("POST /friend-requests", 409, "conflict")
        assertNull(model.send("new@example.test"))
        assertEquals(FriendsModel.SENT, model.notice)
        val ids =
            posted().map {
                kotlinx.serialization.json.Json.parseToJsonElement(it.body).let { e ->
                    (e as kotlinx.serialization.json.JsonObject)["id"]?.jsonPrimitive?.content
                }
            }
        assertEquals(2, ids.size)
        assertNotEquals(ids.first(), ids.last())
    }

    @Test
    fun offlineASendIsQueuedAndShownAtOnce() = runBlocking {
        offline()
        assertNull(model.send(" new@example.test "))
        assertEquals(FriendsModel.SENT, model.notice)
        val sent = model.sent.first()
        assertEquals("new@example.test", sent.email)
        assertEquals(Duration.ofDays(30), Duration.between(sent.createdAt, sent.expiresAt))
        assertEquals(listOf("sendFriendRequest POST /friend-requests"), synced.queued())
        assertEquals(listOf("friend_request ${sent.id}"), touched())
        assertEquals(sent.id, synced.lastBody()?.get("id")?.jsonPrimitive?.content)
    }

    @Test
    fun declineWithdrawAndRemoveAreQueuedAndApplyHereAtOnce() = runBlocking {
        offline()
        model.decline(model.received.first { it.id == uid(40) })
        assertEquals(listOf(uid(41)), model.received.map { it.id })
        model.withdraw(model.sent.first { it.id == uid(50) })
        assertEquals(listOf(uid(51)), model.sent.map { it.id })
        model.remove(model.friends.first { it.id == uid(11) })
        assertEquals(listOf(uid(10)), model.friends.map { it.id })
        assertNull(model.error)
        assertEquals(
            listOf(
                "deleteFriendRequest DELETE /friend-requests/${uid(40)}",
                "deleteFriendRequest DELETE /friend-requests/${uid(50)}",
                "deleteFriend DELETE /friends/${uid(11)}",
            ),
            synced.queued(),
        )
        assertEquals(
            "the friendship's ids as stored",
            listOf(
                "friend_request_decline ${uid(1)}/${uid(40)}",
                "friend_request ${uid(50)}",
                "friendship ${uid(1)}/${uid(11)}",
            ),
            touched(),
        )
    }

    @Test
    fun acceptIsMadeOnTheServerAndNeverQueued() = runBlocking {
        synced.server.on("POST /friend-requests/${uid(41)}/accept", 204)
        model.accept(model.received.first { it.id == uid(41) })
        assertEquals(listOf(uid(40)), model.received.map { it.id })
        assertNull(model.error)
        assertNull(model.notice)

        offline()
        model.accept(model.received.first())
        assertEquals(AppError.Unreachable.message, model.error)
        assertEquals("still there to accept online", listOf(uid(40)), model.received.map { it.id })
        assertEquals(emptyList<String>(), synced.queued())
    }

    @Test
    fun anAcceptRefusedRemovesTheRowAndOnlyAConflictSaysWhy() = runBlocking {
        synced.server.error("POST /friend-requests/${uid(41)}/accept", 404, "not_found")
        model.accept(model.received.first { it.id == uid(41) })
        assertEquals(listOf(uid(40)), model.received.map { it.id })
        assertNull(model.notice)
        assertNull(model.error)
        synced.server.error("POST /friend-requests/${uid(40)}/accept", 409, "conflict")
        model.accept(model.received.first())
        assertTrue(model.received.isEmpty())
        assertEquals("This person can no longer be added.", model.notice)
        assertNull(model.error)
    }
}
