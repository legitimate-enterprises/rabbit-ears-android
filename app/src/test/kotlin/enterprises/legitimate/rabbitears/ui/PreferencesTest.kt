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
import enterprises.legitimate.rabbitears.ui.PreferenceSection.Playback
import enterprises.legitimate.rabbitears.ui.PreferenceSection.ThisPhone
import org.junit.Assert.assertEquals
import org.junit.Test

class PreferencesTest {
    @Test
    fun anAdultSeesEverySectionInTheBoardsOrder() {
        assertEquals(
            listOf(Browsing, Playback, Downloads, ThisPhone, Friends, Account),
            PreferenceSection.shown(kid = false, downloads = true),
        )
    }

    @Test
    fun aKidHasNoThisPhoneFriendsOrAccount() {
        assertEquals(
            listOf(Browsing, Playback, Downloads),
            PreferenceSection.shown(kid = true, downloads = true),
        )
    }

    @Test
    fun downloadsShowsOnlyWhereTheDeviceKeepsThem() {
        assertEquals(
            listOf(Browsing, Playback, ThisPhone, Friends, Account),
            PreferenceSection.shown(kid = false, downloads = false),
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
    fun browsingSummaryLeavesKidsContentOutForAKid() {
        assertEquals(
            "Kids’ content hidden · 4 Home rows",
            browsingSummary(kid = false, hidden = true, homeRows = 4),
        )
        assertEquals(
            "Kids’ content shown · 1 Home row",
            browsingSummary(kid = false, hidden = false, homeRows = 1),
        )
        assertEquals("2 Home rows", browsingSummary(kid = true, hidden = false, homeRows = 2))
    }
}
