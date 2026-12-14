package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.infrastructure.Serializer
import enterprises.legitimate.rabbitears.api.models.AccountDeletion
import enterprises.legitimate.rabbitears.api.models.AccountDeletion.Outcome
import enterprises.legitimate.rabbitears.api.models.Audience
import enterprises.legitimate.rabbitears.api.models.DownloadQuality
import enterprises.legitimate.rabbitears.api.models.DownloadTitle
import enterprises.legitimate.rabbitears.api.models.HomeRowSetting
import enterprises.legitimate.rabbitears.api.models.ItemKind
import enterprises.legitimate.rabbitears.api.models.Platform
import enterprises.legitimate.rabbitears.api.models.Playlist
import enterprises.legitimate.rabbitears.api.models.PlaylistAccess
import enterprises.legitimate.rabbitears.api.models.PlaylistEntry
import enterprises.legitimate.rabbitears.api.models.PlaylistEntryKind
import enterprises.legitimate.rabbitears.api.models.PlaylistShareAccess
import enterprises.legitimate.rabbitears.api.models.SkipSeconds
import enterprises.legitimate.rabbitears.api.models.Verdict
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What each use of an enum does with the unknown case: nothing, a neutral label, or no action. */
class UnknownEnumBehaviorTest {
    private val json = Serializer.kotlinxSerializationJson

    @Test
    fun labelsShowNothingOrANeutralWord() {
        assertEquals("Unknown", Format.verdict(Verdict.unknown_default_open_api))
        assertEquals("Unknown device", LinkTVModel.platform(Platform.unknown_default_open_api))
        assertEquals("", HomeRows.name(HomeRowSetting.Kind.unknown_default_open_api))
        assertEquals("Shared", PlaylistShareAccess.unknown_default_open_api.label)
    }

    @Test
    fun anAccountDeletionOfAnOutcomeThisBuildLacksIsNotOffered() {
        val unknown = AccountDeletion(Outcome.unknown_default_open_api, emptyList())
        assertFalse(unknown.allowed)
        assertFalse(unknown.summary.contains("cannot be undone"))
        assertFalse(unknown.summary.contains("household stays"))
        for (outcome in listOf(Outcome.account, Outcome.transfer, Outcome.household)) assertTrue(
            "$outcome",
            AccountDeletion(outcome, emptyList()).allowed,
        )
    }

    @Test
    fun aTitleKindThisBuildLacksHasNoSubject() {
        assertNull(Subject.of(ItemKind.unknown_default_open_api))
    }

    @Test
    fun forNeverOffersTheUnknownAudience() {
        val options = forOptions(Subject.Movie, null)
        assertEquals(listOf("Adults", "Everyone", "Kids", "By rating"), options.map { it.label })
        assertTrue(options.none { it.audience == Audience.unknown_default_open_api })
    }

    @Test
    fun anUnknownSkipCountsAsUnset() {
        assertEquals(10, Format.skip(null))
        assertEquals(10, Format.skip(SkipSeconds.unknown_default_open_api))
        assertEquals(30, Format.skip(SkipSeconds._30))
    }

    @Test
    fun aPlaylistOfAnAccessThisBuildLacksIsNotEditable() {
        fun editable(access: String) =
            json
                .decodeFromString(Playlist.serializer(), Json.playlist("1", access = access))
                .isEditable
        assertTrue(editable("owner"))
        assertTrue(editable("write"))
        assertFalse(editable("read"))
        assertFalse(editable("hologram"))
        assertEquals(
            PlaylistAccess.unknown_default_open_api,
            json
                .decodeFromString(Playlist.serializer(), Json.playlist("1", access = "hologram"))
                .access,
        )
    }

    @Test
    fun anEntryOfAKindThisBuildLacksHasNoTitleOrCaption() {
        val entry =
            json.decodeFromString(
                PlaylistEntry.serializer(),
                """{"id":"1","playlistId":"2","position":0,"kind":"hologram","itemCount":3,""" +
                    """"durationMs":0,"addedAt":"${Json.T}","createdAt":"${Json.T}",""" +
                    """"modifiedAt":"${Json.T}","itemId":"9"}""",
            )
        assertEquals(PlaylistEntryKind.unknown_default_open_api, entry.kind)
        assertEquals("", entry.title)
        assertEquals("", entry.caption(Catalog()))
    }

    @Test
    fun aQualityOrKindThisBuildLacksIsNotDownloaded() {
        val store = DownloadStore(Files.createTempDirectory("downloads").toFile())
        assertNull(store.quality("1", "2", DownloadTitle.Kind.unknown_default_open_api))
        assertEquals(DownloadQuality._1080p, store.quality("1", "2", DownloadTitle.Kind.movie))
    }
}
