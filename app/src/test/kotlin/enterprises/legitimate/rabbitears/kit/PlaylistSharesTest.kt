package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.PlaylistShareAccess
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Who has a playlist is read from the replica, who it may go to from the server; each change is
 * queued and shows at once.
 */
class PlaylistSharesTest {
    private lateinit var synced: SyncedReplica
    private lateinit var model: PlaylistSharesModel

    private val me = uid(1)
    private val mix = uid(3)

    @Before
    fun setUp() = runBlocking {
        synced = SyncedReplica.open { db ->
            db.account(1, "Avery")
            db.playlist(3, "Mix")
        }
        model = synced.playlists().shares(mix)
    }

    @After fun tearDown() = runBlocking { synced.remove() }

    private fun household(id: Int, name: String, profiles: Int = 2) =
        """{"id":"${uid(id)}","name":"$name","profiles":$profiles}"""

    /** The optional fields, left out when null. */
    private fun extra(householdId: Int?, color: String?) =
        listOfNotNull(
                householdId?.let { ""","householdId":"${uid(it)}"""" },
                color?.let { ""","color":"$it"""" },
            )
            .joinToString("")

    private fun candidate(
        id: Int,
        name: String,
        household: String,
        kind: String = "adult",
        householdId: Int? = 1,
        color: String? = null,
    ) =
        """{"profileId":"${uid(id)}","name":"$name","kind":"$kind","householdName":"$household"""" +
            """${extra(householdId, color)}}"""

    private fun answer(
        households: List<String> = listOf(household(1, "Home")),
        candidates: List<String> = emptyList(),
    ) {
        val server = synced.server
        server.on(
            "GET /profiles/$me/share-households",
            body = """{"items":[${households.joinToString(",")}]}""",
        )
        server.on(
            "GET /profiles/$me/share-candidates",
            body = Json.page(*candidates.toTypedArray()),
        )
    }

    /** Ana's write share, and Ola's, a kid of Cabin, for read; Cabin's own share is for write. */
    private suspend fun shared() =
        synced.replica.write { db ->
            // First, so the rows that follow are written through views that show them.
            db.visible(1, 4, 9)
            db.execute(
                "INSERT INTO household(id, name, created_at) VALUES (?, 'Cabin', 0)",
                idBytes(2),
            )
            db.householdShare(3, 2, "write")
            db.card(4, "Ana")
            db.card(9, "Ola", household = 2)
            db.execute(
                "UPDATE account_card SET kind = 'kid', color = '#2E6B5B' WHERE id = ?",
                idBytes(9),
            )
            db.share(3, 4, "write")
            db.share(3, 9, "read")
        }

    private fun profile(id: Int) = model.profiles.single { it.profileId == uid(id) }

    @Test
    fun namesTheHouseholdByIdOnlyWhenTheOwnerIsInSeveral() = runBlocking {
        shared()
        answer(
            households = listOf(household(1, "Home", 4), household(2, "Cabin", 1)),
            candidates =
                listOf(
                    candidate(4, "Ana", "Home", color = "#6B3A2E"),
                    candidate(5, "Max", "Cabin", "kid", householdId = 2),
                    candidate(6, "Zed", "Home", householdId = 7),
                ),
        )
        assertTrue(model.load())
        assertEquals(listOf("Home", "Cabin"), model.households.map { it.name })
        assertEquals(listOf(null, PlaylistShareAccess.write), model.households.map(model::access))
        assertEquals(listOf(4, 5, 6, 9).map(::uid), model.profiles.map { it.profileId })
        assertEquals(
            listOf("Home", "Cabin · Kid", "", "Cabin · Kid"),
            model.profiles.map { it.subtitle },
        )
        assertEquals(
            listOf(PlaylistShareAccess.write, null, null, PlaylistShareAccess.read),
            model.profiles.map { it.access },
        )
        assertEquals(listOf("#6B3A2E", null, null, "#2E6B5B"), model.profiles.map { it.color })
        assertEquals(listOf(null, PlaylistShareAccess.read), profile(5).choices)
        assertEquals(
            listOf(null, PlaylistShareAccess.read, PlaylistShareAccess.write),
            profile(4).choices,
        )
    }

    @Test
    fun theSharesShowFromTheReplicaThoughTheServerCannotSayWhoElse() = runBlocking {
        shared()

        assertFalse(model.load())

        assertEquals(
            listOf(PlaylistShareAccess.write, PlaylistShareAccess.read),
            model.profiles.map { it.access },
        )
        assertEquals(listOf("", "Kid"), model.profiles.map { it.subtitle })
        assertEquals(
            listOf("GET /profiles/$me/share-households"),
            synced.server.calls.map { it.route }.distinct(),
        )
    }

    @Test
    fun noShareShowsWithWhomTheProfileCannotSeeOrWhoseAccountIsGone() = runBlocking {
        shared()
        synced.replica.write { db ->
            db.execute(
                "INSERT INTO household(id, name, created_at) VALUES (?, 'Elsewhere', 0)",
                idBytes(5),
            )
            db.householdShare(3, 5, "read")
            db.card(6, "Unseen", household = 5)
            db.share(3, 6, "read")
            db.visible(1, 7)
            db.share(3, 7, "read")
        }
        answer(households = listOf(household(2, "Cabin"), household(5, "Elsewhere")))
        model.load()
        assertEquals(listOf(4, 9).map(::uid), model.profiles.map { it.profileId })
        assertEquals(
            "no one the profile sees is in Elsewhere",
            listOf(PlaylistShareAccess.write, null),
            model.households.map(model::access),
        )
    }

    @Test
    fun aProfileShowsThePictureTheServerGivesIt() = runBlocking {
        val ana = candidate(4, "Ana", "Home").dropLast(1) + ""","avatarUrl":"/a/4"}"""
        answer(candidates = listOf(ana, candidate(5, "Max", "Home", "kid")))
        model.load()
        assertEquals(listOf("/a/4", null), model.profiles.map { it.avatarUrl })
    }

    @Test
    fun oneHouseholdGoesUnnamed() = runBlocking {
        answer(candidates = listOf(candidate(4, "Ana", "Home"), candidate(5, "Max", "Home", "kid")))
        model.load()
        assertEquals(listOf("", "Kid"), model.profiles.map { it.subtitle })
    }

    private suspend fun local(table: String, column: String, whom: Int) =
        synced.read(
            "SELECT access FROM $table WHERE playlist_id = ${sqlId(3)} AND $column = ${sqlId(whom)}",
        ) {
            it.getText(0)
        }

    @Test
    fun aHouseholdIsSharedChangedAndUnsharedEachQueuedAndShownAtOnce() = runBlocking {
        answer()
        model.load()
        val home = model.households.single()
        val loaded = synced.server.calls.size

        assertTrue(model.set(home, PlaylistShareAccess.read))
        assertEquals(PlaylistShareAccess.read, model.access(home))
        assertEquals(uid(1), synced.lastBody()?.get("householdId")?.jsonPrimitive?.content)
        assertEquals("read", synced.lastBody()?.get("access")?.jsonPrimitive?.content)
        assertEquals(listOf("playlist_household_share $mix ${uid(1)}"), synced.lastTouched())
        assertEquals(listOf("read"), local("playlist_household_share", "household_id", 1))
        assertTrue(model.set(home, PlaylistShareAccess.write))
        assertEquals(PlaylistShareAccess.write, model.access(home))
        assertEquals("write", synced.lastBody()?.get("access")?.jsonPrimitive?.content)
        assertTrue(model.set(home, null))
        assertNull(model.access(home))
        assertEquals(emptyList<String>(), local("playlist_household_share", "household_id", 1))

        val path = "/profiles/$me/playlists/$mix/household-shares"
        assertEquals(
            listOf(
                "createPlaylistHouseholdShare POST $path",
                "replacePlaylistHouseholdShare PUT $path/${uid(1)}",
                "deletePlaylistHouseholdShare DELETE $path/${uid(1)}",
            ),
            synced.queued(),
        )
        assertEquals("nothing goes until the queue flushes", loaded, synced.server.calls.size)
        assertNull(model.error)
    }

    @Test
    fun aProfileIsSharedChangedAndUnsharedAndAKidOnlyViews() = runBlocking {
        // A candidate is someone the profile sees.
        synced.replica.write { db -> db.visible(1, 4, 5) }
        answer(
            candidates =
                listOf(
                    candidate(4, "Ana", "Home", color = "#6B3A2E"),
                    candidate(5, "Max", "Home", "kid"),
                ),
        )
        model.load()
        val loaded = synced.server.calls.size

        assertTrue(model.set(profile(5), PlaylistShareAccess.write))
        assertEquals(uid(5), synced.lastBody()?.get("profileId")?.jsonPrimitive?.content)
        assertEquals("read", synced.lastBody()?.get("access")?.jsonPrimitive?.content)
        assertEquals(PlaylistShareAccess.read, profile(5).access)

        assertTrue(model.set(profile(4), PlaylistShareAccess.read))
        assertEquals(listOf("playlist_share $mix ${uid(4)}"), synced.lastTouched())
        assertEquals(listOf("read"), local("playlist_share", "account_id", 4))
        assertEquals("#6B3A2E", profile(4).color)
        assertTrue(model.set(profile(4), PlaylistShareAccess.write))
        assertEquals(PlaylistShareAccess.write, profile(4).access)
        assertEquals("write", synced.lastBody()?.get("access")?.jsonPrimitive?.content)

        assertTrue(model.set(profile(5), null))
        assertNull(profile(5).access)
        assertEquals(
            "still a candidate",
            listOf(4, 5).map(::uid),
            model.profiles.map { it.profileId },
        )

        val path = "/profiles/$me/playlists/$mix/shares"
        assertEquals(
            listOf(
                "createPlaylistShare POST $path",
                "createPlaylistShare POST $path",
                "replacePlaylistShare PUT $path/${uid(4)}",
                "deletePlaylistShare DELETE $path/${uid(5)}",
            ),
            synced.queued(),
        )
        assertEquals("nothing goes until the queue flushes", loaded, synced.server.calls.size)
        assertNull(model.error)
    }
}
