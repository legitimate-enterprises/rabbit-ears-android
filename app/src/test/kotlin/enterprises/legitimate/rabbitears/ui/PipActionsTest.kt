package enterprises.legitimate.rabbitears.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class PipActionsTest {
    @Test
    fun aMovieOffersPlayPauseAlone() {
        assertEquals(
            listOf(PipAction.PlayPause),
            pipActions(station = false, synced = false, hasNext = false),
        )
    }

    @Test
    fun anEpisodeWithAnotherAfterItAlsoOffersNext() {
        assertEquals(
            listOf(PipAction.PlayPause, PipAction.Next),
            pipActions(station = false, synced = false, hasNext = true),
        )
    }

    @Test
    fun aWatchTogetherNeverOffersNextWhateverFollows() {
        assertEquals(
            listOf(PipAction.PlayPause),
            pipActions(station = false, synced = true, hasNext = true),
        )
    }

    @Test
    fun aStationAtItsLivePositionOffersNothing() {
        listOf(false, true).forEach { next ->
            listOf(false, true).forEach { synced ->
                assertEquals(
                    emptyList<PipAction>(),
                    pipActions(station = true, synced = synced, hasNext = next),
                )
            }
        }
    }

    @Test
    fun nextIsOfferedOnlyToASoloTitleWithSomethingAfterIt() {
        for (station in listOf(false, true)) for (synced in listOf(false, true)) for (next in
            listOf(false, true)) {
            val offered = PipAction.Next in pipActions(station, synced, next)
            assertEquals("$station $synced $next", !station && !synced && next, offered)
        }
        assertFalse(PipAction.Next in pipActions(station = false, synced = true, hasNext = true))
    }
}
