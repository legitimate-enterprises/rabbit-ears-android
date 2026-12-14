package enterprises.legitimate.rabbitears.ui

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TvBrowseTest {
    @Test
    fun onlyTheTileThatOpenedTheScreenTakesFocusBackAndOnce() {
        val back = TvReturn()
        assertFalse(back.claims(7))
        back.opened(7)
        assertFalse(back.claims(8))
        assertTrue(back.claims(7))
        assertFalse(back.claims(7))
    }

    @Test
    fun theLastTileToOpenAScreenIsTheOneThatTakesFocusBack() {
        val back = TvReturn()
        back.opened(3)
        back.opened(4)
        assertFalse(back.claims(3))
        assertTrue(back.claims(4))
    }

    @Test
    fun aForgottenOpenerTakesNoFocus() {
        val back = TvReturn(5)
        back.forget()
        assertFalse(back.claims(5))
    }

    @Test
    fun theOpenerIsSavedAndRestoredWithItsTab() {
        val saved = TvReturn.Saver.run { TvReturnSaverScope.save(TvReturn(9)) }
        assertEquals(9, saved)
        assertTrue(TvReturn.Saver.restore(saved!!)!!.claims(9))
        assertNull(TvReturn.Saver.run { TvReturnSaverScope.save(TvReturn()) })
    }

    @Test
    fun nowPlayingSidewaysChangesTrackUpTurnsToTheArtDownToTheControls() {
        assertEquals(NowPlayingKey.Previous, nowPlayingKey(KeyEvent.KEYCODE_DPAD_LEFT))
        assertEquals(NowPlayingKey.Next, nowPlayingKey(KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals(NowPlayingKey.Art, nowPlayingKey(KeyEvent.KEYCODE_DPAD_UP))
        assertEquals(NowPlayingKey.Controls, nowPlayingKey(KeyEvent.KEYCODE_DPAD_DOWN))
        assertNull(nowPlayingKey(KeyEvent.KEYCODE_DPAD_CENTER))
        assertNull(nowPlayingKey(KeyEvent.KEYCODE_BACK))
    }
}

private object TvReturnSaverScope : androidx.compose.runtime.saveable.SaverScope {
    override fun canBeSaved(value: Any) = true
}
