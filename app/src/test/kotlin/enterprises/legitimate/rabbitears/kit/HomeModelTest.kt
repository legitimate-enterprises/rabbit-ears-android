package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.HomeRowKind
import enterprises.legitimate.rabbitears.api.models.HomeRowSetting
import java.io.IOException
import java.time.LocalDate
import java.time.OffsetDateTime
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Home is the server's answer as last kept for the profile, drawn at once, with the replica's newer
 * watch states over it, and then the server's next answer. Avery (1) and Gary (2) are adults, Kit
 * (3) a kid.
 */
class HomeModelTest {
    private val fixture = ReplicaFixture()
    private val server = FakeServer()
    private val api = server.api()
    private val today = LocalDate.of(2026, 12, 24)

    @After fun tearDown() = runBlocking { fixture.remove() }

    private suspend fun household(): Replica = fixture.v1 { db ->
        db.account(1, "Avery")
        db.account(2, "Gary")
        db.account(3, "Kit", kind = "kid", movies = "PG")
        db.item(20, "movie", "Dune")
        db.item(21, "movie", "Flow")
        db.item(22, "movie", "Elf")
        db.music(60, "channel", "Shop", library = 4)
        db.music(70, "video", "Gears", parent = 60, library = 4)
    }

    private fun model(replica: Replica, profile: Int = 1, api: Api = this.api) =
        HomeModel(api, replica, uid(profile)) { today }

    private fun keep(replica: Replica, home: String, profile: Int = 1, base: String = api.base()) =
        replica.keep(home.toByteArray(), AppModel.keptHome(base, uid(profile)))

    private fun Api.base() = endpoint.base

    private fun answer(profile: Int, home: String) =
        server.on("GET /profiles/${uid(profile)}/home", body = home)

    /** Each row as its kind and its entries' ids. */
    private fun shown(model: HomeModel) =
        model.rows.map { row ->
            row.kind to row.propertyEntries.map { it.item?.id ?: it.video?.id ?: it.station?.id }
        }

    @Test
    fun theKeptAnswerShowsWithTheServerRefusingConnections() = runBlocking {
        fixture
            .v1 { db ->
                db.account(1, "Avery")
                db.item(20, "movie", "Dune")
                db.item(21, "movie", "Flow")
            }
            .close()
        fixture.keepMe(me)
        val base = "https://192.168.1.20"
        val kept = fixture.open()
        keep(
            kept,
            home(
                row("continue_watching", entry(20, watch(20, 1_000))),
                row("recently_added", entry(21), entry(20)),
            ),
            base = base,
        )
        kept.close()
        val store = MemoryCredentialStore()
        store.server = base
        store.token = "t1"
        server.before = { throw IOException("connection refused") }
        val app = AppModel(store, "Pixel 9", server.http, replicaDirectory = fixture.directory)
        app.restore()
        if (app.phase == AppModel.Phase.ChoosingProfile) app.choose(app.profiles.single())
        assertTrue(app.offline)

        val model = HomeModel(app.api!!, app.sync!!.replica, app.activeProfile!!.id) { today }
        model.load()

        assertEquals(
            listOf(
                HomeRowKind.continue_watching to listOf(uid(20)),
                HomeRowKind.recently_added to listOf(uid(21), uid(20)),
            ),
            shown(model),
        )
        assertEquals(1_000L, model.rows.first().propertyEntries.single().watchState?.positionMs)
        assertTrue(model.loaded)
        val asked = server.called("GET /profiles/${uid(1)}/home").single()
        assertEquals("the device's own day", "date=2026-12-24", asked.query)
    }

