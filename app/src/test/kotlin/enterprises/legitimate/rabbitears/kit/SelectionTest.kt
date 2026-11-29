package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.PlaylistKind
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SelectionTest {
    private val server = FakeServer()
    private val fixture = ReplicaFixture()

    @After fun tearDown() = runBlocking { fixture.remove() }

    @Test
    fun aTapTogglesInPickOrderAndDoneClears() {
        val selection = Selection()
        selection.begin("3")
        selection.toggle("1")
        selection.toggle("2")
        selection.toggle("3")
        assertTrue(selection.active)
        assertEquals(listOf("1", "2"), selection.picked)
        selection.end()
        assertFalse(selection.active)
        assertEquals(emptyList<String>(), selection.picked)
    }

    @Test
    fun selectAllPicksTheShownSetKeepingEarlierPicksFirstAndDeselectAllEmptiesIt() {
        val selection = Selection()
        selection.begin("3")
        selection.toggle("9")
        val shown = listOf("1", "2", "3", "4")
        assertFalse(selection.allPicked(shown))
        selection.selectAll(shown)
        assertEquals(listOf("3", "1", "2", "4"), selection.picked)
        assertTrue(selection.allPicked(shown))

        selection.deselectAll()
        assertTrue(selection.active)
        assertEquals(emptyList<String>(), selection.picked)
        assertFalse(selection.allPicked(shown))
        assertFalse(selection.allPicked(emptyList()))
    }

    @Test
    fun nothingFromYouTubeGoesInAPlaylistAndMusicIsNeverWatched() {
        assertNull(SelectKind.Channel.playlistKind)
        assertNull(SelectKind.Video.playlistKind)
        assertEquals(PlaylistKind.tv, SelectKind.Show.playlistKind)
        assertEquals(PlaylistKind.music, SelectKind.Song.playlistKind)
        assertFalse(SelectKind.Album.watches)
        assertFalse(SelectKind.Video.kidsContent)
    }

    /** Dune (1) and Severance (10) with its one episode (101), browsed by adult uid(1). */
    private suspend fun catalog(): CatalogModel {
        val replica = fixture.v1 { db ->
            db.account(1, "Avery")
            db.item(1, "movie", "Dune")
            db.item(10, "show", "Severance")
            db.item(11, "season", "Season 1", parent = 10, season = 1)
            db.item(101, "episode", "Good News", parent = 11, season = 1, episode = 1)
        }
        val queue = ActionQueue(replica, server.api(), debounce = { awaitCancellation() })
        return CatalogModel(server.api(), replica, queue, uid(1)).also { it.load() }
    }

    @Test
    fun markingASelectionIsOneActionAndMarksAShowsEpisodes() = runBlocking {
        server.on("PUT /items/kids-content/batch", 204)
        val model = catalog()
        val picked = listOf(model.catalog.item(uid(10))!!, model.catalog.item(uid(1))!!)
        model.setWatched(true, picked)
        val queued =
            model.replica.read { db ->
                db.rows("SELECT operation_id FROM queue.action") { it.getText(0) }
            }
        assertEquals(listOf("putWatchStates"), queued)
        assertTrue(model.catalog.isWatched(uid(101)))
        assertTrue(model.catalog.isWatched(uid(1)))

        model.setKidsContent(picked, false)
        val kids = server.called("PUT /items/kids-content/batch").single().body
        assertTrue(
            kids,
            kids.contains(""""itemIds":["${uid(10)}","${uid(1)}"]""") &&
                kids.contains(""""kidsContent":false"""),
        )
        assertEquals(false, model.catalog.item(uid(10))?.kidsContentOverride)
        assertNull(model.error)
    }

    @Test
    fun aMarkOfATitleTheProfileCannotSeeChangesNothing() = runBlocking {
        val model = catalog()
        val gone = model.catalog.item(uid(1))!!.copy(id = uid(2))
        model.setWatched(true, listOf(gone))
        assertNotNull(model.error)
        assertFalse(model.catalog.isWatched(uid(2)))
        assertTrue(
            model.replica.read { db -> db.rows("SELECT 1 FROM queue.action") {} }.isEmpty(),
        )
    }

    @Test
    fun addingASelectionToAPlaylistIsOneRequest() = runBlocking {
        server.on("POST /profiles/1/playlists/9/entries/batch", 204)
        server.on(
            "GET /profiles/1/playlists/9",
            body =
                """{"id":"9","profileId":"1","name":"Mix","kind":"music","access":"owner",""" +
                    """"itemCount":2,"durationMs":0,""" +
                    """"createdAt":"2026-01-01T00:00:00Z","modifiedAt":"2026-01-01T00:00:00Z"}""",
        )
        val model = PlaylistsModel(server.api(), profileId = "1")
        assertTrue(model.add(listOf("101", "100"), "9"))
        val body = server.called("POST /profiles/1/playlists/9/entries/batch").single().body
        assertTrue(
            body,
            body.contains(""""itemId":"101"""") && body.indexOf("101") < body.indexOf("100"),
        )
    }

    @Test
    fun youTubeSelectionsMarkAndSetForKidsInOneRequestEach() = runBlocking {
        server.on("PUT /profiles/1/watch-state/batch", 204)
        server.on("PUT /items/kids-content/batch", 204)
        val model = YouTubeModel(server.api(), profileId = "1")
        assertTrue(model.setWatched(listOf("60", "61"), false))
        assertTrue(model.setForKids(listOf("60"), true))
        assertTrue(
            server
                .called("PUT /profiles/1/watch-state/batch")
                .single()
                .body
                .contains("""["60","61"]"""),
        )
        assertTrue(server.called("PUT /items/kids-content/batch").single().body.contains("true"))
    }
}
