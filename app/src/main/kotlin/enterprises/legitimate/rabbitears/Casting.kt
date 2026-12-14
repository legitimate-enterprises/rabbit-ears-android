package enterprises.legitimate.rabbitears

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.annotation.VisibleForTesting
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.media3.cast.MediaRouteButton
import androidx.media3.cast.R
import androidx.media3.cast.RemoteCastPlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.mediarouter.app.MediaRouteChooserDialog
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaSeekOptions
import com.google.android.gms.cast.MediaTrack
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastOptions
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.SessionProvider
import com.google.android.gms.cast.framework.media.CastMediaOptions
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.google.android.gms.common.images.WebImage
import enterprises.legitimate.rabbitears.api.models.CapabilitySnapshot
import enterprises.legitimate.rabbitears.api.models.MusicSong
import enterprises.legitimate.rabbitears.api.models.PlaybackStream
import enterprises.legitimate.rabbitears.kit.AudioOutput
import enterprises.legitimate.rabbitears.kit.Cast
import enterprises.legitimate.rabbitears.kit.CastLoad
import enterprises.legitimate.rabbitears.kit.CastOwner
import enterprises.legitimate.rabbitears.kit.Receiver
import enterprises.legitimate.rabbitears.kit.ReceiverMessage
import enterprises.legitimate.rabbitears.kit.VideoOutput
import enterprises.legitimate.rabbitears.ui.LocalNav
import enterprises.legitimate.rabbitears.ui.LocalTv
import enterprises.legitimate.rabbitears.ui.theme.Palette
import java.util.concurrent.Executors
import kotlin.math.abs
import org.json.JSONObject

/**
 * The Cast receiver's application ID, from Google's Cast SDK Developer Console once the receiver
 * page is registered there.
 */
const val CAST_RECEIVER_APP_ID = "REPLACE_ME"

private const val RECEIVER_FAILED = "The Cast receiver could not play the stream"

/** Named in the manifest; the Cast SDK reads its options here. */
class CastOptionsProvider : OptionsProvider {
    override fun getCastOptions(context: Context): CastOptions =
        CastOptions.Builder()
            .apply { if (Casting.configured) setReceiverApplicationId(Casting.appId) }
            // Keeps Cast devices out of the system's output switcher.
            .setSessionTransferEnabled(false)
            // The app's own media sessions carry the controls; the SDK's would be a second.
            .setCastMediaOptions(
                CastMediaOptions.Builder()
                    .setMediaSessionEnabled(false)
                    .setNotificationOptions(null)
                    .build(),
            )
            .build()

    override fun getAdditionalSessionProviders(context: Context): List<SessionProvider>? = null
}

/** What the output that loaded a receiver's media is told of it. */
interface CastListener {
    fun onStream(stream: PlaybackStream)

    /** `finished`, `stopped` or `error`. */
    fun onEnded(reason: String)
}

/** Casting's way into Google's Cast SDK, which tests replace. */
interface CastSdk {
    /** Initializes the SDK; [done] gets its context, or null where Cast is unavailable. */
    fun start(context: Context, done: (CastContext?) -> Unit)

    /** Opens the device picker over [context]'s screen. */
    fun pick(context: Context, cast: CastContext)
}

@OptIn(UnstableApi::class)
object GoogleCast : CastSdk {
    override fun start(context: Context, done: (CastContext?) -> Unit) {
        try {
            CastContext.getSharedInstance(
                    context.applicationContext,
                    Executors.newSingleThreadExecutor(),
                )
                .addOnSuccessListener { done(it) }
                .addOnFailureListener {
                    Log.w(TAG, "Cast is unavailable", it)
                    done(null)
                }
        } catch (e: Exception) {
            Log.w(TAG, "Cast is unavailable", e)
            done(null)
        }
    }

    override fun pick(context: Context, cast: CastContext) {
        val selector = cast.mergedSelector ?: return
        // The screen pressed on may have closed while the SDK started.
        if ((context as? Activity)?.isDestroyed == true) return
        // The theme media3's button gives its picker under the app's platform theme.
        MediaRouteChooserDialog(context, R.style.AppThemeDialog)
            .apply { routeSelector = selector }
            .show()
    }

    private const val TAG = "Casting"
}

/**
 * The process's Cast state. The SDK is not reached, and discovers nothing, until the first press of
 * the Cast button; with no receiver application ID configured, not even then. Without Google Play
 * services the button goes once pressed.
 */