    /**
     * getHome's path is under the API's base, as the server serves it; its stations say whether
     * they are the profile's.
     */
    @Test
    fun homeIsAskedUnderTheApiBase() = runBlocking {
        val paths = mutableListOf<String>()
        server.respond = {
            paths += it.url.encodedPath
            null
        }
        val station =
            StationJson.station("\"${uid(30)}\"", StationJson.onAir("off_schedule"), mine = false)
        answer(1, home(row("on_now", """{"station":$station}""")))
        val model = model(household())
        model.load()
        assertEquals(listOf("/api/v2/profiles/${uid(1)}/home"), paths)
        val read = model.rows.single().propertyEntries.single().station!!
        assertEquals(false, read.mine)
    }

    @Test
    fun withNothingKeptAndNoServerHomeIsEmpty() = runBlocking {
        val model = model(household())
        server.before = { throw IOException("connection refused") }
        model.load()
        assertTrue(model.rows.isEmpty())
        assertTrue(model.loaded)
    }

    @Test
    fun theReplicasNewerWatchStateWinsAndAnEntryItNoLongerHasIsDropped() = runBlocking {
        val replica = household()
        // The replica's rows changed at 2026-01-01.
        replica.seed { db ->
            db.watch(20, 1, position = 5_000)
            db.watch(21, 1, position = 7_000)
            db.watch(70, 1, position = 3_000)
        }
        keep(
            replica,
            home(
                row(
                    "continue_watching",
                    entry(20, watch(20, 1_000, changed = "2025-06-01T00:00:00Z")),
                    entry(21, watch(21, 9_000, changed = "2026-06-01T00:00:00Z")),
                    entry(99, watch(99, 2_000)),
                    video(70, position = 500),
                ),
                row("recently_added", entry(99)),
                row("next_up", entry(22)),
            ),
        )
        server.before = { throw IOException("connection refused") }
        val model = model(replica)
        model.load()

        assertEquals(
            "gone from the replica, so gone from Home, and a row left empty with it",
            listOf(
                HomeRowKind.continue_watching to listOf(uid(20), uid(21), uid(70)),
                HomeRowKind.next_up to listOf(uid(22)),
            ),
            shown(model),
        )
        assertEquals(
            "the items and videos a watch change reloads it for at once",
            setOf(uid(20), uid(21), uid(70), uid(22)),
            model.shown,
        )
        val entries = model.rows.first().propertyEntries
        assertEquals("the replica's is newer", 5_000L, entries[0].watchState?.positionMs)
        assertEquals("the kept one is newer", 9_000L, entries[1].watchState?.positionMs)
        assertEquals(3_000L, entries[2].video?.positionMs)
        assertNull("none either way", model.rows[1].propertyEntries.single().watchState)
    }

    @Test
    fun aVideoTheReplicaHasNoWatchStateForKeepsTheServersAndAWatchStateOfNoneIsUnwatched() =
        runBlocking {
            val replica = household()
            keep(replica, home(row("continue_watching", video(70, position = 500))))
            server.before = { throw IOException("connection refused") }
            val model = model(replica)
            model.load()

            val video = model.rows.single().propertyEntries.single().video!!
            assertEquals(500L, video.positionMs)
            val none =
                video.copy(watched = true, lastPlayedAt = OffsetDateTime.now()).watching(null)
            assertEquals(
                listOf(false, 0L, null),
                listOf(none.watched, none.positionMs, none.lastPlayedAt),
            )
        }

    @Test
    fun aMarkMadeOfflineShowsOnTheNextLoad() = runBlocking {
        val replica = household()
        keep(replica, home(row("continue_watching", entry(20, watch(20, 1_000)))))
        server.before = { throw IOException("connection refused") }
        val model = model(replica)
        model.load()
        val queue = ActionQueue(replica, api, debounce = { awaitCancellation() })
        queue.putWatchState(true, item = uid(20), profileId = uid(1))
        model.load()
        assertEquals(true, model.rows.single().propertyEntries.single().watchState?.watched)
    }

