package enterprises.legitimate.rabbitears

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import enterprises.legitimate.rabbitears.ui.Root
import enterprises.legitimate.rabbitears.ui.theme.RabbitEarsTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The app is dark whatever the system's theme, so the bars' icons are always the light
        // ones.
        SystemBarStyle.dark(Color.TRANSPARENT).let { enableEdgeToEdge(it, it) }
        val app = (application as RabbitEarsApp).app
        setContent { RabbitEarsTheme { Root(app) } }
    }
}