@OptIn(UnstableApi::class)
object Casting {
    var appId = CAST_RECEIVER_APP_ID
        private set

    private var sdk: CastSdk = GoogleCast

    val configured: Boolean
        get() = appId.isNotBlank() && appId != "REPLACE_ME"

    /** The SDK is up; media3's button, which shows the connection, takes over from the press. */
    var ready by mutableStateOf(false)
        private set

    private var unavailable by mutableStateOf(false)
    private var starting = false

    var receiver by mutableStateOf<CastReceiver?>(null)
        private set

    /**
     * The video's media session while it plays on a receiver, which the playback service shows in
     * the notification and on the lock screen as the app goes out of sight.
     */
    var videoSession by mutableStateOf<MediaSession?>(null)

    /** The Cast session's player for every receiver, made once the SDK is up. */
    private var player: Player? = null

    /** The receiver, an https page, reaches the server only at an https [publicUrl]. */
    fun showsButton(tv: Boolean, publicUrl: String?) =
        !tv && configured && !unavailable && publicUrl?.startsWith("https://", true) == true

    /**
     * The Cast button's first press: initializes the SDK, which resumes a session it saved, and
     * opens the device picker over [screen].
     */
    fun press(screen: Context) {
        if (!configured || starting) return
        starting = true
        sdk.start(screen) { cast ->
            if (cast == null) unavailable = true
            else {
                started(screen.applicationContext, cast)
                sdk.pick(screen, cast)
            }
        }
    }

    @VisibleForTesting
    fun reset(sdk: CastSdk, appId: String) {
        this.sdk = sdk
        this.appId = appId
        ready = false
        unavailable = false
        starting = false
    }

    private fun started(app: Context, cast: CastContext) {
        player = RemoteCastPlayer.Builder(app).build()
        cast.sessionManager.addSessionManagerListener(sessions, CastSession::class.java)
        cast.sessionManager.currentCastSession?.takeIf { it.isConnected }?.let(::connect)
        ready = true
    }

    /** Asks the receiver what it plays; it becomes [receiver] once it answers. */
    private fun connect(session: CastSession) {
        runCatching {
            session.setMessageReceivedCallbacks(Cast.NAMESPACE) { _, _, text ->
                received(session, text)
            }
            session.sendMessage(Cast.NAMESPACE, Cast.GET_CAPABILITIES)
        }
            .onFailure { Log.w(TAG, "The receiver's channel failed", it) }
    }

    private fun received(session: CastSession, text: String) {
        val current = receiver?.takeIf { it.session === session }
        when (val message = Cast.parse(text)) {
            is ReceiverMessage.Capabilities ->
                if (current != null) current.snapshot = message.snapshot
                else {
                    receiver?.close()
                    receiver = CastReceiver(session, message.snapshot, checkNotNull(player))
                }
            null -> Unit
            else -> current?.received(message)
        }
    }

    private fun disconnect(session: CastSession) {
        val current = receiver?.takeIf { it.session === session } ?: return
        current.close()
        receiver = null
    }

    private val sessions =
        object : SessionManagerListener<CastSession> {
            override fun onSessionStarted(session: CastSession, sessionId: String) =
                connect(session)

            override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) =
                connect(session)

            override fun onSessionEnded(session: CastSession, error: Int) = disconnect(session)

            override fun onSessionStarting(session: CastSession) = Unit

            override fun onSessionStartFailed(session: CastSession, error: Int) = Unit

            override fun onSessionEnding(session: CastSession) = Unit

            override fun onSessionResuming(session: CastSession, sessionId: String) = Unit

            override fun onSessionResumeFailed(session: CastSession, error: Int) = Unit

            override fun onSessionSuspended(session: CastSession, reason: Int) = Unit
        }

    private const val TAG = "Casting"
}

/**
 * A connected Cast receiver: loads go to it as standard media LOADs, and its media status is
 * mirrored as state. Its own messages go to the output whose LOAD it plays.
 */