    @Test
    fun aRowsEditMadeOfflineArrangesTheKeptRowsAtOnce() = runBlocking {
        val replica = household()
        keep(
            replica,
            home(
                row("continue_watching", entry(20, watch(20, 1_000))),
                row("next_up", entry(21)),
                row("occasion", entry(22)),
                row("occasion", entry(21)),
                row("recently_added", entry(20)),
            ),
        )
        server.before = { throw IOException("connection refused") }
        val queue = ActionQueue(replica, api, debounce = { awaitCancellation() })
        queue.setHomeRows(
            listOf(
                HomeRowSetting(HomeRowSetting.Kind.recently_added, true),
                HomeRowSetting(HomeRowSetting.Kind.occasion, true),
                HomeRowSetting(HomeRowSetting.Kind.next_up, false),
                HomeRowSetting(HomeRowSetting.Kind.on_now, true),
                HomeRowSetting(HomeRowSetting.Kind.new_videos, true),
            ),
            uid(1),
        )
        val model = model(replica)
        model.load()
        assertEquals(
            "Continue watching stays first; the occasions move together, in their order",
            listOf(
                HomeRowKind.continue_watching to listOf(uid(20)),
                HomeRowKind.recently_added to listOf(uid(20)),
                HomeRowKind.occasion to listOf(uid(22)),
                HomeRowKind.occasion to listOf(uid(21)),
            ),
            shown(model),
        )
    }

    @Test
    fun aFreshAnswerReplacesTheKeptOneAndIsKeptInItsPlace() = runBlocking {
        val replica = household()
        keep(replica, home(row("recently_added", entry(20))))
        answer(1, home(row("recently_added", entry(21), entry(22))))
        val model = model(replica)
        model.load()
        assertEquals(listOf(HomeRowKind.recently_added to listOf(uid(21), uid(22))), shown(model))

        server.before = { throw IOException("connection refused") }
        val next = model(replica)
        next.load()
        assertEquals(listOf(HomeRowKind.recently_added to listOf(uid(21), uid(22))), shown(next))
    }

    @Test
    fun aChangeOfWatchStatesAloneAsksForTheWatchRowsAloneAndPatchesThemIn() = runBlocking {
        val replica = household()
        answer(1, home(row("continue_watching", entry(20)), row("recently_added", entry(21))))
        val model = model(replica)
        model.refresh(HomeCause(watched = 0, rest = listOf("a")))
        assertNull(server.calls.last().query?.takeIf { "rows=" in it })

        answer(1, home(row("continue_watching", entry(22)), row("next_up", entry(20))))
        model.refresh(HomeCause(watched = 1, rest = listOf("a")))

        val query = server.calls.last().query.orEmpty()
        assertEquals(
            listOf("rows=continue_watching", "rows=next_up", "rows=on_now"),
            query.split('&').filter { it.startsWith("rows=") },
        )
        val patched =
            listOf(
                HomeRowKind.continue_watching to listOf(uid(22)),
                HomeRowKind.next_up to listOf(uid(20)),
                HomeRowKind.recently_added to listOf(uid(21)),
            )
        assertEquals(patched, shown(model))
        server.before = { throw IOException("connection refused") }
        val next = model(replica)
        next.load()
        assertEquals("the patched answer is kept", patched, shown(next))
    }

    @Test
    fun anyOtherChangeLoadsHomeWhole() = runBlocking {
        val replica = household()
        answer(1, home(row("recently_added", entry(21))))
        val model = model(replica)
        model.refresh(HomeCause(watched = 0, rest = listOf("a")))
        model.refresh(HomeCause(watched = 1, rest = listOf("b")))
        assertEquals(
            listOf(null, null),
            server.called("GET /profiles/${uid(1)}/home").map { call ->
                call.query?.split('&')?.firstOrNull { it.startsWith("rows=") }
            },
        )
    }

    @Test
    fun aFailedOrRefusedRequestKeepsTheKeptAnswer() = runBlocking {
        val replica = household()
        keep(replica, home(row("recently_added", entry(20))))
        val model = model(replica)
        for (status in listOf(500 to "internal", 403 to "forbidden")) {
            server.error("GET /profiles/${uid(1)}/home", status.first, status.second)
            model.load()
            assertEquals(
                "${status.first}",
                listOf(HomeRowKind.recently_added to listOf(uid(20))),
                shown(model),
            )
            assertTrue(model.loaded)
        }
    }

