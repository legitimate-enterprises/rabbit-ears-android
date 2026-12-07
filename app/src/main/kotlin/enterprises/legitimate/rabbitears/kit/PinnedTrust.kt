package enterprises.legitimate.rabbitears.kit

import android.annotation.SuppressLint
import java.net.Socket
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.Certificate
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSession
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedTrustManager
import javax.net.ssl.X509TrustManager
import okhttp3.OkHttpClient

/** Lowercase hex SHA-256 of [certificate]'s SubjectPublicKeyInfo DER: a server's pin. */
fun spkiSha256(certificate: Certificate): String =
    MessageDigest.getInstance("SHA-256").digest(certificate.publicKey.encoded).joinToString("") {
        "%02x".format(it)
    }

/**
 * Whether a TLS server at [host] and [port] presenting a leaf certificate with [pin] is trusted:
 * true or false decides it, null leaves it to the platform's chain and hostname checks.
 */
fun interface KeyCheck {
    fun trusts(host: String, port: Int, pin: String): Boolean?
}

/** A server's own key trusted alone: nothing else is asked of the certificate. */
fun pinned(pin: String) = KeyCheck { _, _, presented -> presented == pin }

/** A pinned host presented another key, as another machine at its address would. */
class PinMismatch(host: String?, port: Int) :
    CertificateException("$host:$port presented a key other than the server's")

/**
 * Trust on first use: the first key any server presents is recorded as [pin], and only it is
 * trusted after.
 */
class FirstKey : KeyCheck {
    @Volatile
    var pin: String? = null
        private set

    @Synchronized
    override fun trusts(host: String, port: Int, pin: String): Boolean =
        (this.pin ?: pin.also { this.pin = it }) == pin
}

/**
 * A client that trusts a TLS server as [check] decides, and as the platform does where it leaves
 * the decision. The hostname check is skipped exactly where [check] decides, since a server's own
 * certificate names no host.
 */
fun OkHttpClient.Builder.trusting(check: KeyCheck): OkHttpClient.Builder {
    val trust = PinnedTrust(check)
    return sslSocketFactory(trust.context.socketFactory, trust).hostnameVerifier(trust.hosts)
}

/** For [trusting]; one instance per client, so connections pool under its one factory. */
// Validation is never disabled: every host [check] leaves undecided goes to the platform's manager.
@SuppressLint("CustomX509TrustManager")
class PinnedTrust(
    private val check: KeyCheck,
    private val platform: X509TrustManager = platformTrust,
) : X509ExtendedTrustManager() {
    val context: SSLContext =
        SSLContext.getInstance("TLS").apply { init(null, arrayOf(this@PinnedTrust), null) }

    val hosts = HostnameVerifier { host, session ->
        val leaf = runCatching { session.peerCertificates.first() }.getOrNull()
        leaf != null &&
            check.trusts(host, session.peerPort, spkiSha256(leaf))
                ?: platformHosts.verify(host, session)
    }

    override fun checkServerTrusted(
        chain: Array<X509Certificate>,
        authType: String,
        socket: Socket,
    ) {
        val session: SSLSession? = (socket as? SSLSocket)?.handshakeSession
        decide(
            chain,
            session?.peerHost ?: socket.inetAddress?.hostAddress,
            session?.peerPort ?: socket.port,
        ) {
            (platform as? X509ExtendedTrustManager)?.checkServerTrusted(chain, authType, socket)
                ?: platform.checkServerTrusted(chain, authType)
        }
    }

    override fun checkServerTrusted(
        chain: Array<X509Certificate>,
        authType: String,
        engine: SSLEngine,
    ) =
        decide(chain, engine.peerHost, engine.peerPort) {
            (platform as? X509ExtendedTrustManager)?.checkServerTrusted(chain, authType, engine)
                ?: platform.checkServerTrusted(chain, authType)
        }

    /** With no host to look up, nothing is pinned. */
    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) =
        platform.checkServerTrusted(chain, authType)

    override fun checkClientTrusted(
        chain: Array<X509Certificate>,
        authType: String,
        socket: Socket,
    ) = platform.checkClientTrusted(chain, authType)

    override fun checkClientTrusted(
        chain: Array<X509Certificate>,
        authType: String,
        engine: SSLEngine,
    ) = platform.checkClientTrusted(chain, authType)

    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) =
        platform.checkClientTrusted(chain, authType)

    override fun getAcceptedIssuers(): Array<X509Certificate> = platform.acceptedIssuers

    private inline fun decide(
        chain: Array<X509Certificate>,
        host: String?,
        port: Int,
        platformCheck: () -> Unit,
    ) {
        val leaf = chain.firstOrNull() ?: throw CertificateException("No certificate presented")
        when (check.trusts(host.orEmpty(), port, spkiSha256(leaf))) {
            true -> {}
            false -> throw PinMismatch(host, port)
            null -> platformCheck()
        }
    }

    private companion object {
        val platformTrust: X509TrustManager by lazy {
            TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
                .apply { init(null as KeyStore?) }
                .trustManagers
                .filterIsInstance<X509TrustManager>()
                .first()
        }

        val platformHosts: HostnameVerifier by lazy { OkHttpClient().hostnameVerifier }
    }
}
