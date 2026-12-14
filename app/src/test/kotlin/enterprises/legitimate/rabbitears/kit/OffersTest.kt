package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import enterprises.legitimate.rabbitears.api.models.AccountKind
import java.io.IOException
import java.time.Duration
import java.time.ZoneOffset
import java.util.Locale
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** A profile of another household, as an offer of it shows it. */
fun SQLiteConnection.offeredCard(id: Int, name: String, revoked: Boolean = false) =
    execute(
        "INSERT INTO account_card(id, name, kind, household_id, revoked_at, pending) " +
            "VALUES (?, ?, 'kid', ?, ?, 0)",
        idBytes(id),
        name,
        idBytes(8),
        if (revoked) 1000L else null,
    )

fun SQLiteConnection.offerIn(
    id: Int,
    profile: Int,
    from: Int,
    to: Int,
    created: String,
    expires: String = "2099-01-01T00:00:00Z",
) =
    execute(
        "INSERT INTO profile_offer_in VALUES (?, ?, ?, ?, ?, ?, ?)",
        idBytes(id),
        idBytes(profile),
        idBytes(8),
        idBytes(from),
        ms(created),
        ms(expires),
        idBytes(to),
    )

fun SQLiteConnection.offerOut(
    id: Int,
    profile: Int,
    from: Int,
    email: String,
    created: String,
    expires: String = "2099-01-01T00:00:00Z",
) =
    execute(
        "INSERT INTO profile_offer(id, profile_id, household_id, from_id, email, created_at, " +
            "expires_at, modified_at, created_by, modified_by) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, " +
            "?6, ?4, ?4)",
        idBytes(id),
        idBytes(profile),
        idBytes(7),
        idBytes(from),
        email,
        ms(created),
        ms(expires),
    )

fun SQLiteConnection.declineOffer(offer: Int, by: Int) =
    execute(
        "INSERT INTO profile_offer_decline VALUES (?, ?, 1000)",
        idBytes(by),
        idBytes(offer),
    )

/**
 * Offers of profiles, to the active adult and of their household, read from the replica and written
 * through the queue, or the server where it does not replay; they read and act as friend requests.
 */
class OffersTest {
    private lateinit var synced: SyncedReplica
    private lateinit var model: FriendsModel

