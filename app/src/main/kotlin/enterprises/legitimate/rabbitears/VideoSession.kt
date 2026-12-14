package enterprises.legitimate.rabbitears

import android.content.Context
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import enterprises.legitimate.rabbitears.kit.Format

/**
 * What a video screen does for each command its session offers, through its own logic (a Watch
 * together, a station) and never straight to the output. A command with no handler is not offered.
 */
class VideoControls(
    val title: String,
    val subtitle: String? = null,
    /** Closes the player. */
    val stop: () -> Unit,
    val setPlaying: ((Boolean) -> Unit)? = null,
    val seekTo: ((Long) -> Unit)? = null,
    /** Fast-forward and rewind, by [forwardMs] or minus [backMs]. */
    val skip: ((Long) -> Unit)? = null,
    val forwardMs: Long = Format.DEFAULT_SKIP_SECONDS * 1_000L,
    val backMs: Long = Format.DEFAULT_SKIP_SECONDS * 1_000L,
    val next: (() -> Unit)? = null,
) {
    /** The [Player] commands offered. */
    val commands: Set<Int>
        get() =
            setOf(
                Player.COMMAND_STOP,
                Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                Player.COMMAND_GET_METADATA,
                Player.COMMAND_GET_TIMELINE,
                Player.COMMAND_GET_AUDIO_ATTRIBUTES,
            ) +
                listOf(Player.COMMAND_PLAY_PAUSE).takeIf { setPlaying != null }.orEmpty() +
                listOf(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
                    .takeIf { seekTo != null }
                    .orEmpty() +
                listOf(Player.COMMAND_SEEK_FORWARD, Player.COMMAND_SEEK_BACK)
                    .takeIf { skip != null }
                    .orEmpty() +
                listOf(Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                    .takeIf { next != null }
                    .orEmpty()

    companion object {
        /** A station plays at its live position: no pause, seek, skip or next. */
        fun station(name: String, stop: () -> Unit) = VideoControls(name, stop = stop)
    }
}

/**
 * [player] as the session shows it: only the current [controls]' commands, each done by them. The
 * session checks [getAvailableCommands] on every command, so what is not offered is refused.
 */
@OptIn(UnstableApi::class)
class VideoSessionPlayer(player: Player, private val controls: () -> VideoControls) :
    ForwardingPlayer(player) {
    override fun getAvailableCommands(): Player.Commands =
        Player.Commands.Builder().addAll(*controls().commands.toIntArray()).build()

    override fun isCommandAvailable(command: Int) = command in controls().commands

    override fun play() {
        controls().setPlaying?.invoke(true)
    }

    override fun pause() {
        controls().setPlaying?.invoke(false)
    }

    override fun setPlayWhenReady(playWhenReady: Boolean) {
        controls().setPlaying?.invoke(playWhenReady)
    }

    override fun seekTo(positionMs: Long) {
        controls().seekTo?.invoke(positionMs)
    }

    override fun seekForward() {
        controls().let { it.skip?.invoke(it.forwardMs) }
    }

    override fun seekBack() {
        controls().let { it.skip?.invoke(-it.backMs) }
    }

    override fun getSeekForwardIncrement() = controls().forwardMs

    override fun getSeekBackIncrement() = controls().backMs

    override fun seekToNext() {
        controls().next?.invoke()
    }

    override fun seekToNextMediaItem() {
        controls().next?.invoke()
    }

    override fun stop() = controls().stop()

    override fun getMediaMetadata(): MediaMetadata =
        controls().let {
            super.getMediaMetadata().buildUpon().setTitle(it.title).setSubtitle(it.subtitle).build()
        }
}

/**
 * The video player's media session over [player], through which hardware and remote media keys and
 * the system's controls reach [controls]. It has no notification: video stops with its screen.
 */
@OptIn(UnstableApi::class)
fun videoSession(context: Context, player: Player, controls: () -> VideoControls): MediaSession =
    MediaSession.Builder(context, VideoSessionPlayer(player, controls))
        // The music service's session holds the default id.
        .setId("video")
        .build()

/**
 * Holds a video session while the screen is started, so no key resumes a stopped player out of
 * sight; music's session takes the keys again once it is released.
 */
@Composable
fun VideoSessionEffect(player: Player, controls: VideoControls) {
    val context = LocalContext.current
    val current by rememberUpdatedState(controls)
    LifecycleStartEffect(player) {
        val session = videoSession(context, player) { current }
        onStopOrDispose { session.release() }
    }
}
