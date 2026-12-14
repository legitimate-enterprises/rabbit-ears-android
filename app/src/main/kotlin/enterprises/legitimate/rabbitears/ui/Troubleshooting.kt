package enterprises.legitimate.rabbitears.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import enterprises.legitimate.rabbitears.BuildConfig
import enterprises.legitimate.rabbitears.RabbitEarsApp
import enterprises.legitimate.rabbitears.kit.AppError
import enterprises.legitimate.rabbitears.kit.Clearing
import enterprises.legitimate.rabbitears.kit.ClientErrors
import enterprises.legitimate.rabbitears.kit.Sizes
import enterprises.legitimate.rabbitears.kit.TitleState
import enterprises.legitimate.rabbitears.kit.Troubleshooting
import enterprises.legitimate.rabbitears.kit.TroubleshootingFacts
import enterprises.legitimate.rabbitears.ui.theme.Palette
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the page shows, read once on opening and again after each action. */
private class Gathered(
    val rows: List<Troubleshooting.Row>,
    val sizes: Sizes,
    val unsent: Int,
    val capabilitiesJson: String?,
)

/**
 * Preferences' Troubleshooting: what this device holds, ways to send or copy it, and to clear it.
 */
@Composable
fun TroubleshootingPage() {
    val nav = LocalNav.current
    val app = nav.app
    val context = LocalContext.current
    val process = context.applicationContext as RabbitEarsApp
    val artwork = LocalArtwork.current
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var asking by remember { mutableStateOf<Clearing?>(null) }
    val device = deviceWord(LocalTv.current, LocalWidth.current == WidthClass.Expanded)
    val gathered by
        produceState<Gathered?>(null, refresh, app.offline) { value = gather(nav, process) }
    val errors = ClientErrors.shared?.recent.orEmpty()
    Page("Troubleshooting", error) {
        val page = gathered
        if (page == null) Text("Reading this $device…", color = Palette.secondary)
        else {
            Column {
                page.rows.forEach { Detail(it) }
                Detail(
                    Troubleshooting.Row(
                        "Recent errors",
                        if (errors.isEmpty()) "None"
                        else
                            errors.takeLast(ClientErrors.RECENT).reversed().joinToString("\n") {
                                "${it.context}: ${it.message}"
                            },
                    ),
                )
            }
            Heading("Actions")
            val text = Troubleshooting.text(page.rows, errors)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Pill(
                    "Copy details",
                    {
                        context
                            .getSystemService(ClipboardManager::class.java)
                            .setPrimaryClip(ClipData.newPlainText("Rabbit Ears details", text))
                        error = null
                        message = "Copied"
                    },
                )
                Pill(
                    "Send to server log",
                    {
                        scope.launch {
                            message = null
                            error = null
                            val api = app.api
                            runCatching {
                                if (api == null) throw AppError.SignedOut
                                ClientErrors.shared?.sendReport(
                                    api,
                                    Troubleshooting.text(page.rows, errors, page.capabilitiesJson),
                                ) ?: throw AppError.SignedOut
                            }
                                .onSuccess { message = "Sent to your server" }
                                .onFailure { error = AppError.from(it, AppError.SignedOut).message }
                        }
                    },
                )
            }
            message?.let { Text(it, color = Palette.secondary) }
            Heading("Danger")
            Column {
                Clearing.entries.forEach { clearing ->
                    if (clearing == Clearing.All && nav.downloads == null) return@forEach
                    val offline = clearing.needsServer && app.offline
                    LinkRow(
                        clearing.rowTitle,
                        clearing.detail(page.sizes, device, app.offline),
                        enabled = !offline,
                        callout = clearing.callout,
                    ) {
                        asking = clearing
                    }
                }
            }
            asking?.let { clearing ->
                AlertDialog(
                    { asking = null },
                    {
                        TextButton(
                            {
                                asking = null
                                // The screens are gone once the splash is up; this runs on, apart
                                // from them.
                                scope.launch {
                                    nav.home()
                                    artwork?.clear()
                                    runCatching { app.clear(clearing) }
                                        .onFailure {
                                            error = AppError.from(it, AppError.SignedOut).message
                                            refresh++
                                        }
                                }
                            },
                        ) {
                            Text(clearing.button, color = Palette.bad)
                        }
                    },
                    dismissButton = { TextButton({ asking = null }) { Text("Cancel") } },
                    title = { Text(clearing.title(device)) },
                    text = { Text(clearing.body(device, page.unsent)) },
                    containerColor = Palette.raised,
                )
            }
        }
    }
}

private val Clearing.rowTitle
    get() =
        when (this) {
            Clearing.Cache -> "Clear cached data"
            Clearing.All -> "Clear all local data"
            Clearing.Reset -> "Reset"
        }

@Composable
private fun Detail(row: Troubleshooting.Row) {
    Column(Modifier.padding(vertical = 8.dp)) {
        Text(row.label, style = MaterialTheme.typography.titleMedium)
        Text(row.value, color = Palette.secondary)
    }
    HorizontalDivider(color = Palette.divider)
}

private suspend fun gather(nav: Navigator, process: RabbitEarsApp): Gathered =
    withContext(Dispatchers.IO) {
        val app = nav.app
        val engine = app.sync?.engine
        val stats = app.sync?.replica?.stats()
        val store = process.downloads.store
        val onDevice = store.state.titles.values.filter { it.state == TitleState.OnDevice }
        val artwork = process.httpDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        val library = stats?.bytes ?: 0L
        val unsent = app.unsentChanges()
        val api = app.api
        val facts =
            TroubleshootingFacts(
                appVersion = BuildConfig.VERSION_NAME,
                build = BuildConfig.VERSION_CODE,
                serverName = app.serverName,
                serverUrl = app.lastServer,
                serverVersion = app.serverVersion,
                apiVersion = BuildConfig.API_VERSION,
                replicaSchema = stats?.schema,
                replicaVersion = stats?.version,
                replicaBytes = library,
                ranges = engine?.ranges,
                syncState =
                    Troubleshooting.syncState(
                        app.offline,
                        engine?.unsupported == true,
                        engine?.syncing == true,
                    ),
                lastSync =
                    engine?.lastSyncMs?.let {
                        DateTimeFormatter.ofPattern("MMM d, yyyy h:mm a", Locale.US)
                            .format(Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()))
                    },
                deviceName = app.me?.device?.name,
                deviceId = app.me?.device?.id,
                household = app.me?.household?.name,
                profile = app.activeProfile?.name,
                unsent = unsent,
                downloads = onDevice.size,
                downloadBytes = store.usedBytes,
                artworkBytes = artwork,
                freeBytes = process.freeBytes(),
                atHome = api?.endpoint?.atHome,
                connection = connection(process),
            )
        val capabilities = api?.let { process.capabilitySnapshot(it) }
        Gathered(
            Troubleshooting.rows(facts) +
                capabilities?.let(Troubleshooting::capabilityRows).orEmpty(),
            Sizes(library, artwork, store.usedBytes),
            unsent,
            capabilities?.let(Troubleshooting::capabilitiesJson),
        )
    }

private fun connection(context: Context): String? {
    val manager = context.getSystemService(ConnectivityManager::class.java)
    val caps = manager.getNetworkCapabilities(manager.activeNetwork) ?: return null
    return when {
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Cellular"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
        else -> null
    }
}
