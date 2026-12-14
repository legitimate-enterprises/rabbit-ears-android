package enterprises.legitimate.rabbitears.kit

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/**
 * The check of the address on a sign-in screen's Server field. [setText] rewrites the field: to the
 * address tidied before a check, and to the found endpoint's typed form after it.
 */
class ServerChecker(
    private val app: AppModel,
    private val scope: CoroutineScope,
    private val setText: (String) -> Unit,
) {
    /** The server a check found, once this device may use it. */
    var chosen by mutableStateOf<ServerCheck?>(null)
        private set

    /** A server found over plain http, which waits for the person's opt-in. */
    var asking by mutableStateOf<ServerCheck?>(null)
        private set

    /**
     * What a check or the sign-in after it refused; it shows under the field when about the server.
     */
    var error by mutableStateOf<AppError?>(null)

    var running by mutableStateOf<Job?>(null)
        private set

    val checking: Boolean
        get() = running != null

    /** Tidies the field and checks its address; null leaves an error or the opt-in to show. */
    suspend fun look(text: String): ServerCheck? {
        error = null
        val tidy = ServerAddress.parse(text)?.text?.also(setText) ?: text
        return try {
            val at = app.check(tidy)
            currentCoroutineContext().ensureActive()
            setText(at.endpoint.typed)
            if (at.allowed) chosen = at else asking = at
            chosen
        } catch (e: AppError) {
            error = e
            null
        }
    }

    /** Starts [look] unless one is running, a server is chosen or there is nothing to check. */
    fun check(text: String) {
        if (running != null || chosen != null || text.isBlank()) return
        running = scope.launch {
            look(text)
            running = null
        }
    }

    /** The person typed [text]: what was found, and a check still looking, no longer stand. */
    fun edit(text: String) {
        setText(text)
        chosen = null
        running?.cancel()
        running = null
        if (error?.aboutServer == true) error = null
    }

    /** The person's opt-in to the server [asking] names. */
    fun connect(at: ServerCheck) {
        chosen = app.connectUnencrypted(at)
        asking = null
    }

    fun decline() {
        asking = null
    }
}

/**
 * Why a server found over plain http waits for the person's opt-in; [device] is this one's name.
 */
fun ServerCheck.plainWarning(device: String): String =
    AppError.NotEncrypted.warning(name ?: "The server", endpoint.typed, device)
