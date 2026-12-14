package enterprises.legitimate.rabbitears.ui

import enterprises.legitimate.rabbitears.api.models.SkipSeconds
import enterprises.legitimate.rabbitears.ui.AccountRow.Admin
import enterprises.legitimate.rabbitears.ui.AccountRow.Delete
import enterprises.legitimate.rabbitears.ui.AccountRow.Leave
import enterprises.legitimate.rabbitears.ui.AccountRow.Password
import enterprises.legitimate.rabbitears.ui.AccountRow.Pin
import enterprises.legitimate.rabbitears.ui.PreferenceSection.Account
import enterprises.legitimate.rabbitears.ui.PreferenceSection.Browsing
import enterprises.legitimate.rabbitears.ui.PreferenceSection.Downloads
import enterprises.legitimate.rabbitears.ui.PreferenceSection.Friends
import enterprises.legitimate.rabbitears.ui.PreferenceSection.Household
import enterprises.legitimate.rabbitears.ui.PreferenceSection.Playback
import enterprises.legitimate.rabbitears.ui.PreferenceSection.ThisPhone
import enterprises.legitimate.rabbitears.ui.PreferenceSection.ThisTv
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PreferencesTest {
    @Test
    fun anAdultSeesEverySectionInTheBoardsOrder() {
        assertEquals(
            listOf(Browsing, Playback, Downloads, ThisPhone, Household, Friends, Account),
            PreferenceSection.shown(downloads = true, kid = false),
        )
    }

    @Test
    fun aTelevisionHasTheReducedSetAndAKidThereHasPlaybackAlone() {
        assertEquals(
            listOf(Browsing, Playback, ThisTv, Household),
            PreferenceSection.shown(downloads = true, kid = false, tv = true),
        )
        assertEquals(
            listOf(Playback),
            PreferenceSection.shown(downloads = true, kid = true, tv = true),
        )
    }

    @Test
    fun theDeviceInUseIsThisDeviceOnAPhoneATabletAndATelevision() {
        assertEquals("This device", ThisPhone.title)
        assertEquals("This device", ThisTv.title)
    }

    @Test
    fun whatsNewIsFollowedByTroubleshootingAndAKidSeesNeither() {
        assertEquals(
            listOf(FooterRow.WhatsNew, FooterRow.Troubleshooting),
            FooterRow.shown(kid = false),
        )
        assertEquals(emptyList<FooterRow>(), FooterRow.shown(kid = true))
        assertEquals("Troubleshooting", FooterRow.Troubleshooting.title)
    }

    @Test
    fun aKidSeesPlaybackAlone() {
        assertEquals(listOf(Playback), PreferenceSection.shown(downloads = true, kid = true))
        assertEquals(listOf(Playback), PreferenceSection.shown(downloads = false, kid = true))
    }

    @Test
    fun downloadsShowsOnlyWhereTheDeviceKeepsThem() {
        assertEquals(
            listOf(Browsing, Playback, ThisPhone, Household, Friends, Account),
            PreferenceSection.shown(downloads = false, kid = false),
        )
    }

    @Test
    fun friendsOpensItsOwnRouteAndTheRestOpenPreferencesPages() {
        assertEquals(Route.Friends, Friends.route)
        PreferenceSection.entries
            .filter { it != Friends }
            .forEach { assertEquals(Route.Preferences(it), it.route) }
    }

    @Test
    fun aVisitingAdultLeavesInPlaceOfPin() {
        assertEquals(
            listOf(Password, Pin, Delete),
            AccountRow.shown(visiting = false, admin = false),
        )
        assertEquals(
            listOf(Password, Leave, Delete),
            AccountRow.shown(visiting = true, admin = false),
        )
    }

    @Test
    fun onlyAnAdminHasAdmin() {
        assertEquals(
            listOf(Password, Pin, Admin, Delete),
            AccountRow.shown(visiting = false, admin = true),
        )
        assertEquals(
            listOf(Password, Leave, Admin, Delete),
            AccountRow.shown(visiting = true, admin = true),
        )
    }

    @Test
    fun accountSummarizesItsRows() {
        assertEquals(
            "Password, PIN, Admin, Delete account",
            AccountRow.summary(AccountRow.shown(visiting = false, admin = true)),
        )
    }

    /** A profile that never chose has Autoplay on and the server's default skip, 10. */
    @Test
    fun playbackSummarizesWithTheDefaults() {
        assertEquals("Autoplay on · 10 s ahead, 10 s back", playbackSummary(null, null, null))
        assertEquals(
            "Autoplay off · 30 s ahead, 20 s back",
            playbackSummary(false, SkipSeconds._30, SkipSeconds._20),
        )
    }

    @Test
    fun browsingSummarizesKidsContentAndHomeRows() {
        assertEquals(
            "Kids’ content hidden · 4 Home rows",
            browsingSummary(hidden = true, homeRows = 4),
        )
        assertEquals(
            "Kids’ content shown · 1 Home row",
            browsingSummary(hidden = false, homeRows = 1),
        )
    }

    @Test
    fun aRowTakesFocusBackOnlyOnTheScreenItOpenedFrom() {
        val links = OpenedLinks()
        val playback = Route.Preferences(Playback)
        val browsing = Route.Preferences(Browsing)
        links.opened(playback, "Skip")
        assertFalse(links.takes(browsing, "Skip"))
        assertFalse(links.takes(playback, "Other"))
        assertTrue(links.takes(playback, "Skip"))
        assertFalse("taking it forgets it", links.takes(playback, "Skip"))
    }

    @Test
    fun theLastRowOpenedFromAScreenIsTheOneItRemembers() {
        val links = OpenedLinks()
        links.opened(null, "A")
        links.opened(null, "B")
        assertFalse(links.takes(null, "A"))
        assertTrue(links.takes(null, "B"))
    }
}
