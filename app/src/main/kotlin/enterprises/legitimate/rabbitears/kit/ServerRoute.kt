package enterprises.legitimate.rabbitears.kit

import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * Where the signed-in server is reached now. Token-carrying requests are addressed to [key], the
 * address signed in at, which also keys what this device keeps for the session; [send] takes each
 * one to [origin]. A server is its [serverId] and [pin]; its address is a hint:
 * - [stored] over https is a public address, trusted as the platform trusts it.
 * - [stored] over http with a [pin] is a LAN address: requests go over TLS at its host and port,
 *   trusted by the pin alone, and streams over plain http there.
 * - [stored] over http without a pin is a plain-http session the person opted in to.
 */
class ServerRoute(
    val key: ServerEndpoint,
    val stored: ServerEndpoint = key,
    val serverId: String? = null,
    val pin: String? = null,
    private val rediscovery: Rediscovery? = null,
    /** Told a LAN-only server's new address, which replaces the stored one. */
    private val moved: (ServerEndpoint) -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** Where the server answers now: [stored], or the LAN address rediscovery last found. */
    @Volatile
    var at: ServerEndpoint = stored
        private set

    private val pinned: Boolean
        get() = pin != null && !at.encrypted

    /** Where requests go now. */
    val origin: ServerEndpoint
        get() = if (pinned) at.tls else at

    /** The pin a TLS server at [host] and [port] must present, when that is where [origin] is. */
    fun pinFor(host: String, port: Int): String? = pin?.takeIf {
        pinned && bare(at.host) == bare(host) && at.port == port
    }

    private fun bare(host: String) = host.lowercase().removePrefix("[").removeSuffix("]")

    private val lock = Any()
    /** Counts finished rediscoveries, so a request knows whether one ran since it left. */
    @Volatile private var attempts = 0L
    private var found = false
    private var failedAt: Long? = null

    /**
     * Sends a request addressed to [key] to [origin]. Finding no server there, or another key
     * there, rediscovers the server, and the request is sent once more where it was found when it
     * surely never reached a server or is a read; any other failure, and every answer of any
     * status, is the caller's.
     */
    fun send(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (!key.serves(request.url.toString())) return chain.proceed(request)
        val tried = attempts
        try {
            return chain.proceed(toward(request))
        } catch (e: IOException) {
            if (!triggers(e) || !rediscover(tried)) throw e
            // A timeout may come after the server took the request, which a write must not repeat.
            if (request.method != "GET" && request.method != "HEAD" && timedOut(e)) throw e
            return chain.proceed(toward(request))
        }
    }

    private fun toward(request: Request): Request {
        val to = origin
        if (to == key) return request
        val url =
            request.url
                .newBuilder()
                .scheme(if (to.encrypted) "https" else "http")
                .host(bare(to.host))
                .port(to.port)
                .build()
        return request.newBuilder().url(url).build()
    }

    /**
     * Runs one rediscovery at a time. A request that left before the last one ended takes its
     * outcome instead of starting another, and after one that found nothing the next waits out
     * [RETRY_MS], so a burst of failing requests never loops.
     */
    private fun rediscover(tried: Long): Boolean =
        synchronized(lock) {
            if (attempts != tried) return found
            val rediscovery = rediscovery ?: return false
            val id = serverId ?: return false
            val pin = pin ?: return false
            failedAt?.let { if (clock() - it < RETRY_MS) return false }
            val next = runBlocking { rediscovery.find(id, pin, at.port) }
            found = next != null
            failedAt = if (found) null else clock()
            attempts++
            if (next != null) {
                at = next
                if (!stored.encrypted) moved(next)
            }
            found
        }

    /**
     * After rediscovery moved a public server to its LAN address, goes back to the public one once
     * it answers as this server. True when it did.
     */
    suspend fun returnToStored(http: OkHttpClient): Boolean {
        if (at == stored || !stored.encrypted || serverId == null) return false
        val health =
            try {
                stored.health(http, Rediscovery.PROBE_MS)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return false
            }
        if (health.serverId != serverId) return false
        at = stored
        return true
    }

    companion object {
        /** The signed-in server's route; one session at a time. */
        @Volatile var current: ServerRoute? = null

        /** How long after a rediscovery that found nothing the next may run. */
        const val RETRY_MS = 30_000L

        /**
         * Whether [error] means no server at the address, or another key there: refused, timed out,
         * no such name, no route, or a pin mismatch.
         */
        fun triggers(error: Throwable): Boolean =
            generateSequence(error) { it.cause }
                .any {
                    it is ConnectException ||
                        it is NoRouteToHostException ||
                        it is UnknownHostException ||
                        it is SocketTimeoutException ||
                        it is PinMismatch ||
                        (it is InterruptedIOException && it.message == "timeout")
                }

        private fun timedOut(error: Throwable): Boolean =
            generateSequence(error) { it.cause }.any { it is InterruptedIOException }
    }
}

/** Starts a browse of the local network and reports each server found until the stop it returns. */
fun interface Browser {
    /** [port] is where the server was last reached, which a broadcast asks at. */
    fun browse(port: Int, found: (FoundServer) -> Unit): () -> Unit
}

/** Finds a server on the local network by its id. */
class Rediscovery(
    private val browser: Browser,
    private val http: OkHttpClient,
    private val windowMs: Long = WINDOW_MS,
) {
    /**
     * The LAN address, over plain http, of the first server found that presents [pin] over TLS and
     * answers health as [serverId]; null when none does within [windowMs]. A found server whose
     * advertised id differs is never asked.
     */
    suspend fun find(serverId: String, pin: String, port: Int): ServerEndpoint? {
        val candidates = Channel<FoundServer>(Channel.UNLIMITED)
        val stop = browser.browse(port) { candidates.trySend(it) }
        try {
            return coroutineScope {
                val match = CompletableDeferred<ServerEndpoint>()
                val probing = launch {
                    val asked = mutableSetOf<ServerEndpoint>()
                    for (found in candidates) {
                        if (found.id != null && found.id != serverId) continue
                        val at = found.endpoint.plain
                        if (!asked.add(at)) continue
                        launch { if (answers(at, serverId, pin)) match.complete(at) }
                    }
                }
                withTimeoutOrNull(windowMs) { match.await() }.also { probing.cancel() }
            }
        } finally {
            stop()
            candidates.close()
        }
    }

    private suspend fun answers(at: ServerEndpoint, serverId: String, pin: String): Boolean =
        try {
            at.tls.health(http.newBuilder().trusting(pinned(pin)).build(), PROBE_MS).serverId ==
                serverId
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }

    companion object {
        /** How long a browse looks for the server. */
        const val WINDOW_MS = 6_000L
        const val PROBE_MS = FoundServers.PROBE_MS
    }
}
