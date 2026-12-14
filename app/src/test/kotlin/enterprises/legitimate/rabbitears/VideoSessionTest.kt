package enterprises.legitimate.rabbitears

import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoSessionTest {
    private val done = mutableListOf<String>()
    private val reached = mutableListOf<String>()

    /** The output's player: records every call, so a command that bypasses the screen shows. */
    private val output =
        Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) {
            _,
            method,
            _ ->
            reached += method.name
            when (method.returnType) {
                Player.Commands::class.java -> Player.Commands.EMPTY
                MediaMetadata::class.java -> MediaMetadata.EMPTY
                java.lang.Boolean.TYPE -> false
                java.lang.Long.TYPE -> 0L
                Integer.TYPE -> 0
                else -> null
            }
        } as Player

    private fun title(next: Boolean = true) =
        VideoControls(
            "Alien",
            "S1, E2",
            stop = { done += "stop" },
            setPlaying = { done += "playing $it" },
            seekTo = { done += "seek $it" },
            skip = { done += "skip $it" },
            forwardMs = 30_000,
            backMs = 5_000,
            next = if (next) ({ done += "next" }) else null,
        )

    private val station = VideoControls.station("Saturday Morning") { done += "stop" }

    private val controls =
        listOf(
            Player.COMMAND_PLAY_PAUSE,
            Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
            Player.COMMAND_SEEK_FORWARD,
            Player.COMMAND_SEEK_BACK,
            Player.COMMAND_SEEK_TO_NEXT,
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
        )

    @Test
    fun aTitleOffersEveryControlAndNextOnlyWhenSomethingFollows() {
        val player = VideoSessionPlayer(output) { title() }
        assertTrue(controls.all(player::isCommandAvailable))
        assertTrue(player.isCommandAvailable(Player.COMMAND_STOP))
        assertTrue(player.isCommandAvailable(Player.COMMAND_GET_METADATA))

        val last = VideoSessionPlayer(output) { title(next = false) }
        assertFalse(last.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT))
        assertFalse(last.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM))
        assertTrue(last.isCommandAvailable(Player.COMMAND_SEEK_FORWARD))
    }

    @Test
    fun noTitleOffersPreviousOrChangesTheQueueOrSpeed() {
        val player = VideoSessionPlayer(output) { title() }
        listOf(
                Player.COMMAND_SEEK_TO_PREVIOUS,
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
                Player.COMMAND_SEEK_TO_MEDIA_ITEM,
                Player.COMMAND_SET_MEDIA_ITEM,
                Player.COMMAND_CHANGE_MEDIA_ITEMS,
                Player.COMMAND_PREPARE,
                Player.COMMAND_SET_SPEED_AND_PITCH,
            )
            .forEach { assertFalse("$it", player.isCommandAvailable(it)) }
    }

    @Test
    fun aStationOffersStopAlone() {
        val player = VideoSessionPlayer(output) { station }
        assertTrue(player.isCommandAvailable(Player.COMMAND_STOP))
        controls.forEach { assertFalse("$it", player.isCommandAvailable(it)) }
    }

    @Test
    fun eachCommandGoesToTheScreenNeverStraightToTheOutput() {
        val player = VideoSessionPlayer(output) { title() }
        player.play()
        player.pause()
        player.playWhenReady = true
        player.seekTo(42_000)
        player.seekForward()
        player.seekBack()
        player.seekToNext()
        player.seekToNextMediaItem()
        player.stop()
        assertEquals(
            listOf(
                "playing true",
                "playing false",
                "playing true",
                "seek 42000",
                "skip 30000",
                "skip -5000",
                "next",
                "next",
                "stop",
            ),
            done,
        )
        assertEquals(emptyList<String>(), reached)
    }

    @Test
    fun theSystemIsToldTheProfilesSkipLengths() {
        val player = VideoSessionPlayer(output) { title() }
        assertEquals(30_000L, player.seekForwardIncrement)
        assertEquals(5_000L, player.seekBackIncrement)
    }

    @Test
    fun aStationIgnoresWhatItDoesNotOffer() {
        val player = VideoSessionPlayer(output) { station }
        player.play()
        player.pause()
        player.seekTo(42_000)
        player.seekForward()
        player.seekBack()
        player.seekToNext()
        player.stop()
        assertEquals(listOf("stop"), done)
        assertEquals(emptyList<String>(), reached)
    }

    @Test
    fun theSystemShowsWhatPlays() {
        val metadata = VideoSessionPlayer(output) { title() }.mediaMetadata
        assertEquals("Alien", metadata.title)
        assertEquals("S1, E2", metadata.subtitle)
        assertEquals(
            "Saturday Morning",
            VideoSessionPlayer(output) { station }.mediaMetadata.title,
        )
    }

    @Test
    fun theScreensLatestControlsAreTheOnesUsed() {
        var current = title()
        val player = VideoSessionPlayer(output) { current }
        current = station
        player.pause()
        assertFalse(player.isCommandAvailable(Player.COMMAND_PLAY_PAUSE))
        assertEquals(emptyList<String>(), done)
    }
}
