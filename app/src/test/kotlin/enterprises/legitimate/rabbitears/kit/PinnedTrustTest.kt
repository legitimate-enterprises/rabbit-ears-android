package enterprises.legitimate.rabbitears.kit

import java.io.IOException
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PinnedTrustTest {
    private val servers = mutableListOf<TlsServer>()

    private fun serving(fixture: String) =
        TlsServer(fixture).also {
            it.routes["GET /health"] = 200 to HEALTH
            servers += it
        }

    @After
    fun tearDown() {
        servers.forEach { it.close() }
        ServerRoute.current = null
    }

    private fun get(client: OkHttpClient, port: Int): Int =
        client
            .newCall(Request.Builder().url("https://127.0.0.1:$port/api/v2/health").build())
            .execute()
            .use { it.code }

    @Test
    fun thePinIsTheSha256OfTheSubjectPublicKeyInfoForEachKeyType() {
        for ((fixture, pin) in TlsServer.FIXTURE_PINS) assertEquals(
            fixture,
            pin,
            spkiSha256(TlsServer.certificate(fixture)),
        )
    }

    @Test
    fun thePinOfACertificateTheServerMadeIsTheSpkiSha256ItsMeNamed() {
        // server.pem is a 0.40.0 server's own certificate, kept with the pin its Me.serverKey
        // named.
        assertEquals(
            "d50a01e4c27a1ea9a9b5f0b68cc5610df29fca96b3145645b3db49e34c080744",
            spkiSha256(TlsServer.certificate("server")),
        )
    }

    @Test
    fun theRightPinIsTrustedWhateverTheCertificateNames() {
        for (fixture in TlsServer.FIXTURE_PINS.keys) {
            val server = serving(fixture)
            val client = OkHttpClient.Builder().trusting(pinned(server.pin)).build()
            assertEquals(fixture, 200, get(client, server.port))
        }
    }

    @Test
    fun anotherKeyIsRefusedAsAPinMismatchThatRediscoveryTakesAsATrigger() {
        val server = serving("p384")
        val client =
            OkHttpClient.Builder()
                .trusting(pinned(TlsServer.FIXTURE_PINS.getValue("rsa2048")))
                .build()
        val error = runCatching { get(client, server.port) }.exceptionOrNull()
        assertTrue("$error", error is IOException)
        assertTrue("$error", generateSequence(error) { it.cause }.any { it is PinMismatch })
        assertTrue(ServerRoute.triggers(error!!))
        assertTrue(server.seen.isEmpty())
    }

    @Test
    fun anUnpinnedHostIsLeftToThePlatformWhichRefusesASelfSignedCertificate() {
        val server = serving("p384")
        val client = OkHttpClient.Builder().trusting { _, _, _ -> null }.build()
        val error = runCatching { get(client, server.port) }.exceptionOrNull()
        assertTrue("$error", error is SSLHandshakeException)
        assertFalse(generateSequence(error) { it.cause }.any { it is PinMismatch })
        assertTrue(server.seen.isEmpty())
    }

    @Test
    fun theFirstKeyPresentedIsRecordedAndOnlyItIsTrustedAfter() {
        val first = serving("p384")
        val other = serving("rsa2048")
        val key = FirstKey()
        val client = OkHttpClient.Builder().trusting(key).build()
        assertNull(key.pin)
        assertEquals(200, get(client, first.port))
        assertEquals(first.pin, key.pin)
        assertTrue(runCatching { get(client, other.port) }.isFailure)
        assertEquals(first.pin, key.pin)
    }

    @Test
    fun overTheWireTheSignedInClientCarriesTheTokenOnlyOverTlsWithTheServersKey() = runBlocking {
        val server = serving("p384")
        val key = ServerEndpoint("http://127.0.0.1:${server.port}")
        ServerRoute.current = ServerRoute(key, serverId = SERVER_ID, pin = server.pin)
        val health = Api(key, "t1").call { system.getHealth() }
        assertEquals(SERVER_ID, health.serverId)
        assertEquals(listOf("GET /health Bearer t1"), server.seen.toList())

        // Another key at the address is refused before the token leaves.
        val impostor = serving("rsa2048")
        val moved = ServerEndpoint("http://127.0.0.1:${impostor.port}")
        ServerRoute.current = ServerRoute(moved, serverId = SERVER_ID, pin = server.pin)
        assertTrue(runCatching { Api(moved, "t1").call { system.getHealth() } }.isFailure)
        assertTrue(impostor.seen.isEmpty())

        // A token-free request to the pinned address is left to the platform, which refuses it.
        ServerRoute.current = ServerRoute(key, serverId = SERVER_ID, pin = server.pin)
        val unsigned = runCatching { Api(key.tls, null).call { system.getHealth() } }
        assertTrue(
            "${unsigned.exceptionOrNull()}",
            unsigned.exceptionOrNull() is SSLHandshakeException,
        )
        assertEquals(1, server.seen.size)
    }

    companion object {
        const val SERVER_ID = "01a251d4-6613-7b27-a7b0-3f7f994e167a"
        const val HEALTH =
            """{"status":"ok","version":"0.40.0","setupRequired":false,"passwordReset":false,""" +
                """"serverName":"Den","serverId":"$SERVER_ID"}"""
    }
}
