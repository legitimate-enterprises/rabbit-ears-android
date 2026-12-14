package enterprises.legitimate.rabbitears.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import enterprises.legitimate.rabbitears.R
import enterprises.legitimate.rabbitears.kit.AppError
import enterprises.legitimate.rabbitears.kit.PasswordRule
import enterprises.legitimate.rabbitears.kit.changePassword
import enterprises.legitimate.rabbitears.ui.theme.Palette
import kotlinx.coroutines.launch

/** Account's Password page: the current one, then a new one twice; Back leaves it unchanged. */
@Composable
fun ChangePassword() {
    val nav = LocalNav.current
    val app = nav.app
    val scope = rememberCoroutineScope()
    var current by remember { mutableStateOf("") }
    var new by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val newError =
        PasswordRule.TOO_SHORT.takeIf { new.isNotEmpty() && new.length < PasswordRule.MIN_LENGTH }
    val confirmError =
        "Passwords don’t match.".takeIf { confirmation.isNotEmpty() && confirmation != new }
    val canSave =
        !busy &&
            current.isNotEmpty() &&
            new.length >= PasswordRule.MIN_LENGTH &&
            new == confirmation
    FormPage("Change password") {
        SecretField("Current password", current, null) { current = it }
        SecretField("New password", new, newError) { new = it }
        SecretField("Confirm new password", confirmation, confirmError) { confirmation = it }
        error?.let { Text(it, color = Palette.accent) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Pill(
                "Save",
                {
                    busy = true
                    scope.launch {
                        try {
                            app.changePassword(current, new)
                            nav.back()
                        } catch (e: AppError) {
                            error = e.message
                        }
                        busy = false
                    }
                },
                primary = true,
                enabled = canSave,
            )
        }
    }
}

/** A form pushed over Account: Back alone above its [title]. */
@Composable
internal fun FormPage(title: String, content: @Composable ColumnScope.() -> Unit) {
    val nav = LocalNav.current
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 64.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconAction(R.drawable.ic_back, "Back", { nav.back() })
        }
        Text(title, style = MaterialTheme.typography.headlineMedium)
        content()
    }
}
