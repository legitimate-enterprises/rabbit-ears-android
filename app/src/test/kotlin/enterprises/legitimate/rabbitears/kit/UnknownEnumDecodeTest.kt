package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.infrastructure.Serializer
import enterprises.legitimate.rabbitears.api.models.AccountDeletion
import enterprises.legitimate.rabbitears.api.models.Audience
import enterprises.legitimate.rabbitears.api.models.ConversionStatus
import enterprises.legitimate.rabbitears.api.models.Device
import enterprises.legitimate.rabbitears.api.models.EventKind
import enterprises.legitimate.rabbitears.api.models.FavoriteKind
import enterprises.legitimate.rabbitears.api.models.HomeRowKind
import enterprises.legitimate.rabbitears.api.models.ItemKind
import enterprises.legitimate.rabbitears.api.models.LibraryKind
import enterprises.legitimate.rabbitears.api.models.Platform
import enterprises.legitimate.rabbitears.api.models.SkipSeconds
import enterprises.legitimate.rabbitears.api.models.SmartField
import enterprises.legitimate.rabbitears.api.models.StationOrder
import enterprises.legitimate.rabbitears.api.models.StationStatus
import enterprises.legitimate.rabbitears.api.models.StationTiming
import enterprises.legitimate.rabbitears.api.models.StationVisibility
import enterprises.legitimate.rabbitears.api.models.SyncChanges
import enterprises.legitimate.rabbitears.api.models.Verdict
import enterprises.legitimate.rabbitears.api.models.WatchTogetherMember
import kotlinx.serialization.KSerializer
import org.junit.Assert.assertEquals
import org.junit.Test

/** A value a newer server adds decodes, through the app's own Json, to the enum's unknown case. */
class UnknownEnumDecodeTest {
    private val json = Serializer.kotlinxSerializationJson

    private fun <T> unknown(serializer: KSerializer<T>, expected: T) =
        assertEquals(
            "$expected",
            expected,
            json.decodeFromString(serializer, "\"a-value-the-server-adds-later\""),
        )

    @Test
    fun theMostUsedStringEnumsDecodeAValueTheyLackToTheirUnknownCase() {
        unknown(ItemKind.serializer(), ItemKind.unknown_default_open_api)
        unknown(LibraryKind.serializer(), LibraryKind.unknown_default_open_api)
        unknown(Audience.serializer(), Audience.unknown_default_open_api)
        unknown(FavoriteKind.serializer(), FavoriteKind.unknown_default_open_api)
        unknown(StationVisibility.serializer(), StationVisibility.unknown_default_open_api)
        unknown(StationTiming.serializer(), StationTiming.unknown_default_open_api)
        unknown(StationOrder.serializer(), StationOrder.unknown_default_open_api)
        unknown(StationStatus.serializer(), StationStatus.unknown_default_open_api)
        unknown(Verdict.serializer(), Verdict.unknown_default_open_api)
        unknown(ConversionStatus.serializer(), ConversionStatus.unknown_default_open_api)
        unknown(SyncChanges.Mode.serializer(), SyncChanges.Mode.unknown_default_open_api)
        unknown(EventKind.serializer(), EventKind.unknown_default_open_api)
        unknown(HomeRowKind.serializer(), HomeRowKind.unknown_default_open_api)
        unknown(SmartField.serializer(), SmartField.unknown_default_open_api)
        unknown(Platform.serializer(), Platform.unknown_default_open_api)
        unknown(
            AccountDeletion.Outcome.serializer(),
            AccountDeletion.Outcome.unknown_default_open_api,
        )
    }

    @Test
    fun anIntegerEnumDecodesAValueItLacksToItsUnknownCaseAndAKnownOneToItself() {
        assertEquals(SkipSeconds._30, json.decodeFromString(SkipSeconds.serializer(), "30"))
        val unknown = json.decodeFromString(SkipSeconds.serializer(), "45")
        assertEquals(SkipSeconds.unknown_default_open_api, unknown)
        assertEquals(11184809, unknown.value)
    }

    @Test
    fun aKnownValueStillDecodesToItself() {
        assertEquals(ItemKind.show, json.decodeFromString(ItemKind.serializer(), "\"show\""))
        assertEquals(
            ConversionStatus.ready,
            json.decodeFromString(ConversionStatus.serializer(), "\"ready\""),
        )
    }

    @Test
    fun aDeviceWithAPlatformTheAppLacksStillDecodes() {
        val device =
            json.decodeFromString(
                Device.serializer(),
                """{"id":"9","name":"Visor","platform":"hologram","accountId":"1","householdId":"1",""" +
                    """"createdAt":"${Json.T}","modifiedAt":"${Json.T}"}""",
            )
        assertEquals(Platform.unknown_default_open_api, device.platform)
        assertEquals("Visor", device.name)
    }

    @Test
    fun aWatchTogetherMemberOnAPlatformTheAppLacksStillDecodes() {
        val member =
            json.decodeFromString(
                WatchTogetherMember.serializer(),
                WatchTogetherTest.member("1", "Helga").replace("tvos", "hologram"),
            )
        assertEquals(Platform.unknown_default_open_api, member.platform)
        assertEquals("Helga", member.name)
    }

    @Test
    fun anAnswerHoldingAValueTheAppLacksIsReadThroughTheAppsOwnApi() = runBlockingIn {
        val server = FakeServer()
        server.on(
            "GET /me",
            200,
            Json.me().replace(""""platform":"android"""", """"platform":"hologram""""),
        )
        val me = server.api().call { auth.getMe() }
        assertEquals(Platform.unknown_default_open_api, me.device.platform)
    }

    private fun runBlockingIn(body: suspend () -> Unit) = kotlinx.coroutines.runBlocking { body() }
}
