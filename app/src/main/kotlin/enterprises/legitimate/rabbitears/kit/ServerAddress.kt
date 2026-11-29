package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.Health
import enterprises.legitimate.rabbitears.kit.AppError.NoServer
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import okhttp3.OkHttpClient

/**
 * What a person types in the Server field, tidied: the host, and a port only when one other than
 * TLS's own was typed. A scheme, path or query typed or pasted with it is dropped.
 */
data class ServerAddress(val host: String, val port: Int? = null) {
    val text: String
        get() = if (port == null) host else "$host:$port"

    val https: ServerEndpoint
        get() = ServerEndpoint("https://$text")

    /** Plain http is tried at the server's own port unless one was typed; 80 must be typed. */
    val http: ServerEndpoint
        get() =
            ServerEndpoint(
                if (port == 80) "http://$host"
                else "http://$host:${port ?: ServerEndpoint.DEFAULT_PORT}",
            )

    /** Whether a check of this address can end at [endpoint]. */
    fun reaches(endpoint: ServerEndpoint): Boolean = endpoint == https || endpoint == http

    /**
     * Finds the server here, sending nothing but requests for its health and following no redirect:
     * over TLS first, then, unless [tlsOnly] or the name does not exist, over plain http. Plain
     * http is an answer only on the local network, where it waits for the person's opt-in; on a
     * public host it only tells no secure connection apart from no server. A server found on the
     * local network is found at its https public address instead once that answers its own check.
     *
     * @throws NoServer when there is no server to use, by the kind of failure TLS met.
     */
    suspend fun find(client: OkHttpClient, tlsOnly: Boolean = false): ServerCheck {
        val quick =
            client
                .newBuilder()
                .callTimeout(PATIENCE_MS, TimeUnit.MILLISECONDS)
                .followRedirects(false)
                .followSslRedirects(false)
                .build()
        val why =
            try {
                val secure = health(https, quick)
                return public(https, secure, quick) ?: ServerCheck(https, secure.name)
            } catch (e: NoServer) {
                e
            }
        if (why.kind == NoServer.Kind.NotFound || tlsOnly) throw why
        val plain =
            try {
                health(http, quick)
            } catch (_: NoServer) {
                throw why
            }
        if (!http.isLocalNetwork) throw NoServer(NoServer.Kind.NoSecureConnection, text)
        return public(http, plain, quick) ?: ServerCheck(http, plain.name, allowed = false)
    }

    /** Null keeps [found]: it is not local, it reports no https public address, or that fails. */
    private suspend fun public(
        found: ServerEndpoint,
        at: Health,
        client: OkHttpClient,
    ): ServerCheck? {
        if (!found.isLocalNetwork || at.publicUrl?.scheme?.lowercase() != "https") return null
        val public = parse(at.publicUrl.toString())?.https?.takeIf { it != found } ?: return null
        val answer =
            try {
                health(public, client)
            } catch (_: NoServer) {
                return null
            }
        return ServerCheck(public, answer.name)
    }

    private suspend fun health(endpoint: ServerEndpoint, client: OkHttpClient): Health =
        try {
            Api(endpoint, null, client).call { system.getHealth() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw NoServer(NoServer.Kind.of(e), text)
        }

    private val Health.name: String?
        get() = serverName?.takeIf { it.isNotBlank() }

    companion object {
        private const val PATIENCE_MS = 5_000L

        fun parse(input: String): ServerAddress? {
            val text = input.trim()
            if (text.isEmpty() || text.any { it.isWhitespace() }) return null
            val uri =
                runCatching { URI(if ("://" in text) text else "https://$text") }.getOrNull()
                    ?: return null
            val host = uri.host?.lowercase()
            if (uri.scheme?.lowercase() !in setOf("http", "https") || host.isNullOrEmpty())
                return null
            return ServerAddress(host, uri.port.takeIf { it != -1 && it != 443 })
        }
    }
}

/**
 * The server a check found: where it answers, what it calls itself, and whether this device may
 * send it a credential, which over plain http waits for the person's opt-in.
 */
data class ServerCheck(
    val endpoint: ServerEndpoint,
    val name: String?,
    val allowed: Boolean = true,
)
