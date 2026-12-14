package enterprises.legitimate.rabbitears.ui

import android.view.KeyEvent
import enterprises.legitimate.rabbitears.kit.DeviceLinkModel.State

/** What the device is called in "This TV is in ...": a television is a TV at any width. */
fun deviceWord(tv: Boolean, expanded: Boolean): String =
    if (tv) "TV" else if (expanded) "tablet" else "phone"

/** Where an adult approves a code, given the server's typed address. */
fun linkAddress(typed: String): String = "$typed/link"

fun linkSteps(address: String): List<String> =
    listOf(
        "Scan the code, or open $address",
        "Sign in as an adult in your household",
        "Enter this code",
    )

/** A code `XXXX-XXXX` as its two halves; the second is null for a code without a dash. */
fun codeParts(code: String): Pair<String, String?> {
    val parts = code.split('-', limit = 2)
    return parts[0] to parts.getOrNull(1)
}

fun countdown(seconds: Long): String {
    val s = seconds.coerceAtLeast(0)
    return "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
}

/** The digit a remote's number key or a keyboard's numeric pad types, if the key is one. */
fun pinDigit(keyCode: Int): Char? =
    when (keyCode) {
        in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> '0' + (keyCode - KeyEvent.KEYCODE_0)
        in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 ->
            '0' + (keyCode - KeyEvent.KEYCODE_NUMPAD_0)
        else -> null
    }

/** What the link screen says of the code; [remaining] seconds are left while it waits. */
fun linkStatus(state: State, remaining: Long?): String =
    when (state) {
        State.Starting -> "Getting a code."
        is State.Pending ->
            if (remaining == null || remaining <= 0) "This code expired."
            else "Waiting for approval. This code expires in ${countdown(remaining)}."
        State.Expired -> "This code expired."
        State.Denied -> "This code was turned down."
        is State.Failed -> state.message
    }
