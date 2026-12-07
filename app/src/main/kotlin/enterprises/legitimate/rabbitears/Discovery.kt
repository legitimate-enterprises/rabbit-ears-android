package enterprises.legitimate.rabbitears

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import enterprises.legitimate.rabbitears.kit.Browser
import enterprises.legitimate.rabbitears.kit.FoundServer
import enterprises.legitimate.rabbitears.kit.ServerEndpoint
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import kotlin.concurrent.thread

/**
 * Browses NSD and asks by UDP broadcast at once, for rediscovery. Each server is reported from
 * whichever thread finds it.
 */
class LanBrowser(private val context: Context) : Browser {
    override fun browse(port: Int, found: (FoundServer) -> Unit): () -> Unit {
        val main = Handler(Looper.getMainLooper())
        val discovery = Discovery(context, found, {})
        main.post { discovery.start() }
        val socket = runCatching {
            DatagramSocket().apply {
                broadcast = true
                soTimeout = 500
            }
        }
            .getOrNull()
        socket?.let { asking(it, port, found) }
        return {
            main.post { discovery.stop() }
            socket?.close()
        }
    }

    /** Asks at [port] and at the default one, again each second, until [socket] closes. */
    private fun asking(socket: DatagramSocket, port: Int, found: (FoundServer) -> Unit) =
        thread(isDaemon = true) {
            val ask = FoundServer.DISCOVER.toByteArray()
            val everyone = InetAddress.getByName("255.255.255.255")
            val buffer = ByteArray(512)
            var askedAt = 0L
            while (!socket.isClosed) {
                try {
                    if (System.currentTimeMillis() - askedAt >= 1_000) {
                        setOf(port, ServerEndpoint.DEFAULT_PORT).forEach {
                            socket.send(DatagramPacket(ask, ask.size, everyone, it))
                        }
                        askedAt = System.currentTimeMillis()
                    }
                    val reply = DatagramPacket(buffer, buffer.size)
                    socket.receive(reply)
                    val host = reply.address.hostAddress ?: continue
                    FoundServer.fromReply(String(reply.data, 0, reply.length), host)?.let(found)
                } catch (_: SocketTimeoutException) {} catch (_: Exception) {
                    // No network to broadcast on yet: asked again shortly.
                    if (socket.isClosed) break
                    Thread.sleep(500)
                }
            }
        }
}

/**
 * Browses for servers advertising `_rabbit-ears._tcp` and reports each one it resolves, and the
 * name of each one lost, on the main thread. Resolves run one at a time because older NsdManager
 * rejects concurrent ones.
 */
class Discovery(
    context: Context,
    private val onFound: (FoundServer) -> Unit,
    private val onLost: (name: String) -> Unit,
) {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val queue = ArrayDeque<NsdServiceInfo>()
    // Names found and not lost since; a resolve that ends after its service was lost reports
    // nothing.
    private val present = mutableSetOf<String>()
    private var resolving = false
    private var running = false

    private val browse =
        object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) {
                main.post { enqueue(info) }
            }

            override fun onServiceLost(info: NsdServiceInfo) {
                main.post { lose(info.serviceName) }
            }

            override fun onDiscoveryStarted(type: String) = Unit

            override fun onDiscoveryStopped(type: String) = Unit

            override fun onStartDiscoveryFailed(type: String, code: Int) {
                running = false
            }

            override fun onStopDiscoveryFailed(type: String, code: Int) = Unit
        }

    fun start() {
        if (running) return
        running =
            runCatching { nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, browse) }.isSuccess
    }

    fun stop() {
        if (running) runCatching { nsd.stopServiceDiscovery(browse) }
        running = false
        queue.clear()
        present.clear()
    }

    private fun enqueue(info: NsdServiceInfo) {
        present += info.serviceName
        queue.addLast(info)
        next()
    }

    private fun lose(name: String) {
        present -= name
        queue.removeAll { it.serviceName == name }
        onLost(name)
    }

    @Suppress("DEPRECATION") // resolveService and host are the calls every supported release has.
    private fun next() {
        if (resolving || !running) return
        val info = queue.removeFirstOrNull() ?: return
        resolving = true
        nsd.resolveService(
            info,
            object : NsdManager.ResolveListener {
                override fun onServiceResolved(resolved: NsdServiceInfo) {
                    // A scoped IPv6 link-local address cannot go in a URL; the IPv4 answer will.
                    val host = resolved.host?.hostAddress?.takeIf { '%' !in it }
                    main.post {
                        resolving = false
                        if (host != null && running && info.serviceName in present)
                            onFound(
                                FoundServer(
                                    info.serviceName,
                                    ServerEndpoint.of(host, resolved.port),
                                    resolved.attributes["id"]?.decodeToString(),
                                ),
                            )
                        next()
                    }
                }

                override fun onResolveFailed(failed: NsdServiceInfo, code: Int) {
                    main.post {
                        resolving = false
                        next()
                    }
                }
            },
        )
    }

    private companion object {
        const val TYPE = "_rabbit-ears._tcp"
    }
}
