package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.kit.RemoteScrub.Direction.Back
import enterprises.legitimate.rabbitears.kit.RemoteScrub.Direction.Forward
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RemoteScrubTest {
    private val duration = 600_000L

    // Back 10 s, forward 30 s, so a swapped direction fails.
    private fun scrub() = RemoteScrub(backSeconds = 10, forwardSeconds = 30)

    @Test
    fun aPressMovesByThatDirectionsSkip() {
        assertEquals(330_000L, scrub().press(Forward, 0, 300_000, duration))
        assertEquals(290_000L, scrub().press(Back, 0, 300_000, duration))
    }

    @Test
    fun quickPressesAccumulateToSixStepsAndNoFurther() {
        val s = scrub()
        val targets = (0..7).map { s.press(Back, it * 600L, 500_000, duration) }
        // Steps 1,2,3,4,5,6,6,6 of 10 s, each applied to the last target.
        val cumulative = listOf(10, 30, 60, 100, 150, 210, 270, 330)
        assertEquals(cumulative.map { 500_000L - it * 1000 }, targets)
    }

    @Test
    fun reversingOrWaitingPastTheGapStartsOverAtOneStep() {
        val s = scrub()
        s.press(Back, 0, 300_000, duration) // 290
        assertEquals(320_000L, s.press(Forward, 100, 300_000, duration)) // 1 step forward
        assertEquals(310_000L, s.press(Back, 100 + 601, 300_000, duration)) // gap 601: 1 step
    }

    @Test
    fun mediaKeysMoveAtLeastThreeStepsAndGrowFromThere() {
        val s = scrub()
        assertEquals(390_000L, s.press(Forward, 0, 300_000, duration, media = true))
        assertEquals(510_000L, s.press(Forward, 100, 300_000, duration, media = true)) // 4 steps
    }

    @Test
    fun clampsAtStartAndEnd() {
        assertEquals(0L, scrub().press(Back, 0, 4_000, duration))
        assertEquals(duration, scrub().press(Forward, 0, duration - 5_000, duration))
    }

    @Test
    fun scanStagesChangeAtExactThresholds() {
        assertNull(RemoteScrub.stage(499))
        assertEquals(1, RemoteScrub.stage(500)!!.number)
        assertEquals(1, RemoteScrub.stage(1_999)!!.number)
        assertEquals(2, RemoteScrub.stage(2_000)!!.number)
        assertEquals(2, RemoteScrub.stage(3_999)!!.number)
        assertEquals(3, RemoteScrub.stage(4_000)!!.number)
        assertEquals(3, RemoteScrub.stage(7_999)!!.number)
        assertEquals(4, RemoteScrub.stage(8_000)!!.number)
        assertEquals(
            listOf(10, 30, 60, 150),
            listOf(500L, 2_000L, 4_000L, 8_000L).map { RemoteScrub.stage(it)!!.moveSeconds },
        )
        assertEquals(
            listOf("40 s a second", "2 min a second", "4 min a second", "10 min a second"),
            listOf(500L, 2_000L, 4_000L, 8_000L).map { RemoteScrub.stage(it)!!.speed },
        )
    }

    @Test
    fun mediaScansStartAtStageTwo() {
        assertEquals(2, RemoteScrub.stage(500, least = 2)!!.number)
        assertEquals(3, RemoteScrub.stage(4_000, least = 2)!!.number)
        assertNull(RemoteScrub.stage(499, least = 2))
    }

    @Test
    fun aHeldPressScansIgnoringTheSkipAndStopsOnRelease() {
        val s = scrub()
        s.press(Forward, 0, 100_000, duration) // 130
        assertNull(s.scan(499))
        assertEquals(140_000L, s.scan(500)) // stage 1: 10 s
        assertEquals(170_000L, s.scan(2_000)) // stage 2: 30 s
        s.release()
        assertNull(s.scan(2_250))
        assertNull(s.scanning(2_250))
    }

    @Test
    fun aBackwardScanUsesTheFixedRampNotTheBackSkip() {
        val s = scrub()
        s.press(Back, 0, 400_000, duration) // 390
        assertEquals(240_000L, s.scan(8_000)) // stage 4: 150 s
    }

    @Test
    fun aScanHaltsAtTheBoundAndStaysHalted() {
        val s = scrub()
        s.press(Back, 0, 15_000, duration) // 5 s
        assertEquals(0L, s.scan(500)) // 5-10 clamps to 0
        assertNull(s.scan(750))
    }

    @Test
    fun aScanHaltsAtTheEnd() {
        val s = scrub()
        s.press(Forward, 0, duration - 35_000, duration) // end-5 s
        assertEquals(duration, s.scan(500))
        assertNull(s.scan(750))
    }

    @Test
    fun confirmReturnsTheTargetAndCancelRestoresTheOrigin() {
        val s = scrub()
        s.press(Forward, 0, 100_000, duration)
        s.press(Forward, 100, 100_000, duration) // 130 + 60 = 190
        assertEquals(190_000L, s.confirm())
        assertNull(s.target)
        assertNull(s.confirm())

        s.press(Back, 10_000, 100_000, duration)
        s.scan(10_500)
        assertEquals(100_000L, s.cancel())
        assertNull(s.target)
        assertNull(s.cancel())
        assertNull(s.scan(11_000))
    }

    @Test
    fun aScrubRemembersWhetherPlaybackWasRunningWhenItBegan() {
        val s = scrub()
        s.press(Forward, 0, 100_000, duration, playing = false)
        // Later presses of the same scrub do not overwrite it: the player is paused by then.
        s.press(Forward, 100, 100_000, duration, playing = true)
        s.cancel()
        assertEquals(false, s.playingBefore)
        s.press(Forward, 10_000, 100_000, duration, playing = true)
        s.cancel()
        assertEquals(true, s.playingBefore)
    }

    @Test
    fun aNewScrubStartsFromTheNewPositionWithOneStep() {
        val s = scrub()
        s.press(Back, 0, 100_000, duration)
        s.press(Back, 100, 100_000, duration)
        s.confirm()
        assertEquals(190_000L, s.press(Back, 200, 200_000, duration))
    }

    @Test
    fun nextStepShowsOnlyWhileQuickPressesGrow() {
        val s = scrub()
        assertNull(s.nextStep(0))
        s.press(Back, 0, 300_000, duration)
        assertNull(s.nextStep(100))
        s.press(Back, 100, 300_000, duration) // 2 steps
        assertEquals(-30, s.nextStep(200))
        assertNull(s.nextStep(701))
    }

    @Test
    fun labelsMatchTvos() {
        assertEquals("40 s", RemoteScrub.amount(40))
        assertEquals("1 min", RemoteScrub.amount(60))
        assertEquals("2 min 30 s", RemoteScrub.amount(150))
        assertEquals("+1:00", RemoteScrub.total(60))
        assertEquals("-0:30", RemoteScrub.total(-30))
    }
}
