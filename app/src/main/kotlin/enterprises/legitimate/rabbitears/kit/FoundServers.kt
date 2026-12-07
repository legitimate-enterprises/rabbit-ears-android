package enterprises.legitimate.rabbitears.kit

import androidx.compose.runtime.mutableStateListOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/** A service discovery resolved: the name it is advertised under, and where it says it is. */
data class FoundServer(val name: String, val endpoint: ServerEndpoint)

/**
 * The servers discovery found that answer as Rabbit Ears, one per endpoint. Each service found is
 * asked for its health on its own, so a silent address holds up none of the others, and is listed
 * once that answers; a service lost goes, by its name, and is asked again when found again. The
 * request carries no credential and changes nothing on the device.
 */
class FoundServers(private val scope: CoroutineScope, private val http: OkHttpClient = Api.shared) {
    private val answered = mutableStateListOf<FoundServer>()
    private val probes = mutableMapOf<FoundServer, Job>()

    val listed: List<FoundServer>
        get() = answered.distinctBy { it.endpoint }

    fun found(server: FoundServer): Job {
        probes[server]?.cancel()
        return scope
            .launch {
                val answers =
                    try {
                        server.endpoint.health(http, PROBE_MS)
                        true
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        false
                    }
                if (answers && server !in answered) answered += server
            }
            .also { probes[server] = it }
    }

    fun lost(name: String) {
        probes.keys.filter { it.name == name }.forEach { probes.remove(it)?.cancel() }
        answered.removeAll { it.name == name }
    }

    companion object {
        /** Discovery finds servers on the local network, which answer at once or not at all. */
        const val PROBE_MS = 3_000L
    }
}
