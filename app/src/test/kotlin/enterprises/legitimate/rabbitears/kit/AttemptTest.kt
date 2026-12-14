package enterprises.legitimate.rabbitears.kit

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

class AttemptTest {
    private var shown: String? = "stale"

    @Test
    fun successClearsTheErrorAndReturnsTheValue() = runBlocking {
        assertEquals(7, attempt({ shown = it }) { 7 })
        assertNull(shown)
    }

    @Test
    fun failureShowsTheMessageAndReturnsNull() = runBlocking {
        shown = null
        assertNull(attempt({ shown = it }) { throw AppError.WrongPin })
        assertEquals("Wrong PIN.", shown)
    }

    @Test
    fun aFourOhOneMeansSignedOut() = runBlocking {
        val server = FakeServer()
        server.error("GET /me", 401, "unauthorized")
        attempt({ shown = it }) { server.api().auth.getMe() }
        assertEquals("Signed out.", shown)
    }

    @Test
    fun cancellationIsNotAnErrorAndLeavesTheErrorAlone() = runBlocking {
        try {
            attempt({ shown = it }) { throw CancellationException("left the screen") }
            fail("cancellation was swallowed")
        } catch (_: CancellationException) {}
        assertEquals("stale", shown)
    }

    @Test
    fun aCallerMayWordTheFailureItself() = runBlocking {
        attempt({ shown = it }, { "from the field" }) { throw AppError.WrongPin }
        assertEquals("from the field", shown)
    }
}
