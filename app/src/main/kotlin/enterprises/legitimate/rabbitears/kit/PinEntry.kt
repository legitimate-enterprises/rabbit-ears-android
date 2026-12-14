package enterprises.legitimate.rabbitears.kit

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** The four PIN dots: digits typed so far, never shown, and the refusal of the last PIN sent. */
class PinEntry {
    var digits by mutableStateOf("")
        private set

    var error by mutableStateOf<AppError?>(null)
        private set

    /** Too many wrong tries: no digit is taken until the server's lock lapses. */
    val locked: Boolean
        get() = error == AppError.PinLocked

    val description: String
        get() = "PIN, ${digits.length} of $LENGTH digits entered"

    /** Adds a digit; true once the PIN is complete and ready to submit. */
    fun type(c: Char): Boolean {
        if (c !in '0'..'9' || digits.length >= LENGTH) return false
        digits += c
        return digits.length == LENGTH
    }

    /**
     * Types [c] and, once the PIN is complete, [submit]s it. True when the server took it; a
     * refusal shows in [error] and empties the dots.
     */
    suspend fun enter(c: Char, submit: suspend (String) -> Unit): Boolean {
        if (locked || !type(c)) return false
        val refused = refusal { submit(digits) } ?: return true
        error = refused
        clear()
        return false
    }

    fun deleteBackward() {
        digits = digits.dropLast(1)
    }

    fun clear() {
        digits = ""
    }

    companion object {
        const val LENGTH = 4
    }
}
