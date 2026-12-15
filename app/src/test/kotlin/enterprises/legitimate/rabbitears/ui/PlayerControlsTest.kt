package enterprises.legitimate.rabbitears.ui

import androidx.media3.common.Player
import enterprises.legitimate.rabbitears.VideoSessionPlayer
import enterprises.legitimate.rabbitears.kit.FakeServer
import enterprises.legitimate.rabbitears.kit.Json
import enterprises.legitimate.rabbitears.kit.WatchTogetherModel
import enterprises.legitimate.rabbitears.kit.WatchTogetherTest
import java.lang.reflect.Proxy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the session's media keys do during a Watch together, against what the screen does. */
class PlayerControlsTest {
    private val server = FakeServer()
    private val output = WatchTogetherTest.Output()
    private val model = WatchTogetherModel(server.api(), "2", "101") { 1_000_000L }
    private val states = { server.called("PUT /watch-together/5/state").map { it.body } }

    private fun together(playing: Boolean, hold: Boolean = false) =
        """{"id":"5","itemId":"101","kind":"movie","title":"Dune","status":"joined",""" +
            """"started":true,"members":[${WatchTogetherTest.member("2", "Mary", here = true)}],""" +
            """"joinBy":"${Json.T}","joinMsLeft":0,"playing":$playing,"positionMs":30000,""" +
            """"version":1,"serverTime":"${Json.T}","openedAt":"${Json.T}",""" +
            """"serverTimeMs":1000000,"effectiveAtMs":1000000,"effectivePositionMs":30000""" +
            (if (hold) ""","hold":{"id":"h1","positionMs":30000,"devices":[]}""" else "") +
            "}"

    private suspend fun joined(playing: Boolean = true, hold: Boolean = false) {
        server.on("POST /watch-together", 201, together(playing, hold))
        server.on("PUT /watch-together/5/state", body = together(playing, hold))
        model.open()
    }

    private suspend fun CoroutineScope.settle(block: PlayerCommands.() -> Unit) {
        PlayerCommands(output, { model }, this) {}.block()
        coroutineContext[Job]!!.children.forEach { it.join() }
    }

    private val noPlayer =
        Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) {
            _,
            method,
            _ ->
            when (method.returnType) {
                Player.Commands::class.java -> Player.Commands.EMPTY
                java.lang.Boolean.TYPE -> false
                java.lang.Long.TYPE -> 0L
                Integer.TYPE -> 0
                else -> null
            }
        } as Player

    private fun commands(synced: Boolean, done: MutableList<String>) =
        VideoSessionPlayer(noPlayer) {
            sessionControls(
                "Dune",
                null,
                synced,
                stop = { done += "stop" },
                setPlaying = { done += "playing $it" },
                seek = { done += "seek $it" },
                skip = { done += "skip $it" },
                forwardMs = 30_000,
                backMs = 5_000,
                next = { done += "next" },
            )
        }

    @Test
    fun aKeyNeverOffersNextInAWatchTogetherButKeepsEveryOtherCommand() {
        val done = mutableListOf<String>()
        val synced = commands(synced = true, done)
        assertFalse(synced.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT))
        assertFalse(synced.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM))
        synced.seekToNext()
        synced.seekToNextMediaItem()
        assertEquals(emptyList<String>(), done)
        listOf(
                Player.COMMAND_PLAY_PAUSE,
                Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                Player.COMMAND_SEEK_FORWARD,
                Player.COMMAND_SEEK_BACK,
                Player.COMMAND_STOP,
            )
            .forEach { assertTrue("$it", synced.isCommandAvailable(it)) }

        val alone = commands(synced = false, done)
        assertTrue(alone.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT))
        alone.seekToNext()
        assertEquals(listOf("next"), done)
    }

    @Test
    fun aPlayKeyInAWatchTogetherPlaysForEveryoneNeverOnlyHere() = runBlocking {
        joined(playing = false)
        settle { setPlaying(true) }
        assertEquals(listOf("""{"playing":true,"positionMs":30000}"""), states())
        assertTrue(output.isPaused)
    }

    @Test
    fun aPauseKeyInAWatchTogetherPausesForEveryone() = runBlocking {
        joined()
        settle { setPlaying(false) }
        assertEquals(listOf("""{"playing":false,"positionMs":30000}"""), states())
    }

    @Test
    fun aPlayKeyWhileHeldIsAPauseWhichCancelsTheStart() = runBlocking {
        joined(playing = false, hold = true)
        settle { setPlaying(true) }
        assertEquals(listOf("""{"playing":false,"positionMs":30000}"""), states())
    }

    @Test
    fun aSeekOrSkipKeyInAWatchTogetherSeeksForEveryoneNeverOnlyHere() = runBlocking {
        joined()
        output.positionMs = 50_000
        settle {
            seek(42_000)
            skip(30_000)
            skip(-60_000)
        }
        // Each is its own request, so they arrive in no fixed order.
        assertEquals(
            listOf(0L, 42_000L, 80_000L).map { """{"playing":true,"positionMs":$it}""" },
            states().sorted(),
        )
        assertEquals(emptyList<Long>(), output.seeks)
    }

    @Test
    fun playWithoutAWatchTogetherChecksTheSessionAndPauseReportsIt() = runBlocking {
        val done = mutableListOf<String>()
        val commands =
            PlayerCommands(output, { null }, this, { done += "resume" }) { done += "report" }
        commands.setPlaying(true)
        commands.setPlaying(false)
        coroutineContext[Job]!!.children.forEach { it.join() }
        assertEquals(listOf("resume", "report"), done)
    }

    @Test
    fun withoutAWatchTogetherTheKeysMoveTheOutputAndTellNoServer() = runBlocking {
        var reported = 0
        val commands = PlayerCommands(output, { null }, this) { reported++ }
        output.positionMs = 50_000
        commands.setPlaying(true)
        assertFalse(output.isPaused)
        commands.skip(30_000)
        commands.seek(1_000)
        commands.setPlaying(false)
        coroutineContext[Job]!!.children.forEach { it.join() }
        assertEquals(listOf(80_000L, 1_000L), output.seeks)
        assertTrue(output.isPaused)
        assertEquals(1, reported)
        assertEquals(emptyList<FakeServer.Call>(), server.calls)
    }
}
