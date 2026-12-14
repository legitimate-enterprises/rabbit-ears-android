package enterprises.legitimate.rabbitears.ui

import android.view.KeyEvent
import enterprises.legitimate.rabbitears.kit.RemoteScrub.Direction
import org.junit.Assert.assertEquals
import org.junit.Test

class TvPlayerTest {
    private fun key(
        key: RemoteKey,
        at: TvFocus = TvFocus.Surface,
        shown: Boolean = true,
        scrubbing: Boolean = false,
        chapters: Boolean = true,
        station: Boolean = false,
    ) = TvKey.of(key, at, shown, scrubbing, chapters, station)

    @Test
    fun remoteKeysMapByCodeAndTheRestAreOther() {
        assertEquals(RemoteKey.Select, RemoteKey.of(KeyEvent.KEYCODE_DPAD_CENTER))
        assertEquals(RemoteKey.Select, RemoteKey.of(KeyEvent.KEYCODE_ENTER))
        assertEquals(RemoteKey.PlayPause, RemoteKey.of(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
        assertEquals(RemoteKey.Play, RemoteKey.of(KeyEvent.KEYCODE_MEDIA_PLAY))
        assertEquals(RemoteKey.Pause, RemoteKey.of(KeyEvent.KEYCODE_MEDIA_PAUSE))
        assertEquals(RemoteKey.Left, RemoteKey.of(KeyEvent.KEYCODE_DPAD_LEFT))
        assertEquals(RemoteKey.Right, RemoteKey.of(KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals(RemoteKey.Up, RemoteKey.of(KeyEvent.KEYCODE_DPAD_UP))
        assertEquals(RemoteKey.Down, RemoteKey.of(KeyEvent.KEYCODE_DPAD_DOWN))
        assertEquals(RemoteKey.Rewind, RemoteKey.of(KeyEvent.KEYCODE_MEDIA_REWIND))
        assertEquals(RemoteKey.FastForward, RemoteKey.of(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD))
        listOf(
                KeyEvent.KEYCODE_CHANNEL_UP,
                KeyEvent.KEYCODE_CHANNEL_DOWN,
                KeyEvent.KEYCODE_MEDIA_STOP,
                KeyEvent.KEYCODE_BACK,
            )
            .forEach { assertEquals("$it", RemoteKey.Other, RemoteKey.of(it)) }
    }

    @Test
    fun arrowsScrubOnlyFromTheSurfaceAndMediaKeysScrubHarder() {
        assertEquals(TvKey.Scrub(Direction.Back, media = false), key(RemoteKey.Left))
        assertEquals(TvKey.Scrub(Direction.Forward, media = false), key(RemoteKey.Right))
        assertEquals(TvKey.Scrub(Direction.Back, media = true), key(RemoteKey.Rewind))
        assertEquals(TvKey.Scrub(Direction.Forward, media = true), key(RemoteKey.FastForward))
        // Even with the controls hidden.
        assertEquals(TvKey.Scrub(Direction.Forward, false), key(RemoteKey.Right, shown = false))
        assertEquals(TvKey.Pass, key(RemoteKey.Left, TvFocus.Buttons))
        assertEquals(TvKey.Scrub(Direction.Back, true), key(RemoteKey.Rewind, TvFocus.Buttons))
        assertEquals(TvKey.Pass, key(RemoteKey.FastForward, TvFocus.Popup))
        assertEquals(TvKey.Pass, key(RemoteKey.FastForward, TvFocus.Strip))
        assertEquals(TvKey.Pass, key(RemoteKey.Right, TvFocus.Modal))
    }

    @Test
    fun selectAndPlayPauseToggleUnlessScrubbingWhenTheyConfirm() {
        assertEquals(TvKey.Toggle, key(RemoteKey.Select))
        assertEquals(TvKey.Confirm(), key(RemoteKey.Select, scrubbing = true))
        assertEquals(TvKey.Toggle, key(RemoteKey.PlayPause, TvFocus.Buttons))
        assertEquals(TvKey.Confirm(), key(RemoteKey.PlayPause, TvFocus.Strip, scrubbing = true))
        // A focused button or row takes Select itself.
        assertEquals(TvKey.Pass, key(RemoteKey.Select, TvFocus.Buttons))
        assertEquals(TvKey.Pass, key(RemoteKey.Select, TvFocus.Strip))
        assertEquals(TvKey.Pass, key(RemoteKey.PlayPause, TvFocus.Modal))
    }

    @Test
    fun playAndPauseSetPlaybackOrCommitAScrubFromAnywhereButAModal() {
        assertEquals(TvKey.SetPlaying(true), key(RemoteKey.Play))
        assertEquals(TvKey.SetPlaying(false), key(RemoteKey.Pause, TvFocus.Buttons))
        assertEquals(TvKey.Confirm(), key(RemoteKey.Play, scrubbing = true))
        assertEquals(
            TvKey.Confirm(paused = true),
            key(RemoteKey.Pause, TvFocus.Strip, scrubbing = true),
        )
        assertEquals(TvKey.Pass, key(RemoteKey.Play, TvFocus.Modal, scrubbing = true))
        assertEquals(TvKey.Show, key(RemoteKey.Pause, station = true))
    }

    @Test
    fun upReachesTheButtonsAndDownTheChaptersOnlyWithTheControlsShown() {
        assertEquals(TvKey.Buttons, key(RemoteKey.Up))
        assertEquals(TvKey.Show, key(RemoteKey.Up, shown = false))
        assertEquals(TvKey.Show, key(RemoteKey.Up, scrubbing = true))
        assertEquals(TvKey.Strip, key(RemoteKey.Down))
        assertEquals(TvKey.Strip, key(RemoteKey.Down, scrubbing = true))
        assertEquals(TvKey.Show, key(RemoteKey.Down, shown = false))
        assertEquals(TvKey.Show, key(RemoteKey.Down, chapters = false))
        assertEquals(TvKey.Surface, key(RemoteKey.Down, TvFocus.Buttons))
        assertEquals(TvKey.Pass, key(RemoteKey.Up, TvFocus.Buttons))
        assertEquals(TvKey.CloseStrip, key(RemoteKey.Up, TvFocus.Strip))
        assertEquals(TvKey.Pass, key(RemoteKey.Down, TvFocus.Strip))
        assertEquals(TvKey.Pass, key(RemoteKey.Up, TvFocus.Popup))
        assertEquals(TvKey.Pass, key(RemoteKey.Other))
    }

    @Test
    fun aStationOnlyShowsItsControlsAndItsButtons() {
        listOf(
                RemoteKey.Left,
                RemoteKey.Right,
                RemoteKey.Rewind,
                RemoteKey.FastForward,
                RemoteKey.Select,
                RemoteKey.PlayPause,
                RemoteKey.Play,
                RemoteKey.Pause,
                RemoteKey.Down,
            )
            .forEach { assertEquals("$it", TvKey.Show, key(it, station = true)) }
        assertEquals(TvKey.Buttons, key(RemoteKey.Up, station = true))
        assertEquals(TvKey.Show, key(RemoteKey.FastForward, TvFocus.Buttons, station = true))
        assertEquals(TvKey.Surface, key(RemoteKey.Down, TvFocus.Buttons, station = true))
        assertEquals(TvKey.Pass, key(RemoteKey.Select, TvFocus.Buttons, station = true))
    }

    @Test
    fun backUndoesTheTopmostThingFirstAndExitsLast() {
        fun back(
            leaving: Boolean = false,
            upNext: Boolean = false,
            popup: Boolean = false,
            strip: Boolean = false,
            scrubbing: Boolean = false,
            onSurface: Boolean = true,
        ) = TvPlayerBack.of(leaving, upNext, popup, strip, scrubbing, onSurface)
        assertEquals(TvPlayerBack.KeepWatching, back(true, true, true, true, true, false))
        assertEquals(TvPlayerBack.CancelUpNext, back(upNext = true, popup = true, strip = true))
        assertEquals(TvPlayerBack.ClosePopup, back(popup = true, scrubbing = true))
        assertEquals(TvPlayerBack.CloseStrip, back(strip = true, scrubbing = true))
        assertEquals(TvPlayerBack.CancelScrub, back(scrubbing = true, onSurface = false))
        assertEquals(TvPlayerBack.Surface, back(onSurface = false))
        assertEquals(TvPlayerBack.Exit, back())
    }

    @Test
    fun badgesShowTheScanSpeedOrTheNextClickBesideTheTotal() {
        val stage = enterprises.legitimate.rabbitears.kit.RemoteScrub.stage(2_500)
        assertEquals(
            listOf(ScrubBadge("2 min a second", amber = true, stage = 2), ScrubBadge("-1:30")),
            scrubBadges(stage, nextStep = 30, movedSeconds = -90),
        )
        assertEquals(
            listOf(ScrubBadge("+0:40", amber = true), ScrubBadge("next click 30 s")),
            scrubBadges(null, nextStep = 30, movedSeconds = 40),
        )
        assertEquals(listOf(ScrubBadge("+0:10")), scrubBadges(null, null, 10))
    }
}
