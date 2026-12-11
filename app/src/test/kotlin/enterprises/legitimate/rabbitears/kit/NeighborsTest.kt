package enterprises.legitimate.rabbitears.kit

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NeighborsTest {
    private val fixture = ReplicaFixture()
    private val server = FakeServer()

    @After fun tearDown() = runBlocking { fixture.remove() }

    @Test
    fun nextComesBeforePreviousAndAMissingSideHasNoSection() {
        assertEquals(
            listOf("Next episode" to 3, "Previous episode" to 1),
            neighborSections("episode", previous = 1, next = 3),
        )
        assertEquals(listOf("Previous film" to 1), neighborSections("film", 1, null))
        assertEquals(listOf("Next video" to 3), neighborSections("video", null, 3))
        assertEquals(emptyList<Pair<String, Int>>(), neighborSections<Int>("video", null, null))
    }

    @Test
    fun aVideosNeighborsAreTheOnesPublishedAroundItOnItsChannel() = runBlocking {
        val replica = fixture.v1 { db ->
            db.account(1, "Avery")
            db.library(4, "youtube")
            db.channel(50, "Shop")
            db.channel(51, "Other")
            db.video(42, "Newest", 50, published = "2026-01-03T00:00:00Z")
            db.video(40, "Oldest", 50, published = "2026-01-01T00:00:00Z")
            db.video(41, "Middle", 50, published = "2026-01-02T00:00:00Z")
            db.video(60, "Elsewhere", 51, published = "2026-01-02T12:00:00Z")
        }
        val model =
            YouTubeModel(
                server.api(),
                replica,
                ActionQueue(replica, server.api(), debounce = { awaitCancellation() }),
                uid(1),
            )
        val (previous, next) = model.neighbors(uid(41))
        assertEquals(uid(40), previous?.id)
        assertEquals(uid(42), next?.id)
        val (before, after) = model.neighbors(uid(42))
        assertEquals(uid(41), before?.id)
        assertNull("another channel's video does not follow", after)
    }
}
