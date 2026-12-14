package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.HomeRowSetting
import enterprises.legitimate.rabbitears.api.models.ProfilePreferences
import enterprises.legitimate.rabbitears.api.models.SkipSeconds
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The unknown case stands for a value this app lacks, and is never sent to the server. */
class OpenEnumsTest : ActionQueueCase() {
    private fun request(url: String, body: String? = null) =
        Request.Builder()
            .url(url)
            .apply { body?.let { post(it.toRequestBody("application/json".toMediaType())) } }
            .build()

    private val path = "http://media.example.com:8477/api/v2/profiles/1/preferences"

    @Test
    fun aBodyIsCarryingTheUnknownCaseOfAStringOrIntegerEnumAtAnyDepth() {
        assertTrue(OpenEnums.carries(request(path, """{"kind":"unknown_default_open_api"}""")))
        assertTrue(
            OpenEnums.carries(
                request(
                    path,
                    """{"rows":[{"kind":"next_up"},{"deep":{"kind":"unknown_default_open_api"}}]}""",
                ),
            ),
        )
        assertTrue(OpenEnums.carries(request(path, """{"skipForwardSeconds":11184809}""")))
    }

    @Test
    fun aKnownValueAndALookalikeAreNotCarrying() {
        assertFalse(
            OpenEnums.carries(request(path, """{"skipForwardSeconds":10,"kind":"next_up"}""")),
        )
        assertFalse(
            "a text or a longer number that holds the sentinel is not it",
            OpenEnums.carries(
                request(
                    path,
                    """{"name":"unknown_default_open_api again","a":"11184809","b":111848090}""",
                ),
            ),
        )
        assertFalse(OpenEnums.carries(request(path)))
    }

    @Test
    fun aPathOrQueryIsCarryingTheUnknownCase() {
        assertTrue(OpenEnums.carries(request("$path?scope=unknown_default_open_api")))
        assertTrue(OpenEnums.carries(request("$path/unknown_default_open_api")))
        assertFalse(OpenEnums.carries(request("$path?scope=all")))
    }

    @Test
    fun anOnlineCallCarryingTheUnknownCaseFailsBeforeTheNetwork() = runBlocking {
        val api = server.api()
        server.on("PUT /profiles/1/preferences", body = "{}")
        try {
            api.call {
                profiles.setProfilePreferences(
                    profileId = "1",
                    profilePreferences =
                        ProfilePreferences(
                            skipForwardSeconds = SkipSeconds.unknown_default_open_api,
                        ),
                )
            }
            fail("sent")
        } catch (e: OpenEnums.Unsent) {
            assertTrue(server.called("PUT /profiles/1/preferences").isEmpty())
        }
    }

    @Test
    fun aKnownValueIsSentAsItWas() = runBlocking {
        server.on("PUT /profiles/1/preferences", body = "{}")
        runCatching {
            server.api().call {
                profiles.setProfilePreferences(
                    profileId = "1",
                    profilePreferences = ProfilePreferences(skipForwardSeconds = SkipSeconds._30),
                )
            }
        }
        val body = server.called("PUT /profiles/1/preferences").single().body
        assertTrue(body, body.contains(""""skipForwardSeconds":30"""))
    }

    @Test
    fun aQueuedWriteCarryingTheUnknownCaseIsRefusedAndNothingIsKept() = runBlocking {
        val replica = replica()
        val queue = queue(replica)
        try {
            queue.setHomeRows(
                listOf(HomeRowSetting(HomeRowSetting.Kind.unknown_default_open_api, true)),
                uid(2),
            )
            fail("queued")
        } catch (e: OpenEnums.Unsent) {
            assertEquals(
                emptyList<Long>(),
                replica.read { db -> db.rows("SELECT seq FROM queue.action") { it.getLong(0) } },
            )
        }
    }
}
