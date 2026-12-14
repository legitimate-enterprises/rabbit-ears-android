package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.infrastructure.Serializer
import enterprises.legitimate.rabbitears.api.models.PlayInput
import enterprises.legitimate.rabbitears.api.models.PlaylistEntryInput
import enterprises.legitimate.rabbitears.api.models.ProfilePreferences
import enterprises.legitimate.rabbitears.api.models.SyncAction
import enterprises.legitimate.rabbitears.api.models.SyncActionBatch
import enterprises.legitimate.rabbitears.api.models.WatchStateInput
import java.math.BigDecimal
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ActionRecorderTest : ActionQueueCase() {
    /** Calls by operation id, given the action's instant. */
    private val calls: List<Pair<String, Api.(OffsetDateTime) -> Unit>> =
        listOf(
            "putWatchState" to
                { at ->
                    profiles.putWatchState(
                        profileId = uid(2),
                        itemId = uid(40),
                        watchStateInput = WatchStateInput(false, 61_500, uid(7), at),
                    )
                },
            "recordPlay" to
                { at ->
                    profiles.recordPlay(
                        profileId = uid(2),
                        itemId = uid(40),
                        playInput = PlayInput(at, uid(7)),
                    )
                },
            "addPlaylistEntry" to
                {
                    playlists.addPlaylistEntry(
                        profileId = uid(2),
                        playlistId = uid(3),
                        playlistEntryInput =
                            PlaylistEntryInput(itemId = uid(40), rank = "a0", editionId = uid(7)),
                    )
                },
            "setProfilePreferences" to
                {
                    profiles.setProfilePreferences(
                        profileId = uid(2),
                        profilePreferences =
                            ProfilePreferences(color = "#2E6B5B", autoplay = false),
                    )
                },
            "deleteWatchState" to
                { at ->
                    profiles.deleteWatchState(profileId = uid(2), itemId = uid(40), at = at)
                },
        )

    @Test
    fun aRecordedCallIsTheRequestTheGeneratedClientSends() = runBlocking {
        val replica = replica()
        val queue = queue(replica)
        val real = server.api()
        val urls = mutableListOf<HttpUrl>()
        server.respond = {
            urls += it.url
            204 to ""
        }
        val at = OffsetDateTime.ofInstant(NOW, ZoneOffset.UTC)

        for ((operation, call) in calls) {
            runCatching { call(real, at) }
            val sent = server.calls.last()
            val url = urls.last()
            queue.act(
                operation,
                uid(2),
                listOf(touchedRow("account", uid(2))),
                call,
                apply = { _, _ -> },
            )

            val row = replica.read { db ->
                db.rows(
                        "SELECT operation_id, method, path, body FROM queue.action " +
                            "ORDER BY seq DESC LIMIT 1",
                    ) {
                        listOf(
                            it.getText(0),
                            it.getText(1),
                            it.getText(2),
                            if (it.isNull(3)) null else it.getBlob(3).decodeToString(),
                        )
                    }
                    .single()
            }
            val path =
                url.encodedPath.removePrefix("/api/v2") + (url.encodedQuery?.let { "?$it" } ?: "")
            val method = sent.route.substringBefore(" ")
            assertEquals(listOf(operation, method, path, sent.body.ifEmpty { null }), row)
        }
        assertEquals(
            "recording sends nothing",
            emptyList<FakeServer.Call>(),
            server.called("POST /sync/actions"),
        )
        val bodies = server.calls.joinToString("") { it.body }
        assertTrue("dates carry milliseconds: $bodies", "2027-01-15T08:00:00.123Z" in bodies)
        assertTrue("a0" in bodies)
        assertTrue(
            "the query is kept encoded",
            "?at=2027-01-15T08%3A00%3A00.123Z" in queued(replica, "path").last(),
        )
    }

    private suspend fun queued(replica: Replica, column: String) = replica.read { db ->
        db.rows("SELECT $column FROM queue.action ORDER BY seq") { it.getText(0) }
    }

    /** The batch carries each stored body with the values it was recorded with. */
    @Test
    fun aStoredBodyIsSentAsItWasRecorded() {
        val bodies =
            listOf(
                """{"a":{"b":[1,-2,0,9223372036854775807,-9223372036854775808]},"c":1.5,"d":1.0,"e":-0.25,"f":1e300,""" +
                    """"g":true,"h":false,"i":null,"j":"Grüße ☃ 😀 \"q\" \\ \/ \u0001","k":[],"l":{},"m":[[{"n":[null]}]],""" +
                    """"o":"2027-01-15T08:00:00.123Z","p":12345678901234567,"q":0.1,"r":-0.0,"s":1e-7}""",
                """[1,true,"x",null,2.5,{"a":false}]""",
                """{"itemIds":["${uid(1)}","${uid(2)}"],"watched":true,"at":"2027-01-15T08:00:00.123Z"}""",
            )
        for (body in bodies) {
            val action =
                SyncAction(
                    id = "a",
                    seq = 1,
                    operationId = "op",
                    method = SyncAction.Method.POST,
                    path = "/p",
                    actingProfileId = uid(1),
                    at = OffsetDateTime.ofInstant(NOW, ZoneOffset.UTC),
                    touched = emptyList(),
                    body = ActionQueue.body(body.toByteArray()),
                )
            val sent =
                Serializer.kotlinxSerializationJson.encodeToString(
                    SyncActionBatch.serializer(),
                    SyncActionBatch("1", listOf(action)),
                )
            assertEquals(
                body,
                value(Json.parseToJsonElement(body)),
                value(
                    Json.parseToJsonElement(sent)
                        .jsonObject
                        .getValue("actions")
                        .jsonArray[0]
                        .jsonObject
                        .getValue("body"),
                ),
            )
        }
    }

    /** [json] with each number as its exact value, which the client may spell another way. */
    private fun value(json: JsonElement): Any? =
        when (json) {
            is JsonObject -> json.mapValues { value(it.value) }
            is JsonArray -> json.map(::value)
            JsonNull -> null
            is JsonPrimitive ->
                if (json.isString || json.booleanOrNull != null) json.content
                else BigDecimal(json.content).stripTrailingZeros()
        }

    @Test
    fun theTouchedLimitIsTheSpecs() {
        assertEquals(ActionQueue.TOUCHED_LIMIT, Spec.maxItems("SyncAction", "touched"))
    }

    @Test
    fun theItemsLimitIsTheSpecs() {
        for ((name, field) in
            listOf(
                "WatchStateBatchInput" to "itemIds",
                "AudienceBatchInput" to "itemIds",
                "PlaylistEntriesInput" to "entries",
            )) {
            assertEquals("$name.$field", ActionQueue.ITEMS_LIMIT, Spec.maxItems(name, field))
        }
    }

    @Test
    fun theBatchLimitIsTheSpecs() {
        assertEquals(ActionQueue.BATCH_LIMIT, Spec.maxItems("SyncActionBatch", "actions"))
    }

    /** The server replays only what the spec marks; the app names each operation it queues. */
    @Test
    fun everyOperationTheAppQueuesIsReplayable() {
        val named =
            Spec.root
                .resolve("app/src/main/kotlin")
                .walk()
                .filter { it.extension == "kt" }
                .flatMap { file ->
                    Regex("""\bact\(\s*"(\w+)"""").findAll(file.readText()).map {
                        it.groupValues[1]
                    }
                }
                .toSet()
        assertTrue("the app queues ${named.size} operations", named.size >= 5)
        // Each that playlist, favorite, friend, offer, station and YouTube writes queue, so none
        // drops
        // out.
        val lists =
            setOf(
                "createPlaylist",
                "replacePlaylist",
                "deletePlaylist",
                "addPlaylistEntry",
                "addPlaylistEntries",
                "replacePlaylistEntry",
                "removePlaylistEntry",
                "createPlaylistShare",
                "replacePlaylistShare",
                "deletePlaylistShare",
                "createPlaylistHouseholdShare",
                "replacePlaylistHouseholdShare",
                "deletePlaylistHouseholdShare",
                "putFavorite",
                "deleteFavorite",
                "sendFriendRequest",
                "deleteFriendRequest",
                "deleteFriend",
                "sendProfileOffer",
                "deleteProfileOffer",
                "createStation",
                "replaceStation",
                "deleteStation",
                "rescheduleStation",
                "putYouTubeChannelWatchState",
            )
        assertEquals(emptySet<String>(), lists - named)
        assertEquals(
            emptySet<String>(),
            named.filterNot { Spec.routes[it]?.replayable == true }.toSet(),
        )
    }
}
