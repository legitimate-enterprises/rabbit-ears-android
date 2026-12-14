package enterprises.legitimate.rabbitears.kit

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerCheckerTest {
    private val server = FakeServer()
    private val app = AppModel(MemoryCredentialStore(), "Pixel 9", server.http)
    private val scope = CoroutineScope(Dispatchers.Default)
    private val text = mutableListOf<String>()
    private val checker = ServerChecker(app, scope) { text += it }

    private fun health(name: String) =
        """{"status":"ok","version":"1.0.0","setupRequired":false,"passwordReset":false,""" +
            """"serverName":"$name"}"""

    private fun stands(origin: String, name: String = "Home Media") {
        server.respond = {
            if (
                it.url.toString().substringBefore("/api/") == origin &&
                    it.url.encodedPath.endsWith("/health")
            )
                200 to health(name)
            else throw java.net.ConnectException("Connection refused")
        }
    }

    private fun checks() = server.called("GET /health")

    @Test
    fun aCheckTidiesTheFieldThenShowsWhereTheServerWasFound() = runBlocking {
        stands("https://media.example.com")
        val found = checker.look("  https://Media.Example.com/admin ")
        assertEquals(listOf("media.example.com", "media.example.com"), text)
        assertEquals(found, checker.chosen)
        assertNull(checker.asking)
        assertNull(checker.error)
    }

    @Test
    fun aServerOnPlainHttpWaitsForTheOptInAndConnectingChoosesIt() = runBlocking {
        stands("http://media.example.com:8477")
        assertNull(checker.look("media.example.com"))
        val asked = checker.asking!!
        assertNull(checker.chosen)
        checker.connect(asked)
        assertEquals(true, checker.chosen?.allowed)
        assertNull(checker.asking)
    }

    @Test
    fun aFailedCheckKeepsItsErrorUntilTheAddressIsEdited() = runBlocking {
        stands("https://elsewhere.example.com")
        assertNull(checker.look("media.example.com"))
        assertTrue(checker.error?.aboutServer == true)
        checker.error = AppError.WrongCredentials
        checker.edit("media.example.com")
        assertEquals(AppError.WrongCredentials, checker.error)
        checker.error = AppError.BadServer
        checker.edit("media.example.co")
        assertNull(checker.error)
    }

    @Test
    fun aBlankOrAlreadyCheckedAddressIsNotChecked() = runBlocking {
        stands("https://media.example.com")
        checker.check("  ")
        assertFalse(checker.checking)
        checker.look("media.example.com")
        val before = checks().size
        checker.check("media.example.com")
        assertFalse(checker.checking)
        assertEquals(before, checks().size)
        checker.edit("media.example.com")
        assertNull(checker.chosen)
    }

    @Test
    fun aSecondCheckWhileOneRunsIsIgnored() = runBlocking {
        stands("https://media.example.com")
        val held = CountDownLatch(1)
        val reached = CountDownLatch(1)
        server.before = {
            reached.countDown()
            held.await(5, TimeUnit.SECONDS)
        }
        checker.check("media.example.com")
        assertTrue(reached.await(5, TimeUnit.SECONDS))
        assertTrue(checker.checking)
        checker.check("media.example.com")
        held.countDown()
        checker.running?.join()
        assertEquals(1, checks().size)
        assertFalse(checker.checking)
    }

    @Test
    fun editingWhileACheckRunsDropsItsAnswer() = runBlocking {
        stands("https://media.example.com")
        val held = CountDownLatch(1)
        val reached = CountDownLatch(1)
        server.before = {
            reached.countDown()
            held.await(5, TimeUnit.SECONDS)
        }
        checker.check("media.example.com")
        assertTrue(reached.await(5, TimeUnit.SECONDS))
        val stale = checker.running
        checker.edit("media.example.co")
        assertFalse(checker.checking)
        held.countDown()
        stale?.join()
        assertNull(checker.chosen)
        assertNull(checker.asking)
        assertEquals("media.example.co", text.last())
    }

    @Test
    fun thePlainHttpWarningNamesTheServerAndThisDevice() {
        val found = ServerCheck(ServerEndpoint("http://192.168.1.20:8477"), "Home Media", false)
        assertEquals(
            "Home Media at 192.168.1.20 answers only over plain HTTP. Anyone on the network " +
                "between this TV and it could read your password and see what you watch.",
            found.plainWarning("TV"),
        )
        assertTrue(found.copy(name = null).plainWarning("phone").startsWith("The server at "))
    }
}
