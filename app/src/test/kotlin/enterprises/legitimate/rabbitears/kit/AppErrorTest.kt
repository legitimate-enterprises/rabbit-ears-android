package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.kit.AppError.NoServer.Kind
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerializationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AppErrorTest {
    @Test
    fun thePlainHttpWarningNamesTheServerAndItsAddress() {
        assertEquals(
            "Den at den.local:8080 answers only over plain HTTP. Anyone on the network between " +
                "this device and it could read your password and see what you watch.",
            AppError.NotEncrypted.warning("Den", "den.local:8080"),
        )
    }

    @Test
    fun anErrorNotWrittenForPeopleSaysSomethingWentWrong() {
        val decoding = SerializationException("Unexpected JSON token at offset 0: Expected '{'")
        assertEquals("Something went wrong.", AppError.from(decoding).message)
        assertSame(AppError.Unreachable, AppError.from(IOException("timeout")))
    }

    @Test
    fun aCancellationIsRethrownNotMappedToAnError() {
        val cancelled = CancellationException("left the screen")
        try {
            AppError.from(cancelled)
            fail("cancellation was mapped")
        } catch (e: CancellationException) {
            assertSame(cancelled, e)
        }
    }

    @Test
    fun onlyAnErrorAboutTheServerTypedShowsUnderItsField() {
        assertTrue(AppError.BadServer.aboutServer)
        assertTrue(AppError.Unreachable.aboutServer)
        assertTrue(AppError.NotEncrypted.aboutServer)
        assertTrue(AppError.NoServer(Kind.NotFound, "media.example.com").aboutServer)
        assertFalse(AppError.WrongCredentials.aboutServer)
        assertFalse(AppError.TokenNotKept.aboutServer)
        assertFalse(AppError("The server answered 500.").aboutServer)
    }

    @Test
    fun onlyAServerThatIsNotAnsweringOffersTryAgain() {
        fun offers(kind: Kind) = AppError.NoServer(kind, "media.example.com").offersTryAgain
        assertTrue(offers(Kind.NotAnswering))
        Kind.entries.filter { it != Kind.NotAnswering }.forEach { assertFalse(offers(it)) }
        assertFalse(AppError.BadServer.offersTryAgain)
        assertFalse(AppError.WrongCredentials.offersTryAgain)
    }

    @Test
    fun theAccountBoardsNameABareHostAndTheCurrentPassword() {
        assertEquals(
            "Enter a server address, such as media.example.com.",
            AppError.BadServer.message,
        )
        assertEquals("The current password is wrong.", AppError.WrongPassword.message)
    }

    @Test
    fun aFailedCheckIsSortedByWhatWentWrong() {
        assertEquals(Kind.NotFound, Kind.of(UnknownHostException("media.example.com")))
        assertEquals(Kind.NotAnswering, Kind.of(ConnectException("Connection refused")))
        assertEquals(Kind.NotAnswering, Kind.of(SocketTimeoutException("timeout")))
        assertEquals(Kind.NotAnswering, Kind.of(InterruptedIOException("timeout")))
        assertEquals(Kind.Certificate, Kind.of(SSLHandshakeException("Chain validation failed")))
        assertEquals(Kind.Certificate, Kind.of(SSLPeerUnverifiedException("Hostname not verified")))
        assertEquals(Kind.NotRabbitEars, Kind.of(SSLException("Unrecognized SSL message")))
        assertEquals(Kind.NotRabbitEars, Kind.of(SerializationException("Expected '{'")))
        assertEquals(Kind.NotRabbitEars, Kind.of(UnsupportedOperationException("redirect")))
    }

    @Test
    fun eachFailedCheckNamesTheHostInItsOwnWords() {
        fun words(kind: Kind) = AppError.NoServer(kind, "media.example.com").message
        assertEquals("Can’t find media.example.com. Check the spelling.", words(Kind.NotFound))
        assertEquals(
            "media.example.com isn’t answering. Check that the server is running and that this " +
                "device is online.",
            words(Kind.NotAnswering),
        )
        assertEquals(
            "The security certificate for media.example.com isn’t valid, so this connection " +
                "can’t be trusted. Nothing was sent.",
            words(Kind.Certificate),
        )
        assertEquals(
            "Something answered at media.example.com, but it isn’t a Rabbit Ears server.",
            words(Kind.NotRabbitEars),
        )
    }
}
