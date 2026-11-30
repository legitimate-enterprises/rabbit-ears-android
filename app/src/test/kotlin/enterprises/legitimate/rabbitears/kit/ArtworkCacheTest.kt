package enterprises.legitimate.rabbitears.kit

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.Collections
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ArtworkCacheTest {
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val asked = Collections.synchronizedList(mutableListOf<String>())
    private val dir = Files.createTempDirectory("artwork-cache").toFile()

    @After
    fun stop() {
        server.stop(0)
        dir.deleteRecursively()
    }

    private fun serve(cacheControl: String) {
        server.createContext("/") { exchange ->
            asked += exchange.requestURI.toString()
            exchange.responseHeaders.add("Cache-Control", cacheControl)
            exchange.responseHeaders.add("ETag", "\"w500/a.jpg\"")
            exchange.sendResponseHeaders(200, 3)
            exchange.responseBody.use { it.write("jpg".toByteArray()) }
        }
        server.start()
    }

    private fun api() =
        Api(ServerEndpoint("http://127.0.0.1:${server.address.port}"), "tok", Api.cached(dir))

    @Test
    fun anImageTheServerAllowsKeepingIsReadFromDiskTheSecondTimeAskedForAsNamed() {
        serve("private, max-age=31536000, immutable")
        val path = "/api/v2/artwork/w500/a.jpg"
        val before = api()
        val first = before.bytes(path)
        // A new Api, as after a restart, shares only the cache directory.
        before.http.cache!!.close()
        val again = api().bytes(path)
        assertEquals("jpg", String(first.body!!))
        assertEquals("jpg", String(again.body!!))
        assertEquals(listOf("/api/v2/artwork/w500/a.jpg"), asked)
    }

    @Test
    fun aChangedAddressIsAskedForAndAnUnchangedOneIsNot() {
        serve("private, max-age=31536000, immutable")
        val api = api()
        val before = "/api/v2/artwork/w500/a.jpg"
        val same = "/api/v2/artwork/w500/a.jpg"
        val changed = "/api/v2/artwork/w500/b.jpg"
        assertEquals(before, same)
        assertNotEquals(before, changed)
        api.bytes(before)
        api.bytes(same)
        api.bytes(changed)
        assertEquals(listOf("/api/v2/artwork/w500/a.jpg", "/api/v2/artwork/w500/b.jpg"), asked)
    }

    @Test
    fun anImageTheServerWantsRevalidatedIsAskedForAgainWithNoGeneration() {
        serve("private, max-age=0")
        val api = api()
        api.bytes("/api/v2/artwork/w500/a.jpg")
        api.bytes("/api/v2/artwork/w500/a.jpg")
        assertEquals(List(2) { "/api/v2/artwork/w500/a.jpg" }, asked)
    }
}
