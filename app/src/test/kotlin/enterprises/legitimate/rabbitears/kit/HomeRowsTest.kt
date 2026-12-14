package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.HomeRowSetting
import enterprises.legitimate.rabbitears.api.models.HomeRowSetting.Kind
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A profile's Home rows after Continue watching, from the replica, and its edits, queued. */
class HomeRowsTest {
    private val synced = runBlocking {
        SyncedReplica.open { db ->
            db.account(1, "Avery")
            db.account(2, "Robin", kind = "kid")
        }
    }

    @After fun tearDown() = runBlocking { synced.remove() }

    private fun model(profile: Int = 1) = HomeRowsModel(synced.replica, synced.queue, uid(profile))

    private val defaults =
        listOf(Kind.next_up, Kind.on_now, Kind.occasion, Kind.recently_added, Kind.new_videos)

    @Test
    fun aProfileThatSetNothingHasEveryRowOnInHomesOrder() = runBlocking {
        val model = model()
        model.load()
        assertEquals(defaults.map { HomeRowSetting(it, true) }, model.rows)
    }

    @Test
    fun anEditIsKeptInTheReplicaAtOnceAndQueuedWholeForTheProfile() = runBlocking {
        val model = model(2)
        model.load()
        model.toggle(Kind.on_now)
        model.arrange(model.rows.takeLast(1) + model.rows.dropLast(1))
        model.save()
        val expected =
            listOf(
                HomeRowSetting(Kind.new_videos, true),
                HomeRowSetting(Kind.next_up, true),
                HomeRowSetting(Kind.on_now, false),
                HomeRowSetting(Kind.occasion, true),
                HomeRowSetting(Kind.recently_added, true),
            )
        assertEquals(expected, model.rows)
        val again = model(2)
        again.load()
        assertEquals(expected, again.rows)
        assertEquals(defaults.map { HomeRowSetting(it, true) }, model(1).also { it.load() }.rows)

        assertEquals(
            List(2) { "setProfilePreferences PUT /profiles/${uid(2)}/preferences" },
            synced.queued(),
        )
        val sent = synced.lastBody()!!["homeRows"]!!.jsonArray
        assertEquals(
            expected.map { it.kind.value },
            sent.map { it.jsonObject["kind"]!!.jsonPrimitive.content },
        )
        assertTrue(
            "nothing else of the profile's is set",
            synced.lastBody()!!.filterKeys { it != "homeRows" }.values.all { it is JsonNull },
        )
    }

    /**
     * A server that has a Home row this build lacks: its view lists the row, which no kind names.
     */
    private suspend fun newServerRow() =
        synced.replica.write { db ->
            db.execute("DROP VIEW profile_home_row")
            db.execute(
                "CREATE VIEW profile_home_row AS SELECT a.id AS account_id, k.kind, k.rank AS position, " +
                    "1 AS enabled FROM private_account a CROSS JOIN (SELECT 'next_up' AS kind, 0 AS rank " +
                    "UNION ALL SELECT 'hologram', 1) k",
            )
        }

    @Test
    fun aRowOfAKindThisBuildLacksIsReadAsUnknownNotAsACrash() = runBlocking {
        newServerRow()
        val model = model()
        model.load()
        assertEquals(
            listOf(
                HomeRowSetting(Kind.next_up, true),
                HomeRowSetting(Kind.unknown_default_open_api, true),
            ),
            model.rows,
        )
        assertEquals("", HomeRows.name(Kind.unknown_default_open_api))
    }

    @Test
    fun rowsHoldingAnUnknownOneAreNeverWrittenAndSayWhy() = runBlocking {
        newServerRow()
        val model = model()
        model.load()
        val loaded = model.rows
        model.toggle(Kind.next_up)
        assertEquals(HomeRowsModel.UNSUPPORTED, model.error)
        model.arrange(loaded.reversed())
        model.save()
        assertEquals("nothing changes", loaded, model.rows)
        assertEquals("nothing is queued", emptyList<String>(), synced.queued())
    }
}