    @Before
    fun setUp() = runBlocking {
        synced = SyncedReplica.open { db ->
            db.account(1, "Avery")
            db.account(2, "robin", kind = "kid")
            db.account(3, "Cy")
            db.account(4, "Visitor")
            db.execute("UPDATE account SET household_id = ? WHERE id = ?", idBytes(9), idBytes(4))
            db.account(5, "Invited kid", kind = "kid")
            db.execute("UPDATE account SET pending = 1 WHERE id = ?", idBytes(5))
            db.account(6, "Gone kid", kind = "kid")
            db.execute("UPDATE account SET revoked_at = 1000 WHERE id = ?", idBytes(6))
            db.execute(
                "INSERT INTO household(id, name, adult_id, created_at, modified_at) " +
                    "VALUES (?, 'The Zeds', ?, 0, 0)",
                idBytes(8),
                idBytes(10),
            )
            db.friend(10, "zed", color = "#2E6B5B")
            db.friend(11, "Bea")
            db.offeredCard(20, "Kit")
            db.offeredCard(21, "Lou")
            db.offeredCard(22, "Revoked", revoked = true)
            db.offeredCard(23, "Unseen")
            db.friend(19, "Stranger")
            db.account(24, "Unseen kid", kind = "kid")
            db.visible(1, 2, 3, 10, 11, 20, 21, 22, 99)
            db.visible(4, 10, 21)
            db.offerIn(40, profile = 20, from = 10, to = 1, created = "2026-02-01T00:00:00Z")
            db.offerIn(41, profile = 21, from = 11, to = 1, created = "2026-03-01T00:00:00Z")
            db.offerIn(42, profile = 22, from = 10, to = 1, created = "2026-03-02T00:00:00Z")
            db.offerIn(43, profile = 20, from = 11, to = 1, created = "2026-03-03T00:00:00Z")
            db.offerIn(
                44,
                profile = 21,
                from = 10,
                to = 1,
                created = "2025-12-01T00:00:00Z",
                expires = "2025-12-31T00:00:00Z",
            )
            db.offerIn(45, profile = 20, from = 10, to = 3, created = "2026-03-05T00:00:00Z")
            db.offerIn(46, profile = 20, from = 99, to = 1, created = "2026-03-06T00:00:00Z")
            db.offerIn(47, profile = 21, from = 10, to = 4, created = "2026-03-07T00:00:00Z")
            db.offerIn(48, profile = 23, from = 10, to = 1, created = "2026-03-08T00:00:00Z")
            db.offerIn(49, profile = 21, from = 19, to = 1, created = "2026-03-09T00:00:00Z")
            db.declineOffer(43, by = 1)
            db.offerOut(50, 2, 1, "pat@example.test", created = "2026-02-01T00:00:00Z")
            db.offerOut(51, 3, 3, "Lee@Example.test", created = "2026-04-01T00:00:00Z")
            db.offerOut(53, 24, 1, "una@example.test", created = "2026-05-01T00:00:00Z")
            db.offerOut(
                52,
                2,
                1,
                "old@example.test",
                created = "2025-12-01T00:00:00Z",
                expires = "2025-12-31T00:00:00Z",
            )
        }
        model = friends(1)
        model.load()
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

    private fun offline() {
        synced.server.before = { throw IOException("offline") }
    }

    private fun posted() = synced.server.called("POST /household/offers")

    private fun robin() = model.offerable.first { it.id == uid(2) }

    @Test
    fun receivedAreTheActiveAdultsOwnLiveOffersNewestFirst() {
        assertEquals(
            "not another member's, expired, declined, of a revoked profile, from a missing card, " +
                "or of or from someone not visible to the profile",
            listOf(41, 40).map(::uid),
            model.offersReceived.map { it.id },
        )
        val lou = model.offersReceived.first()
        assertEquals("Bea", lou.fromName)
        assertEquals(uid(11), lou.fromProfileId)
        assertEquals(ProfileColors.PALETTE[11 % 8], lou.fromColor)
        assertEquals("Lou", lou.profileName)
        assertEquals(uid(21), lou.profileId)
        assertEquals(AccountKind.kid, lou.profileKind)
        assertEquals(uid(8), lou.householdId)
        assertEquals("The Zeds", lou.householdName)
        assertEquals("#2E6B5B", model.offersReceived.last().fromColor)
    }

    @Test
    fun offersReceivedAreCountedForHouseholdNotFriends() {
        assertEquals(2, model.offerBadge)
        assertEquals(0, model.badge)
    }

    @Test
    fun sentAreTheHouseholdsUnexpiredOffersNewestFirst() {
        assertEquals(
            "not of a profile not visible to the profile",
            listOf(51, 50).map(::uid),
            model.offersSent.map { it.id },
        )
        assertEquals(
            listOf("Lee@Example.test", "pat@example.test"),
            model.offersSent.map { it.email },
        )
        assertEquals(listOf("Cy", "robin"), model.offersSent.map { it.profileName })
        assertEquals(listOf("Cy", "Avery"), model.offersSent.map { it.fromName })
        assertEquals(
            "robin · Sent Feb 1, 2026 · Expires Jan 1, 2099",
            FriendsModel.sentLine(model.offersSent[1], ZoneOffset.UTC, Locale.US),
        )
    }

    @Test
    fun offerableAreKidsAndAdultsWhoseOwnHouseholdItIsJoinedNotRevokedByName() {
        assertEquals(
            "the profile itself and those visible to it",
            listOf("Avery", "Cy", "robin"),
            model.offerable.map { it.name },
        )
    }

    @Test
    fun aVisitingAdultOnlyReceives() = runBlocking {
        val visitor = friends(4)
        visitor.load()
        assertTrue(visitor.offerable.isEmpty() && visitor.offersSent.isEmpty())
        assertEquals(listOf(uid(47)), visitor.offersReceived.map { it.id })
    }

    @Test
    fun aKidHasNoOffers() = runBlocking {
        val kid = friends(2, adult = false)
        kid.load()
        assertTrue(
            kid.offerable.isEmpty() && kid.offersReceived.isEmpty() && kid.offersSent.isEmpty(),
        )
    }

    @Test
    fun anOfferTakenSaysTheSameLineWhateverTheAnswer() = runBlocking {
        synced.server.on(
            "POST /household/offers",
            202,
            """{"id":"${uid(60)}","profileId":"${uid(2)}","profileName":"robin",""" +
                """"profileKind":"kid","fromProfileId":"${uid(1)}","fromName":"Avery",""" +
                """"email":"new@example.test","createdAt":"2026-06-01T00:00:00Z",""" +
                """"expiresAt":"2026-07-01T00:00:00Z"}""",
        )
        assertNull(model.offer(robin(), " new@example.test "))
        assertEquals("If they’re on this server, they’ll get your offer.", model.notice)
        val body = posted().single().body
        assertTrue(body, body.contains(""""email":"new@example.test""""))
        assertTrue(body, body.contains(""""profileId":"${uid(2)}""""))
        assertEquals(emptyList<String>(), synced.queued())
    }

    @Test
    fun offeringAgainWhatTheHouseholdOffersSendsNothingAndSaysTheSame() = runBlocking {
        assertNull(model.offer(robin(), " PAT@example.test"))
        assertEquals(FriendsModel.OFFERED, model.notice)
        assertTrue(posted().isEmpty())
        assertEquals(emptyList<String>(), synced.queued())
    }

    @Test
    fun aMalformedEmailIsRefusedHereAndByTheServerWithTheSameLine() = runBlocking {
        assertEquals("Enter a valid email address.", model.offer(robin(), "pat@"))
        assertTrue(posted().isEmpty())
        synced.server.error("POST /household/offers", 400, "bad_request", "email is not an email")
        assertEquals(
            "Enter a valid email address.",
            model.offer(robin(), "pat@example.invalid"),
        )
        assertNull(model.notice)
    }

    @Test
    fun tooManyOffersSaysSoInline() = runBlocking {
        synced.server.error("POST /household/offers", 429, "too_many_requests")
        assertEquals(
            "You’ve sent a lot of offers today. Try again later.",
            model.offer(robin(), "new@example.test"),
        )
        assertNull(model.notice)
    }

    /** A conflict is either a client id in use or a profile no longer to be had. */
    @Test
    fun aConflictIsTriedOnceMoreUnderANewIdThenSaysTheProfileCannotBeShared() = runBlocking {
        synced.server.error("POST /household/offers", 409, "conflict")
        assertEquals("robin can no longer be shared.", model.offer(robin(), "new@example.test"))
        assertEquals(2, posted().map { it.body }.toSet().size)
        assertNull(model.notice)
    }

    @Test
    fun offlineAnOfferIsQueuedAndShownAtOnce() = runBlocking {
        offline()
        assertNull(model.offer(robin(), " new@example.test "))
        assertEquals(FriendsModel.OFFERED, model.notice)
        val sent = model.offersSent.first()
        assertEquals("new@example.test", sent.email)
        assertEquals("robin", sent.profileName)
        assertEquals("Avery", sent.fromName)
        assertEquals(Duration.ofDays(30), Duration.between(sent.createdAt, sent.expiresAt))
        assertEquals(listOf("sendProfileOffer POST /household/offers"), synced.queued())
        assertEquals(listOf("profile_offer ${sent.id}"), touchedText())
        assertEquals(sent.id, synced.lastBody()?.get("id")?.jsonPrimitive?.content)
    }

    @Test
    fun declineAndWithdrawAreQueuedAndApplyHereAtOnce() = runBlocking {
        offline()
        model.declineOffer(model.offersReceived.first { it.id == uid(40) })
        assertEquals(listOf(uid(41)), model.offersReceived.map { it.id })
        assertEquals(listOf("profile_offer_decline ${uid(1)} ${uid(40)}"), touchedText())
        model.withdrawOffer(model.offersSent.first { it.id == uid(50) })
        assertEquals(listOf(uid(51)), model.offersSent.map { it.id })
        assertEquals(listOf("profile_offer ${uid(50)}"), touchedText())
        assertNull(model.error)
        assertEquals(
            listOf(
                "deleteProfileOffer DELETE /household/offers/${uid(40)}",
                "deleteProfileOffer DELETE /household/offers/${uid(50)}",
            ),
            synced.queued(),
        )
    }

    private suspend fun touchedText() =
        synced.read(
            "SELECT table_name || ' ' || key1 || COALESCE(' ' || key2, '') FROM queue.action_touch " +
                "WHERE action = (SELECT MAX(seq) FROM queue.action)",
        ) {
            it.getText(0)
        }

    @Test
    fun acceptIsMadeOnTheServerAndNeverQueued() = runBlocking {
        synced.server.on("POST /household/offers/${uid(41)}/accept", 204)
        model.acceptOffer(model.offersReceived.first { it.id == uid(41) })
        assertEquals(listOf(uid(40)), model.offersReceived.map { it.id })
        assertNull(model.error)
        assertNull(model.notice)

        offline()
        model.acceptOffer(model.offersReceived.first())
        assertEquals(AppError.Unreachable.message, model.error)
        assertEquals(listOf(uid(40)), model.offersReceived.map { it.id })
        assertEquals(emptyList<String>(), synced.queued())
    }

    @Test
    fun anAcceptRefusedRemovesTheRowAndOnlyAConflictSaysWhy() = runBlocking {
        synced.server.error("POST /household/offers/${uid(41)}/accept", 404, "not_found")
        model.acceptOffer(model.offersReceived.first { it.id == uid(41) })
        assertEquals(listOf(uid(40)), model.offersReceived.map { it.id })
        assertNull(model.notice)
        assertNull(model.error)
        synced.server.error("POST /household/offers/${uid(40)}/accept", 409, "conflict")
        model.acceptOffer(model.offersReceived.first())
        assertTrue(model.offersReceived.isEmpty())
        assertEquals("Kit can no longer be added.", model.notice)
        assertNull(model.error)
    }

    @Test
    fun anOfferOfAProfileOfAKindThisBuildLacksIsLeftOutNotACrash() = runBlocking {
        synced.replica.write { db ->
            db.execute("UPDATE account_card SET kind = 'ghost' WHERE id = ?", idBytes(21))
            db.execute("UPDATE account SET kind = 'ghost' WHERE id = ?", idBytes(2))
        }
        val again = friends(1)
        again.load()
        assertEquals(listOf(40).map(::uid), again.offersReceived.map { it.id })
        assertEquals(listOf(51).map(::uid), again.offersSent.map { it.id })
    }
}