class CastReceiver(
    val session: CastSession,
    var snapshot: CapabilitySnapshot,
    /** The Cast session's player, which the video media session publishes. */
    val player: Player,
) {
    val name: String = session.castDevice?.friendlyName ?: "Cast device"

    var playing by mutableStateOf(false)
        private set

    var paused by mutableStateOf(true)
        private set

    var buffering by mutableStateOf(false)
        private set

    var durationMs by mutableLongStateOf(0L)
        private set

    private val owners = CastOwner<CastListener>()

    /** The output whose LOAD the receiver plays, which alone shows its controls. */
    val owner: CastListener?
        get() = owners.current

    /** Where the receiver last stood, which outlives the session for a resume here. */
    private var lastMs = 0L
    private var loadedId: String? = null
    private var text: Int? = null
    private var textShown = true
    private val handler = Handler(Looper.getMainLooper())

    private val client: RemoteMediaClient?
        get() = session.remoteMediaClient

    private val status =
        object : RemoteMediaClient.Callback() {
            override fun onStatusUpdated() = update()
        }
    private val progress = RemoteMediaClient.ProgressListener { position, duration ->
        lastMs = position
        durationMs = maxOf(0, duration)
    }

    init {
        client?.registerCallback(status)
        client?.addProgressListener(progress, 1_000)
        update()
    }

    /** Loads [request]; [listener] is told of the receiver's own changes to it. */
    fun load(request: CastLoad, play: Boolean, listener: CastListener) {
        owners.take(listener)
        loadedId = request.contentId
        textShown = false
        val metadata =
            MediaMetadata(MediaMetadata.MEDIA_TYPE_GENERIC).apply {
                putString(MediaMetadata.KEY_TITLE, request.title)
                // The notification's second line is the artist.
                request.subtitle?.let {
                    putString(MediaMetadata.KEY_SUBTITLE, it)
                    putString(MediaMetadata.KEY_ARTIST, it)
                }
                request.imageUrl?.let { addImage(WebImage(it.toUri())) }
            }
        val info =
            MediaInfo.Builder(request.contentId)
                .setContentUrl(request.contentId)
                .setContentType(request.contentType)
                .setStreamType(
                    if (request.live) MediaInfo.STREAM_TYPE_LIVE
                    else MediaInfo.STREAM_TYPE_BUFFERED,
                )
                .setMetadata(metadata)
                .build()
        val data =
            MediaLoadRequestData.Builder()
                .setMediaInfo(info)
                .setAutoplay(play)
                .setCustomData(JSONObject(request.customData))
                .apply { request.positionMs?.let { setCurrentTime(it) } }
                .build()
        lastMs = request.positionMs ?: 0
        val client = client ?: return listener.onEnded("error")
        client.load(data).setResultCallback {
            if (!it.status.isSuccess && owners.release(listener)) listener.onEnded("error")
        }
    }

    /** Shows the text track of the stream's sidecar at [index], or none when null. */
    fun showText(index: Int?) {
        text = index
        textShown = false
        showText()
    }

    /** Once the receiver lists the loaded media's text tracks, shows the one asked for. */
    private fun showText() {
        if (textShown) return
        val client = client ?: return
        val info = client.mediaInfo?.takeIf { it.contentId == loadedId } ?: return
        val index = text
        val ids =
            if (index == null) LongArray(0)
            else {
                val tracks = info.mediaTracks.orEmpty().filter { it.type == MediaTrack.TYPE_TEXT }
                longArrayOf(tracks.getOrNull(index)?.id ?: return)
            }
        textShown = true
        client.setActiveMediaTracks(ids)
    }

    private fun update() {
        val client = client ?: return
        playing = client.isPlaying
        buffering = client.isBuffering
        paused = !(client.isPlaying || client.isBuffering)
        if (client.hasMediaSession()) lastMs = client.approximateStreamPosition
        showText()
    }

    fun received(message: ReceiverMessage) {
        when (message) {
            is ReceiverMessage.Stream -> owner?.onStream(message.stream)
            is ReceiverMessage.Ended -> {
                lastMs = message.positionMs
                owners.end()?.onEnded(message.reason)
            }
            is ReceiverMessage.Capabilities -> Unit
        }
    }

    val positionMs: Long
        get() {
            client?.takeIf { it.hasMediaSession() }?.let { lastMs = it.approximateStreamPosition }
            return lastMs
        }

    fun play() {
        handler.removeCallbacksAndMessages(null)
        client?.play()
    }

    fun pause() {
        handler.removeCallbacksAndMessages(null)
        client?.pause()
    }

    fun seek(ms: Long) {
        client?.seek(MediaSeekOptions.Builder().setPosition(maxOf(0, ms)).build())
    }

    /**
     * A Watch together's start or pause, best effort: a receiver answers commands over the network,
     * so it seeks only when off by more than [DRIFT_MS].
     */
    fun schedule(playing: Boolean, positionMs: Long, afterMs: Long) {
        handler.removeCallbacksAndMessages(null)
        handler.postAtTime(
            {
                if (abs(this.positionMs - positionMs) > DRIFT_MS) seek(positionMs)
                if (playing) client?.play() else client?.pause()
            },
            SystemClock.uptimeMillis() + afterMs,
        )
    }

    /** Stops the receiver's media when [listener] loaded it; it is told nothing more. */
    fun release(listener: CastListener) {
        if (!owners.release(listener)) return
        handler.removeCallbacksAndMessages(null)
        client?.stop()
    }

    fun close() {
        handler.removeCallbacksAndMessages(null)
        client?.unregisterCallback(status)
        client?.removeProgressListener(progress)
    }

    companion object {
        const val DRIFT_MS = 1_000L
    }
}