    @Test
    fun eachProfileDrawsOnlyItsOwnKeptAnswer() = runBlocking {
        val replica = household()
        keep(replica, home(row("recently_added", entry(20))), profile = 1)
        keep(replica, home(row("recently_added", entry(21))), profile = 2)
        server.before = { throw IOException("connection refused") }
        val gary = model(replica, profile = 2)
        gary.load()
        assertEquals(listOf(HomeRowKind.recently_added to listOf(uid(21))), shown(gary))

        server.before = {}
        answer(2, home(row("recently_added", entry(22))))
        gary.load()
        val avery = model(replica, profile = 1)
        server.before = { throw IOException("connection refused") }
        avery.load()
        assertEquals(listOf(HomeRowKind.recently_added to listOf(uid(20))), shown(avery))
    }

    @Test
    fun aKidNeverSeesAnAdultsKeptAnswer() = runBlocking {
        val replica = household()
        keep(replica, home(row("recently_added", entry(20), entry(21))), profile = 1)
        server.before = { throw IOException("connection refused") }
        val kit = model(replica, profile = 3)
        kit.load()
        assertTrue(kit.rows.isEmpty())

        server.before = {}
        answer(3, home(row("recently_added", entry(22))))
        kit.load()
        assertEquals(listOf(HomeRowKind.recently_added to listOf(uid(22))), shown(kit))
        assertTrue(
            "the adult's is left as it was",
            replica
                .kept(AppModel.keptHome(api.base(), uid(1)))!!
                .decodeToString()
                .contains(uid(21)),
        )
    }

    @Test
    fun signingOutDropsTheKeptAnswers() = runBlocking {
        fixture.v1 { db -> db.account(1, "Avery") }.close()
        fixture.keepMe(me)
        val base = "https://192.168.1.20"
        val kept = fixture.open()
        keep(kept, home(row("recently_added", entry(20))), base = base)
        kept.close()
        val store = MemoryCredentialStore()
        store.server = base
        store.token = "t1"
        server.before = { throw IOException("connection refused") }
        val app = AppModel(store, "Pixel 9", server.http, replicaDirectory = fixture.directory)
        app.restore()
        app.signOut()
        assertNull(Replica(fixture.directory).kept(AppModel.keptHome(base, uid(1))))
    }

    /** Avery's Me as the last launch kept it, with the replica's ids. */
    private val me =
        Json.me(1, Json.account("\"1\"", "Avery"))
            .replace("\"1\"", "\"${uid(1)}\"")
            .replace("\"activeProfileId\":1", "\"activeProfileId\":\"${uid(1)}\"")

    private fun home(vararg rows: String) = """{"rows":[${rows.joinToString(",")}]}"""

    private fun row(kind: String, vararg entries: String) =
        """{"kind":"$kind","entries":[${entries.joinToString(",")}]}"""

    private fun entry(item: Int, watch: String? = null) =
        """{"item":${Json.item("\"${uid(item)}\"", "movie", "Item $item")}""" +
            (watch?.let { ""","watchState":$it""" } ?: "") +
            "}"

    private fun watch(item: Int, position: Long, changed: String = Json.T) =
        """{"itemId":"${uid(item)}","positionMs":$position,"watched":false,"playCount":0,""" +
            """"changedAt":"$changed","lastPlayedAt":"$changed"}"""

    private fun video(id: Int, position: Long) =
        """{"video":{"id":"${uid(id)}","libraryId":"${uid(4)}","channelId":"${uid(60)}",""" +
            """"channelTitle":"Shop","title":"Gears","watched":false,"positionMs":$position,""" +
            """"addedAt":"${Json.T}"}}"""
}
