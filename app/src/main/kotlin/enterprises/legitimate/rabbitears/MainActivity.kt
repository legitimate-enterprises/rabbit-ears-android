package enterprises.legitimate.rabbitears

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import enterprises.legitimate.rabbitears.kit.DeepLink
import enterprises.legitimate.rabbitears.ui.Root
import enterprises.legitimate.rabbitears.ui.theme.RabbitEarsTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The app is dark whatever the system's theme, so the bars' icons are always the light
        // ones.
        SystemBarStyle.dark(Color.TRANSPARENT).let { enableEdgeToEdge(it, it) }
        val process = application as RabbitEarsApp
        val app = process.app
        // A recreated activity, or one reopened from Recents, is handed the intent it already
        // followed.
        val fromHistory = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        if (savedInstanceState == null && !fromHistory) follow(intent)
        setContent { RabbitEarsTheme(process.tv) { Root(app) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        follow(intent)
    }

    private fun follow(intent: Intent) {
        if (intent.action != Intent.ACTION_VIEW) return
        DeepLink.parse(intent.dataString)?.let { (application as RabbitEarsApp).app.link = it }
    }
}