/** The [Receiver] that [listener]'s output hands its model, while [cast] gives one. */
private class CastLink(
    private val cast: () -> CastReceiver?,
    private val listener: CastListener,
    private val onLoad: () -> Unit = {},
) : Receiver {
    override val snapshot
        get() = checkNotNull(cast()).snapshot

    override fun load(request: CastLoad, play: Boolean) {
        val cast = cast() ?: return
        onLoad()
        cast.load(request, play, listener)
    }

    override fun showText(index: Int?) {
        cast()?.showText(index)
    }
}

/**
 * The video player's output: ExoPlayer on this device's screen, or the receiver while [cast] is
 * set. The model moves it between them with
 * [enterprises.legitimate.rabbitears.kit.PlayerModel.moved].
 */
@OptIn(UnstableApi::class)
class CastableOutput(context: Context) : VideoOutput, CastListener {
    val local = ExoOutput(context)

    var cast by mutableStateOf<CastReceiver?>(Casting.receiver)

    private val link = CastLink({ cast }, this)

    override val receiver: Receiver?
        get() = link.takeIf { cast != null }

    /** The local player, which draws on the screen's surface. */
    val player
        get() = local.player

    /** What the video's media session publishes: the Cast session's player while casting. */
    val sessionPlayer: Player
        get() = cast?.player ?: local.player

    val playing: Boolean
        get() = cast?.playing ?: local.playing

    val aspect: Float
        get() = local.aspect

    val durationMs: Long
        get() = cast?.durationMs ?: local.durationMs

    var onEnded: (() -> Unit)? = null

    /** Told the receiver stopped the session itself, as from its own remote. */
    var onStopped: (() -> Unit)? = null

    override var onFailure: ((String) -> Unit)? = null
    override var onStall: (() -> Unit)? = null
    override var onAudioLanguage: ((String?) -> Unit)? = null
    override var onStream: ((PlaybackStream) -> Unit)? = null

    init {
        local.onFailure = { if (cast == null) onFailure?.invoke(it) }
        local.onStall = { if (cast == null) onStall?.invoke() }
        local.onAudioLanguage = { if (cast == null) onAudioLanguage?.invoke(it) }
        local.onEnded = { if (cast == null) onEnded?.invoke() }
    }

    override fun onStream(stream: PlaybackStream) {
        onStream?.invoke(stream)
    }

    override fun onEnded(reason: String) {
        when (reason) {
            "finished" -> onEnded?.invoke()
            "error" -> onFailure?.invoke(RECEIVER_FAILED)
            else -> onStopped?.invoke()
        }
    }

    override fun load(url: String, startMs: Long, hls: Boolean, bufferGoalMs: Long) =
        local.load(url, startMs, hls, bufferGoalMs)

    override fun preferAudio(language: String?) = local.preferAudio(language)

    override fun play() = cast?.play() ?: local.play()

    override fun pause() = cast?.pause() ?: local.pause()

    override fun stop() {
        cast?.release(this)
        local.stop()
    }

    override fun seek(ms: Long) = cast?.seek(ms) ?: local.seek(ms)

    override fun schedule(playing: Boolean, positionMs: Long, afterMs: Long) =
        cast?.schedule(playing, positionMs, afterMs) ?: local.schedule(playing, positionMs, afterMs)

    override val positionMs: Long
        get() = cast?.positionMs ?: local.positionMs

    override val isPaused: Boolean
        get() = cast?.paused ?: local.isPaused

