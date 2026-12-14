package enterprises.legitimate.rabbitears

import android.app.Application
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.core.content.edit
import enterprises.legitimate.rabbitears.api.models.Me
import enterprises.legitimate.rabbitears.kit.Api
import enterprises.legitimate.rabbitears.kit.AppModel
import enterprises.legitimate.rabbitears.kit.ClientErrors
import enterprises.legitimate.rabbitears.kit.DownloadStore
import enterprises.legitimate.rabbitears.kit.Downloads
import enterprises.legitimate.rabbitears.kit.HttpTransfer
import enterprises.legitimate.rabbitears.kit.LaunchProgress
import enterprises.legitimate.rabbitears.kit.LocalData
import enterprises.legitimate.rabbitears.kit.MusicPlayer
import enterprises.legitimate.rabbitears.kit.QualityChoice
import enterprises.legitimate.rabbitears.kit.ServerEndpoint
import enterprises.legitimate.rabbitears.kit.Snapshot
import enterprises.legitimate.rabbitears.kit.local
import enterprises.legitimate.rabbitears.ui.BROWSE_PREFS
import enterprises.legitimate.rabbitears.ui.isTelevision
import java.io.File
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch

/**
 * Holds the session for the life of the process, so activities and services share one, and the
 * music, which plays on after the activity is gone.
 */
class RabbitEarsApp : Application() {
    lateinit var app: AppModel
        private set

    val scope = MainScope()

    /** Whether this device is a television, which it stays for the life of the process. */
    val tv by lazy { isTelevision(resources.configuration.uiMode) }

    val audio by lazy { ExoAudioOutput(this, ::startPlaybackService) }

    /** The music's output, which moves to a Cast receiver while one is connected. */
    val musicOutput by lazy { CastableAudio(audio, ::startPlaybackService) }

    /** What music and downloads play by, the default display's; screens read their window's. */
    private val capabilities by lazy { SystemCapabilities(this) }

    private val credentials by lazy { KeystoreCredentialStore(this) }

    private val downloadsDir by lazy { File(filesDir, "downloads") }
    val httpDir by lazy { File(cacheDir, "http") }

    /** This device's downloads, in the app's own files, which no backup takes. */
    val downloads: Downloads by lazy {
        Downloads(
            DownloadStore(downloadsDir, ::freeBytes),
            HttpTransfer { downloadApi()?.http ?: Api.shared },
            WorkDownloadScheduler(this) { downloads.store },
            ::capabilitySnapshot,
        )
    }

    /** What this device plays, as the server hears it for a download. */
    fun capabilitySnapshot(api: Api) =
        Snapshot.snapshot(capabilities.facts(), api.endpoint, QualityChoice.Original)

    /** Bytes physically free; other apps' cache is the system's to clear, not counted as room. */
    @Suppress("UsableSpace") fun freeBytes(): Long = filesDir.usableSpace

    /** The music player of the adult browsing, if any. */
    var music by mutableStateOf<MusicPlayer?>(null)
        private set

    override fun onCreate() {
        super.onCreate()
        Api.clientHeaders =
            Api.identity(BuildConfig.VERSION_NAME, Api.deviceModel(Build.MANUFACTURER, Build.MODEL))
        ClientErrors.shared =
            ClientErrors(
                    File(filesDir, "client-errors.json"),
                    BuildConfig.VERSION_NAME,
                    "Android ${Build.VERSION.RELEASE}",
                    { credentials.token != null },
                    scope,
                )
                .also { it.install() }
        LocalData.migrate(
            credentials,
            listOf(downloadsDir, httpDir),
        )
        // The name the owner gave the phone, as the server's device list shows it.
        val name =
            Settings.Global.getString(contentResolver, Settings.Global.DEVICE_NAME) ?: Build.MODEL
        // Artwork is kept on disk as the server's cache headers allow; the system may clear it.
        app =
            AppModel(
                credentials,
                name,
                Api.cached(httpDir),
                downloads = downloads.store,
                // In the app's own files that no backup takes.
                replicaDirectory = File(noBackupFilesDir, "Replica"),
                launching = LaunchProgress(log = { Log.i("Launch", it) }),
                browser = LanBrowser(this),
                rememberProfileByDefault = !tv,
                forgetChoices = {
                    getSharedPreferences(BROWSE_PREFS, MODE_PRIVATE).edit { clear() }
                },
            )
        scope.launch {
            snapshotFlow { Casting.receiver }
                .collect { receiver ->
                    if (musicOutput.cast === receiver) return@collect
                    val player = music
                    if (player == null) musicOutput.cast = receiver
                    else player.moved { musicOutput.cast = receiver }
                }
        }
        // Back on a network, a sync waiting out a failure tries again at once.
        getSystemService(ConnectivityManager::class.java)
            .registerDefaultNetworkCallback(
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        app.sync?.engine?.wake()
                        scope.launch { app.returnToPublic() }
                    }
                },
            )
    }

    /** The profile's music player, ending another profile's playback first. */
    fun music(api: Api, profileId: String): MusicPlayer {
        music?.let { if (it.api === api && it.profileId == profileId) return it }
        stopMusic()
        val store = downloads.store
        return MusicPlayer(
                api,
                profileId,
                musicOutput,
                capabilities,
                scope,
                local = { store.local(profileId, it) },
                preferLocal = { store.settings(profileId).preferLocal },
                unreachable = { app.offline },
            )
            .also { music = it }
    }

    /** Ends playback and forgets the queue, as on sign-out or a profile switch. */
    fun stopMusic() {
        val player = music ?: return
        music = null
        scope.launch { player.stop() }
    }

    /**
     * The signed-in device for a transfer, which may run before any screen restored the session.
     */
    fun downloadApi(): Api? =
        app.api
            ?: credentials.server?.let(ServerEndpoint::parse)?.let { endpoint ->
                credentials.token?.let { Api(endpoint, it) }
            }

    /** The household as last read, for whom the server is active and who the kids are. */
    fun householdForDownloads(): Me? =
        app.me
            ?: downloads.store.state.me?.let {
                runCatching { DownloadStore.json.decodeFromString(Me.serializer(), it) }.getOrNull()
            }

    fun startPlaybackService() {
        // Started while the app is in front; once up, the media session keeps it in the
        // foreground.
        if (!PlaybackService.running)
            runCatching { startService(Intent(this, PlaybackService::class.java)) }
    }
}
