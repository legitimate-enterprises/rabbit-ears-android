package enterprises.legitimate.rabbitears.kit

import java.io.IOException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlinx.coroutines.CancellationException

/** What went wrong, in the words shown on screen. */
open class AppError(override val message: String) : Exception(message) {
    /** An error about the server typed, which shows under its field. */
    val aboutServer: Boolean
        get() =
            this === BadServer || this === Unreachable || this === NotEncrypted || this is NoServer

    /**
     * Nothing typed is wrong, so asking again can succeed; every other failed check needs an edit.
     */
    val offersTryAgain: Boolean
        get() = this is NoServer && kind == NoServer.Kind.NotAnswering

    object BadServer : AppError("Enter a server address, such as media.example.com.")

    object Unreachable : AppError("Can’t reach that server.")

    /** The server answers only over plain http and the person has not opted in to that. */
    object NotEncrypted : AppError("This connection isn’t encrypted.") {
        const val TITLE = "This connection isn’t encrypted"
        const val DECLINE = "Cancel"

        fun warning(server: String, address: String, device: String = "device") =
            "$server at $address answers only over plain HTTP. Anyone on the network between " +
                "this $device and it could read your password and see what you watch."
    }

    /** A check of the address typed found no server to use; the words name [host] as typed. */
    class NoServer(val kind: Kind, host: String) : AppError(kind.words(host)) {
        enum class Kind(val words: (host: String) -> String) {
            NotFound({ "Can’t find $it. Check the spelling." }),
            NotAnswering(
                {
                    "$it isn’t answering. Check that the server is running and that this device is " +
                        "online."
                },
            ),
            Certificate(
                {
                    "The security certificate for $it isn’t valid, so this connection can’t be " +
                        "trusted. Nothing was sent."
                },
            ),
            NotRabbitEars({ "Something answered at $it, but it isn’t a Rabbit Ears server." });

            companion object {
                /**
                 * Sorts what a request for a server's health threw. Anything but a transport
                 * failure is an answer that is not a Rabbit Ears server's, as is TLS met with
                 * something other than TLS.
                 */
                fun of(error: Throwable): Kind =
                    when (error) {
                        is UnknownHostException -> NotFound
                        is SSLHandshakeException,
                        is SSLPeerUnverifiedException -> Certificate
                        is SSLException -> NotRabbitEars
                        is IOException -> NotAnswering
                        else -> NotRabbitEars
                    }
            }
        }
    }

    object WrongCredentials : AppError("Email or password is wrong.")

    object WrongPin : AppError("Wrong PIN.")

    object PinLocked : AppError("Too many tries. Try again in 15 minutes.")

    object PinRequired : AppError("This profile needs its PIN.")

    object SignedOut : AppError("Signed out.")

    object WrongPassword : AppError("The current password is wrong.")

    object InviteInvalid : AppError("This invite is no longer valid. Ask for a new one.")

    object PinNeedsServer : AppError("A profile with a PIN opens once your server is reachable.")

    /** A server's sign-in answer named another key than it presented, so nothing was kept. */
    object KeyMismatch :
        AppError("The server couldn’t prove it’s the one you connected to. Try again.")

    object TokenNotKept : AppError("This device couldn’t keep the sign-in. Try again.")

    class TooManyAttempts(minutes: Int) :
        AppError(
            "Too many attempts. Try again in $minutes ${if (minutes == 1) "minute" else "minutes"}.",
        )

    companion object {
        /**
         * Maps a thrown error; [unauthorized] names what a 401 means where it was made. A
         * cancellation is no error to show and is thrown again.
         */
        fun from(error: Throwable, unauthorized: AppError = WrongCredentials): AppError {
            if (error is CancellationException) throw error
            if (error is AppError) return error
            if (ClientErrors.unexpected(error)) ClientErrors.shared?.report(error)
            val api =
                ApiError.from(error)
                    // Text not written for people, such as a decoder's, is never shown.
                    ?: return if (error is IOException) Unreachable
                    else AppError("Something went wrong.")
            return when (api.code) {
                "unauthorized" -> unauthorized
                "pin_locked" -> PinLocked
                "pin_required" -> PinRequired
                "too_many_requests" -> TooManyAttempts(maxOf(1, ((api.retryAfter ?: 60) + 59) / 60))
                else -> AppError(api.message)
            }
        }
    }
}

/**
 * Runs [block] for a model whose [report] shows an error: success clears it and returns the value;
 * failure shows [describe] and returns null. A cancellation is no failure and passes through.
 */
suspend fun <T> attempt(
    report: (String?) -> Unit,
    describe: (Throwable) -> String = { AppError.from(it, AppError.SignedOut).message },
    block: suspend () -> T,
): T? =
    try {
        block().also { report(null) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        report(describe(e))
        null
    }
