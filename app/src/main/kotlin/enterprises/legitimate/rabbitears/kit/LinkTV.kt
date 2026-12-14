package enterprises.legitimate.rabbitears.kit

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import enterprises.legitimate.rabbitears.api.models.DeviceLinkPreview
import enterprises.legitimate.rabbitears.api.models.Platform
import java.time.Duration
import java.time.OffsetDateTime
import kotlin.coroutines.cancellation.CancellationException

/**
 * Link a TV from here, as the web's /link does: the adult enters the code a TV shows, sees which
 * device asked, and links it or turns it away.
 */
class LinkTVModel(private val api: Api) {
    sealed interface State {
        /** No whole code yet, or one the server could not answer for. */
        data object Entering : State

        data class Found(val preview: DeviceLinkPreview) : State

        data class Done(val title: String, val detail: String) : State

        /**
         * The server takes a code only from the adult who signed in on this device, while their
         * profile is active.
         */
        data object NeedsAdult : State
    }

    var code by mutableStateOf("")
        private set

    var state by mutableStateOf<State>(State.Entering)
        private set

    var error by mutableStateOf<String?>(null)
        private set

    /** While Link this TV or Cancel is on its way. */
    var deciding by mutableStateOf(false)
        private set

    /** A code as the TV shows it, `XXXX-XXXX`. */
    val complete
        get() = code.length == 9

    /** The warning for a device that asked from outside the server's network. */
    val warning: String?
        get() =
            (state as? State.Found)
                ?.takeIf { !it.preview.fromHomeNetwork }
                ?.let {
                    "This device asked from outside your home network. Link it only if it is a " +
                        "TV you are setting up yourself right now."
                }

    /**
     * Takes what is typed as the code: its letters and digits, uppercased, at most eight, a dash
     * after the fourth. A changed code starts over.
     */
    fun enter(typed: String) {
        val kept = typed.uppercase().filter { it in 'A'..'Z' || it in '0'..'9' }.take(8)
        val next = if (kept.length > 4) "${kept.take(4)}-${kept.drop(4)}" else kept
        if (next == code) return
        code = next
        state = State.Entering
        error = null
    }

    /**
     * Asks which device a whole code belongs to, once; each ask the server cannot answer counts
     * against the adult. An answer for a code edited since is dropped.
     */
    suspend fun look() {
        if (!complete || state != State.Entering || error != null) return
        val asked = code
        try {
            val preview = api.call { auth.getDeviceLinkByCode(asked) }
            if (code == asked) state = State.Found(preview)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (code == asked) fail(e)
        }
    }

    /**
     * Link this TV, or Cancel, which turns it away; [adult] is whose household the TV will show.
     */
    suspend fun decide(link: Boolean, adult: String) {
        val preview = (state as? State.Found)?.preview ?: return
        if (deciding) return
        deciding = true
        try {
            state =
                if (link) {
                    api.call { auth.approveDeviceLink(code) }
                    State.Done(
                        "TV linked",
                        "${preview.deviceName} will sign in to $adult’s household.",
                    )
                } else {
                    api.call { auth.denyDeviceLink(code) }
                    State.Done("Not linked", "${preview.deviceName} was not signed in.")
                }
            error = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            fail(e)
        } finally {
            deciding = false
        }
    }

    private fun fail(failure: Exception) {
        when (ApiError.from(failure)?.status) {
            403 -> state = State.NeedsAdult
            404 ->
                error =
                    "That code is unknown, has expired or was already used. Check the code on " +
                        "the TV or ask it for a new one."
            429 -> error = "Too many tries. Wait a few minutes and try again."
            else -> error = AppError.from(failure, AppError.SignedOut).message
        }
    }

    companion object {
        const val NEEDS_ADULT =
            "Only the adult who signed in on this device can link a TV. Switch to their profile " +
                "first."

        /** The platform as the server's own pages name it. */
        fun platform(platform: Platform) =
            when (platform) {
                Platform.web -> "Web"
                Platform.ios -> "iOS"
                Platform.macos -> "macOS"
                Platform.tvos -> "Apple TV"
                Platform.android -> "Android"
                Platform.roku -> "Roku"
                Platform.unknown_default_open_api -> "Unknown device"
            }

        /** `Asked to sign in 2 minutes ago`. */
        fun asked(preview: DeviceLinkPreview, now: OffsetDateTime = OffsetDateTime.now()): String {
            val minutes = Duration.between(preview.createdAt, now).toMinutes().toInt()
            val ago =
                when {
                    minutes < 1 -> "a moment ago"
                    minutes < 60 -> "${Format.plural(minutes, "minute")} ago"
                    else -> "${Format.plural(minutes / 60, "hour")} ago"
                }
            return "Asked to sign in $ago"
        }

        /** How long the code has left, to the minute begun. */
        fun expires(
            preview: DeviceLinkPreview,
            now: OffsetDateTime = OffsetDateTime.now(),
        ): String {
            val seconds = Duration.between(now, preview.expiresAt).seconds
            val minutes = Math.floorDiv(seconds + 59, 60).toInt()
            return if (minutes <= 0) "The code has expired."
            else "The code expires in ${Format.plural(minutes, "minute")}."
        }
    }
}
