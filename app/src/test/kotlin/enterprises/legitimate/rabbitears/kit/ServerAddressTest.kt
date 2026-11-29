package enterprises.legitimate.rabbitears.kit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerAddressTest {
    private fun tidied(input: String) = ServerAddress.parse(input)?.text

    @Test
    fun keepsTheHostOfWhateverIsTypedOrPasted() {
        assertEquals("media.example.com", tidied("media.example.com"))
        assertEquals("media.example.com", tidied("https://media.example.com/"))
        assertEquals("media.example.com", tidied("http://media.example.com"))
        assertEquals("media.example.com", tidied("Media.Example.com:443 "))
        assertEquals("media.example.com", tidied("https://media.example.com/join/7KQ4-MNP2"))
        assertEquals("media.example.com", tidied("media.example.com/some/page?x=1"))
        assertEquals("[fd00::1]", tidied("[fd00::1]"))
    }

    @Test
    fun keepsAPortOnlyWhenOneOtherThanTheSecureOneIsTyped() {
        assertEquals("media.example.com:8443", tidied("media.example.com:8443"))
        assertEquals("192.168.1.20:8477", tidied("192.168.1.20:8477"))
        assertEquals("media.example.com:80", tidied("http://media.example.com:80/"))
        assertNull(ServerAddress.parse("media.example.com")?.port)
    }

    @Test
    fun whatIsNotAnAddressIsRefused() {
        for (text in
            listOf(
                "",
                "  ",
                "my server",
                "ftp://media.example.com",
                "https://",
                ":8477",
            )) assertNull(text, ServerAddress.parse(text))
    }

    @Test
    fun triesTlsAtTheSecurePortAndPlainHttpAtTheServersOwn() {
        val bare = ServerAddress.parse("media.example.com")!!
        assertEquals("https://media.example.com", bare.https.base)
        assertEquals("http://media.example.com:8477", bare.http.base)
        val ported = ServerAddress.parse("http://192.168.1.20:80")!!
        assertEquals("https://192.168.1.20:80", ported.https.base)
        assertEquals("http://192.168.1.20", ported.http.base)
    }

    @Test
    fun theFieldShowsTheHostAndAPortOnlyWhenItIsNotTheDefault() {
        val shown =
            mapOf(
                "https://media.example.com" to "media.example.com",
                "https://media.example.com:8443" to "media.example.com:8443",
                "http://192.168.1.20:8477" to "192.168.1.20",
                "http://192.168.1.20:9000" to "192.168.1.20:9000",
                "http://nas.local" to "nas.local:80",
                "http://[fd00::1]:8477" to "[fd00::1]",
            )
        for ((base, text) in shown) {
            val endpoint = ServerEndpoint(base)
            assertEquals(base, text, endpoint.typed)
            assertTrue(base, ServerAddress.parse(endpoint.typed)!!.reaches(endpoint))
        }
        assertEquals("media.example.com", ServerEndpoint("https://media.example.com:443").typed)
    }
}
