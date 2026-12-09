package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.Audience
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
    fun selectIsOfferedOnlyWhileNotSelectingAndMusicOnlyToAdults() {
        val selection = Selection()
        assertTrue(selection.offers(SelectKind.Movie, adult = true))
        assertTrue(selection.offers(SelectKind.Video, adult = false))
        assertTrue(selection.offers(SelectKind.Album, adult = true))
        assertFalse(selection.offers(SelectKind.Song, adult = false))
        assertFalse(selection.offers(null, adult = true))
        selection.begin()
        assertFalse(selection.offers(SelectKind.Movie, adult = true))
        selection.end()
        assertTrue(selection.offers(SelectKind.Movie, adult = true))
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

    /** The queued body of the one [operation] waiting. */
    private suspend fun queued(replica: Replica, operation: String) = replica.read { db ->
        db.rows("SELECT body FROM queue.action WHERE operation_id = ?", operation) {
                it.getBlob(0).decodeToString()
            }
            .single()
    }

    @Test
    fun markingASelectionIsOneActionAndMarksAShowsEpisodes() = runBlocking {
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

        model.setAudience(picked, Audience.everyone)
        val marked = queued(model.replica, "setAudiences")
        assertTrue(
            marked,
            marked.contains(""""itemIds":["${uid(10)}","${uid(1)}"]""") &&
                marked.contains(""""audience":"everyone""""),
        )
        assertEquals(Audience.everyone, model.catalog.item(uid(10))?.audience)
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

    /** Marking is queued, a channel as each of its videos; an audience is one queued action. */
    @Test
    fun youTubeSelectionsMarkThroughTheQueueAndSetTheAudienceInOneAction() = runBlocking {
        val replica = fixture.v1 { db ->
            db.account(1, "Avery")
            db.library(4, "youtube")
            db.channel(60, "Workbench Weekly")
            db.video(70, "Lathes", channel = 60)
            db.video(71, "Mills", channel = 60)
            db.channel(61, "Clockwork Corner")
            db.video(72, "Gears", channel = 61)
        }
        val model =
            YouTubeModel(
                server.api(),
                replica,
                ActionQueue(replica, server.api(), debounce = { awaitCancellation() }),
                uid(1),
            )
        assertTrue(model.setWatched(listOf(uid(60), uid(72)), true))
        assertTrue(model.setAudience(listOf(uid(60)), Audience.kids))
        assertTrue(server.called("PUT /profiles/${uid(1)}/watch-state/batch").isEmpty())
        val body = queued(replica, "putWatchStates")
        assertTrue(body, body.contains("""["${uid(70)}","${uid(71)}","${uid(72)}"]"""))
        val marked = queued(replica, "setAudiences")
        assertTrue(
            marked,
            marked.contains(""""itemIds":["${uid(60)}"]""") && marked.contains(""""kids""""),
        )
        assertTrue(server.calls.isEmpty())
    }
}
