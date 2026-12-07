package enterprises.legitimate.rabbitears.kit

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Preferences' Household page: who is in the household, its rename, and its page on the web. */
class HouseholdTest {
    private val server = FakeServer()
    private val store = MemoryCredentialStore()
    private val app = AppModel(store, "Pixel 9", server.http)

    private fun household(name: String) =
        """{"id":"1","name":"$name","adultId":"1","createdAt":"${Json.T}","modifiedAt":"${Json.T}"}"""

    private suspend fun signedIn(me: String = Json.me(), health: String? = null) {
        store.server = "http://192.168.1.20:8477"
        store.token = "t1"
        server.on("GET /me", body = me)
        server.on("POST /me/lock", 204)
        health?.let { server.on("GET /health", body = it) }
        app.restore()
    }

    private fun health(public: String? = null) =
        """{"status":"ok","version":"1.0.0","setupRequired":false,"passwordReset":false""" +
            (public?.let { ""","publicUrl":"$it"""" } ?: "") +
            "}"

    @Test
    fun aRenameSendsTheTrimmedNameAndShowsTheNewOneEverywhere() = runBlocking {
        signedIn()
        server.on("PUT /household", body = household("The Hams"))
        server.on(
            "GET /me",
            body =
                Json.me()
                    .replace(""""name":"Helga","adultId"""", """"name":"The Hams","adultId""""),
        )
        app.renameHousehold("  The Hams \n")
        val body = server.called("PUT /household").single().body
        assertEquals("""{"name":"The Hams"}""", body)
        assertEquals("The Hams", app.householdName)
    }

    @Test
    fun aRefusedRenameSaysTheServersWords() = runBlocking {
        signedIn()
        server.error("PUT /household", 400, "bad_request", "Name is required.")
        val error = runCatching { app.renameHousehold("   ") }.exceptionOrNull()
        assertEquals("Name is required.", error?.message)
        assertEquals("Helga", app.householdName)
    }

    @Test
    fun theWebPageIsAtThePublicAddressWhenTheServerReportsOne() = runBlocking {
        signedIn(health = health(public = "https://media.example.com"))
        assertEquals("https://media.example.com/#/preferences/household", app.householdWebUrl)
    }

    @Test
    fun theWebPageIsAtTheConnectedAddressWithoutAPublicOne() = runBlocking {
        signedIn(health = health())
        assertEquals("http://192.168.1.20:8477/#/preferences/household", app.householdWebUrl)
    }

    @Test
    fun membersAreAdultsWithTheInvitedAndKidsLeavingOutTheRevoked() = runBlocking {
        signedIn(
            Json.me(
                1,
                Json.account("1", "Helga"),
                Json.account("2", "Gary", pending = true),
                Json.account("3", "Lou", kind = "kid"),
                Json.account("4", "Old", kind = "kid").dropLast(1) +
                    ""","revokedAt":"${Json.T}"}""",
                Json.account("5", "Ann"),
            ),
        )
        val members = app.householdMembers
        assertEquals(listOf("Helga", "Gary", "Ann"), members.adults.map { it.name })
        assertTrue(members.adults[1].pending)
        assertEquals(listOf("Lou"), members.kids.map { it.name })
    }
}
