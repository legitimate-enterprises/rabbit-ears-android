package enterprises.legitimate.rabbitears.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import enterprises.legitimate.rabbitears.kit.AppError
import enterprises.legitimate.rabbitears.kit.leaveHousehold
import enterprises.legitimate.rabbitears.ui.theme.Palette
import kotlinx.coroutines.launch

/** Preferences' Leave for an adult only visiting the household; [error] shows what refused it. */
@Composable
fun LeaveHousehold(error: (String?) -> Unit) {
    val app = LocalNav.current.app
    val scope = rememberCoroutineScope()
    var asking by remember { mutableStateOf(false) }
    TextButton({ asking = true }) { Text("Leave this household…", color = Palette.accent) }
    if (asking)
        AlertDialog(
            { asking = false },
            {
                TextButton(
                    {
                        asking = false
                        scope.launch {
                            error(
                                try {
                                    app.leaveHousehold()
                                    null
                                } catch (e: AppError) {
                                    e.message
                                },
                            )
                        }
                    },
                ) {
                    Text("Leave", color = Palette.accent)
                }
            },
            dismissButton = { TextButton({ asking = false }) { Text("Cancel") } },
            title = { Text("Leave this household?") },
            text = { Text("You stay in your own household, and nothing of yours is deleted.") },
            containerColor = Palette.raised,
        )
}
