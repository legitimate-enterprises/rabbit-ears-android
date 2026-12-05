package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.kit.LaunchStage.Account
import enterprises.legitimate.rabbitears.kit.LaunchStage.Downloading
import enterprises.legitimate.rabbitears.kit.LaunchStage.Home
import enterprises.legitimate.rabbitears.kit.LaunchStage.Loading
import enterprises.legitimate.rabbitears.kit.LaunchStage.Opening
import enterprises.legitimate.rabbitears.kit.LaunchStage.Updating
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LaunchStepsTest {
    private fun stages(steps: LaunchSteps) = steps.rows.map { it.stage }

    @Test
    fun aRowTicksOnlyOnceItsWorkIsDone() {
        var steps = LaunchSteps.of(Opening, Loading, Home).begin(Opening)
        assertFalse(steps.canTick)
        steps = steps.tick()
        assertEquals(0, steps.ticked)

        steps = steps.begin(Loading)
        assertTrue("beginning a stage finishes the one before it", steps.canTick)
        steps = steps.tick()
        assertEquals(1, steps.ticked)
        assertFalse(steps.canTick)
        assertFalse(steps.caughtUp)
    }

    @Test
    fun aStageNotExpectedGoesInAheadOfTheRowsNotBegun() {
        var steps = LaunchSteps.of(Opening, Loading, Home)
        steps = steps.begin(Opening).begin(Updating).begin(Account)
        assertEquals(listOf(Opening, Updating, Account, Loading, Home), stages(steps))
        steps = steps.begin(Account)
        assertEquals(
            "begun twice is begun once",
            listOf(Opening, Updating, Account, Loading, Home),
            stages(steps),
        )
    }

    @Test
    fun aStageBegunFirstInAnEmptyListLeadsIt() {
        val steps = LaunchSteps.of(Loading, Home).begin(Downloading)
        assertEquals(listOf(Downloading, Loading, Home), stages(steps))
        assertFalse(steps.canTick)
    }

    @Test
    fun endingDropsTheRowsThatNeverRanAndFinishesTheRest() {
        val steps = LaunchSteps.of(Opening, Loading, Home).begin(Opening).end()
        assertEquals(listOf(Opening), stages(steps))
        assertFalse(steps.caughtUp)
        assertTrue(steps.tick().caughtUp)
    }

    @Test
    fun expectingAddsOnlyWhatIsNotListed() {
        val steps = LaunchSteps.of(Opening, Loading).expect(listOf(Loading, Home))
        assertEquals(listOf(Opening, Loading, Home), stages(steps))
    }
}

class LaunchProgressTest {
    private val row = 60L

    private fun progress(patience: Long = 30_000) =
        LaunchProgress(row = row, settle = 20, bare = 80, patience = patience)

    private suspend fun soon(done: () -> Boolean) {
        repeat(400) {
            if (done()) return
            delay(5)
        }
    }

    private fun now() = System.nanoTime() / 1_000_000

    @Test
    fun workFasterThanTheMinimumStillHoldsEachRowForIt() = runBlocking {
        val progress = progress()
        val began = now()
        progress.start(listOf(Opening, Loading, Home))
        progress.begin(Opening)
        progress.begin(Loading)
        progress.begin(Home)
        progress.handOff()
        assertEquals(
            "the work is done, and the splash has yet to show any of it",
            0,
            progress.steps.ticked,
        )
        assertTrue(progress.covering)

        soon { !progress.covering }
        assertFalse(progress.covering)
        assertEquals(3, progress.steps.ticked)
        assertTrue(now() - began >= row * 3)
    }

    @Test
    fun aRowWaitsOnWorkSlowerThanTheMinimum() = runBlocking {
        val progress = progress()
        progress.start(listOf(Opening, Loading))
        progress.begin(Opening)
        delay(row * 3)
        assertEquals(0, progress.steps.ticked)

        progress.begin(Loading)
        soon { progress.steps.ticked == 1 }
        assertEquals(1, progress.steps.ticked)
        assertTrue("the launch has not handed off", progress.covering)
    }

    @Test
    fun aHandOffBeforeBrowsingLiftsOnceTheWorkBegunShowsDone() = runBlocking {
        val progress = progress()
        progress.start(listOf(Opening, Loading, Home))
        progress.begin(Opening)
        progress.handOff()
        soon { !progress.covering }
        assertFalse(progress.covering)
        assertEquals(listOf(Opening), progress.steps.rows.map { it.stage })
    }

    @Test
    fun aSplashWithNoRowsShowsForItsMinimum() = runBlocking {
        val progress = progress()
        val began = now()
        progress.start(emptyList())
        progress.handOff()
        assertTrue(progress.covering)
        soon { !progress.covering }
        assertFalse(progress.covering)
        assertTrue(now() - began >= 80)
    }

    @Test
    fun browsingGoesOnWithTheSplashStillUpAndBringsBackOneThatLifted() = runBlocking {
        val progress = progress()
        progress.start(listOf(Opening, Loading, Home))
        progress.begin(Opening)
        progress.browse()
        assertEquals(listOf(Opening, Loading, Home), progress.steps.rows.map { it.stage })

        progress.handOff()
        soon { !progress.covering }
        progress.begin(Loading)
        assertFalse("a stage said outside a splash raises none", progress.covering)

        progress.browse()
        assertTrue(progress.covering)
        assertEquals(listOf(Loading, Home), progress.steps.rows.map { it.stage })
        assertEquals(0, progress.steps.ticked)
    }

    @Test
    fun onlyANewSplashHasToFadeInAgain() = runBlocking {
        val progress = progress()
        progress.start(listOf(Opening))
        progress.introduce()
        progress.start(emptyList())
        assertTrue("the splash never came down", progress.introduced)

        progress.handOff()
        soon { !progress.covering }
        progress.browse()
        assertFalse(progress.introduced)
    }

    @Test
    fun patienceLiftsASplashWhoseWorkNeverEnds() = runBlocking {
        val progress = progress(patience = 50)
        progress.browse()
        progress.begin(Downloading)
        soon { !progress.covering }
        assertFalse(progress.covering)
    }

    @Test
    fun eachEventIsLoggedWithItsTimeSinceTheSplashWentUp() = runBlocking {
        val lines = mutableListOf<String>()
        val progress =
            LaunchProgress(row = 10, settle = 0, log = { synchronized(lines) { lines += it } })
        progress.start(listOf(Opening))
        progress.begin(Opening)
        progress.handOff()
        soon { !progress.covering }
        val said = synchronized(lines) { lines.map { it.substringBefore(" at ") } }
        assertEquals(listOf("up", "began Opening", "handed off", "ticked 1 of 1", "lifted"), said)
        assertTrue(lines.last(), lines.last().matches(Regex("lifted at \\d+ ms")))
    }
}
