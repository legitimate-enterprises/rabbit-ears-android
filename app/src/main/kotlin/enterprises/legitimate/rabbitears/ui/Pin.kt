package enterprises.legitimate.rabbitears.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import enterprises.legitimate.rabbitears.kit.AppError
import enterprises.legitimate.rabbitears.kit.PinEntry
import enterprises.legitimate.rabbitears.kit.setOwnPin
import enterprises.legitimate.rabbitears.ui.theme.Palette
import kotlinx.coroutines.launch

/** Account's PIN page: sets the active adult's own four-digit PIN, or removes the one they have. */
@Composable
fun ChangePin() {
    val nav = LocalNav.current
    val app = nav.app
    val profile = app.activeProfile ?: return
    val scope = rememberCoroutineScope()
    var pin by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val valid = pin.length == PinEntry.LENGTH && pin.all { it in '0'..'9' } && pin == confirmation
    val mismatch = confirmation.isNotEmpty() && confirmation != pin

    fun save(pin: String?) {
        scope.launch {
            try {
                app.setOwnPin(pin)
                nav.back()
            } catch (e: AppError) {
                error = e.message
            }
        }
    }

    FormPage(if (profile.hasPin) "Change your PIN" else "Set a PIN") {
        Text(
            "Four digits, asked for when switching to ${profile.name} on any device.",
            color = Palette.secondary,
        )
        val digits = KeyboardOptions(keyboardType = KeyboardType.NumberPassword)
        OutlinedTextField(
            pin,
            { pin = it.take(PinEntry.LENGTH) },
            Modifier.fillMaxWidth(),
            label = { Text("PIN") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = digits,
        )
        OutlinedTextField(
            confirmation,
            { confirmation = it.take(PinEntry.LENGTH) },
            Modifier.fillMaxWidth(),
            label = { Text("Confirm PIN") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = digits,
            isError = mismatch,
            supportingText = if (mismatch) ({ Text("PINs don’t match.") }) else null,
        )
        error?.let { Text(it, color = Palette.accent) }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (profile.hasPin)
                TextButton({ save(null) }) { Text("Remove PIN", color = Palette.accent) }
            Spacer(Modifier.weight(1f))
            Pill("Save", { save(pin) }, primary = true, enabled = valid)
        }
    }
}
