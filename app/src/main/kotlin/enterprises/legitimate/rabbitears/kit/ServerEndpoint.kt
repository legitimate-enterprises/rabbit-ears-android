package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.Health
import java.net.URI
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient

/** Where the Rabbit Ears server is reached: scheme, host and port, no path. */
data class ServerEndpoint(val base: String) {
    /** The generated client's base path. */
    val api: String
        get() = "$base/api/v2"

    /** A server-relative path from the API, such as a subtitle sidecar, as an absolute URL. */
    fun resolve(path: String): String = URI(base + "/").resolve(path).toString()

    /**
     * What the last local check found. Shared by whatever holds this instance, and no part of the
     * endpoint's identity.
     */
    val home = HomeLink()

    /**
     * Whether this device is on the server's own network, by the address signed in at or by a local
     * check. The playback snapshot reports it as discovered locally.
     */
    val atHome: Boolean
        get() = isLocalNetwork || home.localBase != null

    /**
     * A stream's path as an absolute URL, at the server's own address once a check found one, else
     * where the server is reached now.
     */
    fun resolveStream(path: String): String =
        URI(home.stream(reached.base) + "/").resolve(path).toString()

    /** Whether the stream now playing was resolved at another address than one resolved now. */
    val streamMoved: Boolean
        get() = home.moved(reached.base)

    /**
     * Where the signed-in server at this address is reached now, which [ServerRoute] may have
     * moved; this address otherwise.
     */
    val reached: ServerEndpoint
        get() = ServerRoute.current?.takeIf { it.key == this }?.at ?: this

    val host: String
        get() = URI(base).host

    /** The port, stated or the scheme's own. */
    val port: Int
        get() = URI(base).port.takeIf { it != -1 } ?: if (encrypted) 443 else 80

    /** TLS at this host and port. */
    val tls: ServerEndpoint
        get() = ServerEndpoint("https://${authority()}")

    /** Plain http at this host and port. */
    val plain: ServerEndpoint
        get() = ServerEndpoint("http://${authority()}")

    private fun authority() =
        "${if (':' in host && !host.startsWith("[")) "[$host]" else host}:$port"

    /**
     * Runs a local check through [api], which is signed in, unless the address is already local or,
     * when not [force]d, the last check still stands: made on [path] within [HomeLink.STANDING_MS],
     * whatever it found. A check that fails for any reason means away from home.
     */
    suspend fun confirmHome(
        api: Api,
        path: PathFacts,
        force: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (isLocalNetwork || (!force && home.stands(path, nowMs))) return
        home.refresh(api, path, nowMs)
    }

    /**
     * What the Server field shows: the host, and the port only when it is not the one a check tries
     * unasked, 443 over TLS and [DEFAULT_PORT] over plain http.
     */
    val typed: String
        get() {
            val uri = URI(base)
            val port = uri.port.takeIf { it != -1 } ?: if (encrypted) 443 else 80
            return if (port == (if (encrypted) 443 else DEFAULT_PORT)) uri.host
            else "${uri.host}:$port"
        }

    /**
     * The server's answer here to a request for its health: the only request sent, with no
     * credential and no redirect followed, given up after [patienceMs].
     */
    suspend fun health(client: OkHttpClient, patienceMs: Long): Health =
        Api(
                this,
                null,
                client
                    .newBuilder()
                    .callTimeout(patienceMs, TimeUnit.MILLISECONDS)
                    .followRedirects(false)
                    .followSslRedirects(false)
                    .build(),
            )
            .call { system.getHealth() }

    val encrypted: Boolean
        get() = base.startsWith("https://")

    /** Whether [url] has this server's scheme, host and port. */
    fun serves(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val own = URI(base)
        fun port(of: URI) =
            of.port.takeIf { it != -1 } ?: if (of.scheme.equals("https", true)) 443 else 80
        return uri.scheme.equals(own.scheme, true) &&
            uri.host.equals(own.host, true) &&
            port(uri) == port(own)
    }

    /**
     * Whether only a local network reaches the address: localhost, mDNS `.local`, RFC 1918,
     * link-local or IPv6 unique local. A server found by NSD is local whatever this says.
     */
    val isLocalNetwork: Boolean
        get() {
            val host = URI(base).host.lowercase().removePrefix("[").removeSuffix("]")
            if (host == "localhost" || host.endsWith(".local")) return true
            if (':' in host)
                return host == "::1" ||
                    host.startsWith("fc") ||
                    host.startsWith("fd") ||
                    host.startsWith("fe80")
            val octets = host.split('.').map { it.toIntOrNull() ?: return false }
            if (octets.size != 4) return false
            val (a, b) = octets
            return a == 10 ||
                a == 127 ||
                (a == 192 && b == 168) ||
                (a == 169 && b == 254) ||
                (a == 172 && b in 16..31)
        }

    /**
     * Whether a password or token may be sent here: plain http is for a server on the local
     * network; anywhere else it would cross the internet in the clear.
     */
    val isSecure: Boolean
        get() = encrypted || isLocalNetwork

    companion object {
        const val DEFAULT_PORT = 8477

        /** Reads an address stored or given by a server: any http or https URL on it. */
        fun parse(url: String): ServerEndpoint? {
            val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return null
            val scheme = uri.scheme?.lowercase()
            val host = uri.host?.lowercase()
            if (scheme !in setOf("http", "https") || host.isNullOrEmpty()) return null
            return ServerEndpoint(
                if (uri.port == -1) "$scheme://$host" else "$scheme://$host:${uri.port}",
            )
        }

        /** A server NSD resolved, which reports a bare host and port. */
        fun of(host: String, port: Int): ServerEndpoint =
            ServerEndpoint("http://${if (':' in host) "[$host]" else host}:$port")
    }
}