    override val isBuffering: Boolean
        get() = cast?.buffering ?: local.isBuffering

    override val hasStarted: Boolean
        get() = local.hasStarted

    override fun telemetry() = local.telemetry()
}

/**
 * The music's output: the process's ExoPlayer, or the receiver while [cast] is set. [onPlay] runs
 * before each play here or there, so the service is up to show the controls in the background.
 */
class CastableAudio(private val local: ExoAudioOutput, private val onPlay: () -> Unit) :
    AudioOutput, CastListener {
    var cast by mutableStateOf<CastReceiver?>(null)

    /** The receiver while it plays the music, whose session then publishes it. */
    val casting: CastReceiver?
        get() = cast?.takeIf { it.owner === this }

    private val link = CastLink({ cast }, this, onPlay)

    override val receiver: Receiver?
        get() = link.takeIf { cast != null }

    override var onFailure: ((String) -> Unit)? = null
    override var onEnd: (() -> Unit)? = null
    override var onStream: ((PlaybackStream) -> Unit)? = null

    init {
        local.onFailure = { if (cast == null) onFailure?.invoke(it) }
        local.onEnd = { if (cast == null) onEnd?.invoke() }
    }

    override fun onStream(stream: PlaybackStream) {
        onStream?.invoke(stream)
    }

    /** Stopped on the receiver, the song stays; Play starts it again in a new session. */
    override fun onEnded(reason: String) {
        when (reason) {
            "finished" -> onEnd?.invoke()
            "error" -> onFailure?.invoke(RECEIVER_FAILED)
        }
    }

    override fun load(url: String, hls: Boolean, song: MusicSong, artUrl: String?) =
        local.load(url, hls, song, artUrl)

    override fun play() {
        val cast = cast ?: return local.play()
        onPlay()
        cast.play()
    }

    override fun pause() = cast?.pause() ?: local.pause()

    override fun seek(ms: Long) = cast?.seek(ms) ?: local.seek(ms)

    override fun stop() {
        cast?.release(this)
        local.stop()
    }

    override val positionMs: Long
        get() = cast?.positionMs ?: local.positionMs

    override val isPaused: Boolean
        get() = cast?.paused ?: local.isPaused
}

/** Moves [output] to the connected receiver, or back to this device, through [moved]. */
@Composable
fun FollowCast(output: CastableOutput, moved: suspend (switch: () -> Unit) -> Unit) {
    val receiver = Casting.receiver
    LaunchedEffect(receiver) { if (output.cast !== receiver) moved { output.cast = receiver } }
}

/**
 * The Cast button, shown wherever Cast is configured and the server has an https public address,
 * and never on a TV.
 */
@OptIn(UnstableApi::class)
@Composable
fun CastButton() {
    if (!Casting.showsButton(LocalTv.current, LocalNav.current.app.serverPublicUrl)) return
    CompositionLocalProvider(LocalContentColor provides Palette.text) {
        // media3's button initializes the SDK as it composes, so it waits for the first press.
        if (Casting.ready) MediaRouteButton()
        else {
            val context = LocalContext.current
            IconButton({ Casting.press(context) }) {
                Icon(
                    painterResource(R.drawable.media_route_button_disconnected),
                    stringResource(R.string.media_route_button_disconnected),
                )
            }
        }
    }
}

/** Where the video plays while [output] is on a receiver. */
@Composable
fun CastingNotice(output: CastableOutput, modifier: Modifier) {
    val cast = output.cast ?: return
    Text("Playing on ${cast.name}", modifier, color = Palette.secondary, fontSize = 15.sp)
}

/**
 * The video's media session while it plays on a receiver: held while the screen is composed, out of
 * sight too, and published by the playback service so its notification and the lock screen carry
 * the controls. A tap on the notification opens the app.
 */
@OptIn(UnstableApi::class)
@Composable
fun CastVideoSessionEffect(player: Player, controls: VideoControls) {
    val context = LocalContext.current
    val current by rememberUpdatedState(controls)
    DisposableEffect(player) {
        val session = videoSession(context, player) { current }
        session.setSessionActivity(PlaybackService.openApp(context))
        (context.applicationContext as RabbitEarsApp).startPlaybackService()
        Casting.videoSession = session
        onDispose {
            if (Casting.videoSession === session) Casting.videoSession = null
            PlaybackService.withdraw?.invoke(session)
            session.release()
        }
    }
}
