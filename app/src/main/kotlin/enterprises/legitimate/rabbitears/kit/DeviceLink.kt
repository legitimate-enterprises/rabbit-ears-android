package enterprises.legitimate.rabbitears.kit

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import enterprises.legitimate.rabbitears.api.models.DeviceLinkCreated
import enterprises.legitimate.rabbitears.api.models.DeviceLinkStatus
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** A code to show and the server's QR image of it; the poll token rides in the URL's query. */
data class DeviceLinkOffer(val link: DeviceLinkCreated, val qrUrl: String)

/**
 * Link this TV: asks the server for a code, shows it, and polls until an adult approves it
 * elsewhere, which signs the app in. Polling ends on an answer other than pending, on [cancel], and
 * with [scope].
 */
class DeviceLinkModel(
    private val app: AppModel,
    private val server: String,
    private val scope: CoroutineScope,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    sealed interface State {
        data object Starting : State

        data class Pending(val offer: DeviceLinkOffer) : State

        data object Expired : State

        data object Denied : State

        data class Failed(val message: String) : State
    }

    var state by mutableStateOf<State>(State.Starting)
        private set

    private var job: Job? = null

    /** Asks for a code and polls it; a code already shown is dropped. */
    fun start() {
        job?.cancel()
        job = scope.launch { run() }
    }

    fun newCode() = start()

    fun cancel() {
        job?.cancel()
        job = null
    }

    private suspend fun run() {
        state = State.Starting
        val offer =
            try {
                app.requestLink(server)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state = State.Failed(AppError.from(e).message.orEmpty())
                return
            }
        state = State.Pending(offer)
        while (true) {
            sleep(POLL_MS)
            val status =
                try {
                    app.pollLink(offer.link, server)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // An unreachable server or a server error keeps waiting; the code may still be
                    // approved. Anything else, such as a sign-in that failed, is final.
                    if (e is IOException || ApiError.from(e)?.status in 500..599) continue
                    state = State.Failed(AppError.from(e).message.orEmpty())
                    return
                }
            when (status) {
                DeviceLinkStatus.pending,
                DeviceLinkStatus.unknown_default_open_api -> {}
                // The approval that signs in moves the app on; one without a sign-in was handed
                // over.
                DeviceLinkStatus.approved -> if (app.phase != AppModel.Phase.SignedOut) return
                DeviceLinkStatus.denied -> {
                    state = State.Denied
                    return
                }
                DeviceLinkStatus.expired -> {
                    state = State.Expired
                    return
                }
            }
        }
    }

    private companion object {
        /** The server asks for a poll every 5 seconds. */
        const val POLL_MS = 5_000L
    }
}
