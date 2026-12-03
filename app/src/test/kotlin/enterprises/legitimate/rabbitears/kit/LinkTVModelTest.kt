package enterprises.legitimate.rabbitears.kit

import java.time.OffsetDateTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Link a TV, as the web's /link: the code a TV shows, the device behind it, then link or cancel.
 */
class LinkTVModelTest {
    private val server = FakeServer()
    private val asked = OffsetDateTime.parse("2026-12-03T10:00:00Z")

    private fun model() = LinkTVModel(server.api())

    private fun preview(home: Boolean = true) =
        """{"deviceName":"Living Room TV","platform":"tvos","fromHomeNetwork":$home,""" +
            """"createdAt":"2026-12-03T10:00:00Z","modifiedAt":"2026-12-03T10:00:00Z",""" +
            """"expiresAt":"2026-12-03T10:10:00Z"}"""

    private fun found(link: LinkTVModel) = (link.state as? LinkTVModel.State.Found)?.preview

    @Test
    fun theCodeIsTypedAsTheTVShowsIt() {
        val link = model()
        link.enter("7kq4 mn")
        assertEquals("7KQ4-MN", link.code)
        assertFalse(link.complete)
        link.enter("7kq4-mnp2x")
        assertEquals("7KQ4-MNP2", link.code)
        assertTrue(link.complete)
    }

    @Test
    fun aWholeCodeShowsTheDeviceBehindIt() = runBlocking {
        server.on("GET /link/7KQ4-MNP2", body = preview())
        val link = model()
        link.enter("7KQ4")
        link.look()
        assertTrue("half a code is not asked about", server.calls.isEmpty())
        link.enter("7KQ4MNP2")
        link.look()
        val device = found(link)!!
        assertEquals("Living Room TV", device.deviceName)
        assertEquals("Apple TV", LinkTVModel.platform(device.platform))
        assertEquals(
            "Asked to sign in a moment ago",
            LinkTVModel.asked(device, asked.plusSeconds(30)),
        )
        assertEquals(
            "Asked to sign in 1 minute ago",
            LinkTVModel.asked(device, asked.plusSeconds(61)),
        )
        assertEquals(
            "Asked to sign in 2 hours ago",
            LinkTVModel.asked(device, asked.plusSeconds(7200)),
        )
        assertEquals(
            "The code expires in 9 minutes.",
            LinkTVModel.expires(device, asked.plusSeconds(61)),
        )
        assertEquals("The code has expired.", LinkTVModel.expires(device, asked.plusSeconds(600)))
        assertNull(link.warning)
        assertNull(link.error)
    }

    @Test
    fun aDeviceAskingFromOutsideTheHomeNetworkIsWarnedOf() = runBlocking {
        server.on("GET /link/7KQ4-MNP2", body = preview(home = false))
        val link = model()
        link.enter("7KQ4-MNP2")
        link.look()
        assertEquals(
            "This device asked from outside your home network. Link it only if it is a TV you " +
                "are setting up yourself right now.",
            link.warning,
        )
    }

    @Test
    fun linkingApprovesTheCode() = runBlocking {
        server.on("GET /link/7KQ4-MNP2", body = preview())
        server.on(
            "POST /link/7KQ4-MNP2/approve",
            body =
                """{"id":"${uid(5)}","code":"7KQ4-MNP2","deviceName":"Living Room TV",""" +
                    """"platform":"tvos","status":"approved","expiresAt":"2026-12-03T10:10:00Z",""" +
                    """"createdAt":"2026-12-03T10:00:00Z","modifiedAt":"2026-12-03T10:02:00Z"}""",
        )
        val link = model()
        link.enter("7KQ4-MNP2")
        link.look()
        link.decide(true, "Avery")
        assertEquals(
            LinkTVModel.State.Done(
                "TV linked",
                "Living Room TV will sign in to Avery’s household.",
            ),
            link.state,
        )
        assertEquals(1, server.called("POST /link/7KQ4-MNP2/approve").size)
    }

    @Test
    fun cancelDeniesTheCode() = runBlocking {
        server.on("GET /link/7KQ4-MNP2", body = preview())
        server.on("POST /link/7KQ4-MNP2/deny", 204)
        val link = model()
        link.enter("7KQ4-MNP2")
        link.look()
        link.decide(false, "Avery")
        assertEquals(
            LinkTVModel.State.Done("Not linked", "Living Room TV was not signed in."),
            link.state,
        )
        assertEquals(1, server.called("POST /link/7KQ4-MNP2/deny").size)
    }

    private suspend fun looked(status: Int, code: String): LinkTVModel {
        server.error("GET /link/7KQ4-MNP2", status, code)
        return model().also {
            it.enter("7KQ4-MNP2")
            it.look()
        }
    }

    @Test
    fun theServersRefusalsSayWhatToDo() = runBlocking {
        val gone = looked(404, "not_found")
        assertEquals(LinkTVModel.State.Entering, gone.state)
        assertEquals(
            "That code is unknown, has expired or was already used. Check the code on the TV or " +
                "ask it for a new one.",
            gone.error,
        )
        assertEquals(
            "Too many tries. Wait a few minutes and try again.",
            looked(429, "too_many_requests").error,
        )
        assertEquals("Signed out.", looked(401, "unauthorized").error)
        assertEquals(LinkTVModel.State.NeedsAdult, looked(403, "forbidden").state)
        assertEquals(
            "Only the adult who signed in on this device can link a TV. Switch to their profile " +
                "first.",
            LinkTVModel.NEEDS_ADULT,
        )
    }

    @Test
    fun aRefusedDecisionLeavesTheDeviceToTryAgain() = runBlocking {
        server.on("GET /link/7KQ4-MNP2", body = preview())
        server.error("POST /link/7KQ4-MNP2/approve", 429, "too_many_requests")
        val link = model()
        link.enter("7KQ4-MNP2")
        link.look()
        link.decide(true, "Avery")
        assertNotNull(found(link))
        assertEquals("Too many tries. Wait a few minutes and try again.", link.error)
        assertFalse(link.deciding)
    }

    @Test
    fun anAnswerForACodeEditedSinceIsDropped() = runBlocking {
        server.on("GET /link/7KQ4-MNP2", body = preview())
        val link = model()
        link.enter("7KQ4-MNP2")
        server.before = { link.enter("7KQ4-MNP") }
        link.look()
        assertEquals(LinkTVModel.State.Entering, link.state)
        assertEquals("7KQ4-MNP", link.code)
    }
}
