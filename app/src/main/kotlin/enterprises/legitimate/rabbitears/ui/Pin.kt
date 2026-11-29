package enterprises.legitimate.rabbitears.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import enterprises.legitimate.rabbitears.api.models.Account
import enterprises.legitimate.rabbitears.kit.AppError
import enterprises.legitimate.rabbitears.kit.setOwnPin
import enterprises.legitimate.rabbitears.ui.theme.Palette
import kotlinx.coroutines.launch

/** Preferences' PIN: sets the active adult's own four-digit PIN, or removes the one they have. */
@Composable
fun ChangePin(profile: Account, close: () -> Unit) {
    val app = LocalNav.current.app
    val scope = rememberCoroutineScope()
    var pin by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val valid = pin.length == 4 && pin.all { it in '0'..'9' } && pin == confirmation
    val mismatch = confirmation.isNotEmpty() && confirmation != pin

    fun save(pin: String?) {
        scope.launch {
            try {
                app.setOwnPin(pin)
                close()
            } catch (e: AppError) {
                error = e.message
            }
        }
    }

    AlertDialog(
        close,
        { TextButton({ save(pin) }, enabled = valid) { Text("Save") } },
        dismissButton = { TextButton(close) { Text("Cancel") } },
        title = { Text(if (profile.hasPin) "Change your PIN" else "Set a PIN") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Four digits, asked for when switching to ${profile.name} on any device.",
                    color = Palette.secondary,
                )
                val digits = KeyboardOptions(keyboardType = KeyboardType.NumberPassword)
                OutlinedTextField(
                    pin,
                    { pin = it.take(4) },
                    Modifier.fillMaxWidth(),
                    label = { Text("PIN") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = digits,
                )
                OutlinedTextField(
                    confirmation,
                    { confirmation = it.take(4) },
                    Modifier.fillMaxWidth(),
                    label = { Text("Confirm PIN") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = digits,
                    isError = mismatch,
                    supportingText = if (mismatch) ({ Text("PINs don't match.") }) else null,
                )
                error?.let { Text(it, color = Palette.accent) }
                if (profile.hasPin)
                    TextButton({ save(null) }) { Text("Remove PIN", color = Palette.accent) }
            }
        },
        containerColor = Palette.raised,
    )
}
