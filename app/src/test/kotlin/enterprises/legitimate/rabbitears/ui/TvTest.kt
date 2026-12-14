package enterprises.legitimate.rabbitears.ui

import android.content.res.Configuration
import enterprises.legitimate.rabbitears.kit.LibrarySection
import enterprises.legitimate.rabbitears.ui.theme.Palette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TvTest {
    @Test
    fun onlyTheTelevisionTypeIsATelevisionWhateverTheNightMode() {
        val night = Configuration.UI_MODE_NIGHT_YES
        assertTrue(isTelevision(Configuration.UI_MODE_TYPE_TELEVISION))
        assertTrue(isTelevision(Configuration.UI_MODE_TYPE_TELEVISION or night))
        listOf(
                Configuration.UI_MODE_TYPE_UNDEFINED,
                Configuration.UI_MODE_TYPE_NORMAL,
                Configuration.UI_MODE_TYPE_DESK,
                Configuration.UI_MODE_TYPE_CAR,
                Configuration.UI_MODE_TYPE_APPLIANCE,
                Configuration.UI_MODE_TYPE_WATCH,
                Configuration.UI_MODE_TYPE_VR_HEADSET,
            )
            .forEach { assertFalse("$it", isTelevision(it or night)) }
    }

    @Test
    fun aLitRowsDetailIsATintOfItsDarkContentNotItsRestingGray() {
        assertEquals(Palette.dim, detailColor(false, Palette.dim))
        assertEquals(Palette.secondary, detailColor(false, Palette.secondary))
        val lit = detailColor(true, Palette.dim)
        assertEquals(detailColor(true, Palette.secondary), lit)
        assertEquals(Palette.ground.copy(alpha = 0.7f), lit)
    }

    @Test
    fun searchIsATabOnlyOnATelevisionAndLastInTheBar() {
        val all = LibrarySection.entries.toSet()
        assertEquals(
            listOf(Tab.Home, Tab.TV, Tab.Movies, Tab.Music, Tab.YouTube, Tab.Search),
            Tab.shown(all, tv = true),
        )
        assertEquals(
            listOf(Tab.Home, Tab.TV, Tab.Movies, Tab.Music, Tab.YouTube),
            Tab.shown(all, tv = false),
        )
    }

    @Test
    fun aLibraryTheServerLacksHasNoTab() {
        val music = setOf(LibrarySection.music)
        assertEquals(listOf(Tab.Home, Tab.Music, Tab.Search), Tab.shown(music, tv = true))
        assertEquals(listOf(Tab.Home), Tab.shown(emptySet(), tv = false))
    }

    @Test
    fun backClosesTheScreenThenReachesTheBarThenHomeThenLeaves() {
        assertEquals(TvBack.Pop, TvBack.of(stacked = true, onBar = true, tab = Tab.Home))
        assertEquals(TvBack.Pop, TvBack.of(stacked = true, onBar = false, tab = Tab.Movies))
        assertEquals(TvBack.Bar, TvBack.of(stacked = false, onBar = false, tab = Tab.Movies))
        assertEquals(TvBack.Bar, TvBack.of(stacked = false, onBar = false, tab = Tab.Home))
        assertEquals(TvBack.Home, TvBack.of(stacked = false, onBar = true, tab = Tab.Movies))
        assertEquals(TvBack.Exit, TvBack.of(stacked = false, onBar = true, tab = Tab.Home))
    }
}
