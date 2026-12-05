package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.kit.AppModel.Phase
import enterprises.legitimate.rabbitears.kit.LaunchStage.Account
import enterprises.legitimate.rabbitears.kit.LaunchStage.Home
import enterprises.legitimate.rabbitears.kit.LaunchStage.Loading
import enterprises.legitimate.rabbitears.kit.LaunchStage.Opening
import enterprises.legitimate.rabbitears.kit.LaunchStage.Profile
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a launch of the app model says to its splash, and when the splash comes back. */
class LaunchReportsTest {
    private val server = FakeServer()
    private val store = MemoryCredentialStore()
    private val launching = LaunchProgress(row = 10, settle = 0, bare = 20)
    private val app = AppModel(store, "Pixel 9", server.http, launching = launching)

    private fun stages() = launching.steps.rows.map { it.stage }

    private suspend fun lifted() {
        repeat(400) {
            if (!launching.covering) return
            delay(5)
        }
        assertFalse("the splash lifted", launching.covering)
    }

    private fun signedIn() {
        store.server = "http://192.168.1.20:8477"
        store.token = "t1"
    }

    @Test
    fun theFirstLaunchShowsTheBrandAloneBeforeSignIn() = runBlocking {
        assertTrue("up from the first frame", launching.covering)
        app.restore()
        assertEquals(Phase.SignedOut, app.phase)
        assertEquals(emptyList<LaunchStage>(), stages())
        lifted()
    }

    @Test
    fun aRelaunchChecksTheAccountAndGoesOnCoveringBrowsingUntilHomeIsReady() = runBlocking {
        signedIn()
        server.on("GET /me", body = Json.me())
        app.restore()
        assertEquals(Phase.Browsing, app.phase)
        assertEquals(listOf(Opening, Account, Loading, Home), stages())
        delay(100)
        assertTrue("Home has not said it is ready", launching.covering)
        launching.handOff()
        lifted()
    }

    @Test
    fun aLockedDeviceOpensTheRememberedProfile() = runBlocking {
        signedIn()
        server.on("GET /me", body = Json.me().dropLast(1) + ""","locked":true}""")
        server.on("POST /profiles/1/unlock", 204)
        app.restore()
        assertEquals(Phase.Browsing, app.phase)
        assertEquals(listOf(Opening, Account, Profile, Loading, Home), stages())
    }

    @Test
    fun aServerOutOfReachHandsOffToItsScreen() = runBlocking {
        signedIn()
        server.on("GET /me", 503, "")
        app.restore()
        assertEquals(Phase.Unreachable, app.phase)
        assertEquals(listOf(Opening, Account), stages())
        lifted()
    }

    @Test
    fun pickingAProfileBringsTheSplashBackWhileHomeLoads() = runBlocking {
        signedIn()
        store.setProfileMemory("http://192.168.1.20:8477/1", ProfileMemory(remember = false))
        server.on("GET /me", body = Json.me())
        server.on("POST /me/lock", 204)
        app.restore()
        assertEquals(Phase.ChoosingProfile, app.phase)
        lifted()

        server.on("POST /profiles/1/unlock", 204)
        app.choose(app.profiles.single())
        assertTrue(launching.covering)
        assertEquals(listOf(Loading, Home), stages())
        assertEquals(0, launching.steps.ticked)
    }
}
