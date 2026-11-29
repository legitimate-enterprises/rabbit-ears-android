package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.infrastructure.Serializer
import enterprises.legitimate.rabbitears.api.models.SyncAction
import java.time.OffsetDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Test

/** A queued write, which the client sends the server with the request body it replays. */
class SyncActionEncodingTest {
    private val json = Serializer.kotlinxSerializationJson

    @Test
    fun anObjectBodyRoundTripsAsItIs() {
        val body = buildJsonObject {
            put("at", "2026-11-29T12:00:00Z")
            put("seconds", 42)
        }
        val action =
            SyncAction(
                id = "00000000-0000-7000-8000-00000000002a",
                seq = 1,
                operationId = "putWatchState",
                method = SyncAction.Method.PUT,
                path = "/me/watch-state/00000000-0000-7000-8000-000000000001",
                actingProfileId = "00000000-0000-7000-8000-000000000002",
                at = OffsetDateTime.parse("2026-11-29T12:00:00Z"),
                touched = emptyList(),
                body = body,
            )

        val encoded = json.encodeToString(SyncAction.serializer(), action)

        assertEquals(body, Json.parseToJsonElement(encoded).jsonObject["body"])
        assertEquals(action, json.decodeFromString(SyncAction.serializer(), encoded))
    }
}
