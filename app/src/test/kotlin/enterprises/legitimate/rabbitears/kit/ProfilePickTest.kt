package enterprises.legitimate.rabbitears.kit

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ProfilePickTest {
    private val server = FakeServer()
    private val app = AppModel(MemoryCredentialStore(), "Pixel 9", server.http)

    private suspend fun signedIn(vararg profiles: String) {
        val me = Json.me(1, *profiles)
        server.on("POST /auth/sign-in", 201, """{"token":"t1","me":$me}""")
        app.signIn("192.168.1.20", "helga@example.com", "pw")
    }

    @Test
    fun aRefusalIsWhatABlockThrewAsAnAppErrorAndNeverACancellation() = runBlocking {
        assertNull(refusal {})
        assertSame(AppError.WrongPin, refusal { throw AppError.WrongPin })
        assertEquals("Something went wrong.", refusal { error("boom") }?.message)
        try {
            refusal { throw CancellationException("left the screen") }
            fail("cancellation was swallowed")
        } catch (_: CancellationException) {}
    }

    @Test
    fun aProfileWithAPinAsksForItBeforeAnythingIsSent() = runBlocking {
        signedIn(Json.account("1", "Helga", hasPin = true))
        assertSame(Picked.NeedsPin, app.pickProfile(app.profiles.single()))
        assertTrue(server.called("POST /profiles/1/unlock").isEmpty())
    }

    @Test
    fun aProfileWithoutOneIsChosenAtOnce() = runBlocking {
        signedIn(Json.account("1", "Helga"))
        server.on("POST /profiles/1/unlock", 204)
        assertSame(Picked.Done, app.pickProfile(app.profiles.single()))
        assertEquals(AppModel.Phase.Browsing, app.phase)
    }

    @Test
    fun aPinSetSinceTheListLoadedIsAskedFor() = runBlocking {
        signedIn(Json.account("1", "Helga"))
        server.error("POST /profiles/1/unlock", 403, "pin_required")
        assertSame(Picked.NeedsPin, app.pickProfile(app.profiles.single()))
    }

    @Test
    fun anyOtherRefusalIsShown() = runBlocking {
        signedIn(Json.account("1", "Helga"))
        server.error("POST /profiles/1/unlock", 401, "unauthorized")
        val picked = app.pickProfile(app.profiles.single())
        assertEquals(AppError.SignedOut.message, (picked as Picked.Refused).message)
    }

    @Test
    fun theHouseholdChoiceReadsAsTheTwoScreensShowIt() = runBlocking {
        val two = """"households":[{"id":"1","name":"Jo"},{"id":"7","name":"Mark"}]"""
        server.on("POST /auth/sign-in", 201, """{"token":"t1","me":${Json.me()},$two}""")
        server.on("POST /me/lock", 204)
        app.signIn("192.168.1.20", "jo@example.com", "pw")
        val (own, other) = app.households
        assertEquals("Jo’s household", own.title)
        assertEquals("Yours", app.householdSubtitle(own))
        assertEquals("Visiting", app.householdSubtitle(other))
        assertEquals("Which household is this TV in?", whichHouseholdTitle("TV"))
        assertEquals("Your choice will be remembered on this phone.", householdChoiceNote("phone"))

        server.error("PUT /me/household", 500, "internal", "Nope")
        assertEquals("Nope", app.chooseHouseholdOrMessage(other))
        assertEquals(AppModel.Phase.ChoosingHousehold, app.phase)
        assertNull(app.chooseHouseholdOrMessage(own))
        assertEquals(AppModel.Phase.ChoosingProfile, app.phase)
    }

    @Test
    fun theHouseholdLineNamesTheHouseholdOrSaysYours() = runBlocking {
        assertEquals("This tablet is in your household.", app.householdLine("tablet"))
        signedIn(Json.account("1", "Helga"))
        assertEquals("This TV is in Helga’s household.", app.householdLine("TV"))
    }
}
