package enterprises.legitimate.rabbitears.kit

import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import java.net.InetSocketAddress
import java.security.KeyFactory
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import java.util.Collections
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

/**
 * An HTTPS server on loopback presenting a fixture certificate from `tls/`, as a Rabbit Ears server
 * presents its own: no host named, its own authority. Routes are "METHOD /path" under /api/v2; each
 * request is recorded with its Authorization header.
 */
class TlsServer(fixture: String) : AutoCloseable {
    val pin: String = FIXTURE_PINS.getValue(fixture)
    val routes = Collections.synchronizedMap(mutableMapOf<String, Pair<Int, String>>())
    val seen: MutableList<String> = Collections.synchronizedList(mutableListOf())

    private val server =
        HttpsServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            httpsConfigurator = HttpsConfigurator(context(fixture))
            createContext("/") { exchange ->
                val route =
                    "${exchange.requestMethod} ${exchange.requestURI.path.removePrefix("/api/v2")}"
                seen += "$route ${exchange.requestHeaders.getFirst("Authorization")}"
                val (status, body) =
                    routes[route] ?: (404 to """{"code":"not_found","message":"no"}""")
                val bytes = body.toByteArray()
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(
                    status,
                    if (bytes.isEmpty()) -1 else bytes.size.toLong(),
                )
                if (bytes.isNotEmpty()) exchange.responseBody.write(bytes)
                exchange.close()
            }
            start()
        }

    val port: Int
        get() = server.address.port

    override fun close() = server.stop(0)

    companion object {
        /**
         * Each fixture's pin, as the server computes it (Go: SHA-256 of RawSubjectPublicKeyInfo).
         */
        val FIXTURE_PINS =
            mapOf(
                "p384" to "c57c61289a1cf8121e656b2df0700e91d30ff1fba6b8a46ec2bba3075fbbb0a9",
                "rsa2048" to "ccab83553cdad1134827e52f3218aa862d5e3a9b95251d181284ee9f25c78184",
            )

        fun certificate(fixture: String) =
            CertificateFactory.getInstance("X.509")
                .generateCertificate(resource("$fixture.pem").byteInputStream())

        private fun resource(name: String) =
            TlsServer::class.java.getResource("/tls/$name")!!.readText()

        private fun context(fixture: String): SSLContext {
            val der =
                Base64.getMimeDecoder()
                    .decode(
                        resource("$fixture.key")
                            .lines()
                            .filter { !it.startsWith("-----") }
                            .joinToString(""),
                    )
            val algorithm = if (fixture.startsWith("rsa")) "RSA" else "EC"
            val key = KeyFactory.getInstance(algorithm).generatePrivate(PKCS8EncodedKeySpec(der))
            val store =
                KeyStore.getInstance("PKCS12").apply {
                    load(null)
                    setKeyEntry("server", key, CharArray(0), arrayOf(certificate(fixture)))
                }
            val keys = KeyManagerFactory.getInstance("SunX509").apply { init(store, CharArray(0)) }
            return SSLContext.getInstance("TLS").apply { init(keys.keyManagers, null, null) }
        }
    }
}
