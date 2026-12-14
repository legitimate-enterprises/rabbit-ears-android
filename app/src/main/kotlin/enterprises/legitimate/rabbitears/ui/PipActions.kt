package enterprises.legitimate.rabbitears.ui

import android.app.Activity
import android.app.PendingIntent
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.drawable.Icon
import androidx.annotation.DrawableRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.core.content.ContextCompat
import enterprises.legitimate.rabbitears.R

/** A control of the picture-in-picture window. */
internal enum class PipAction {
    PlayPause,
    Next,
}

/**
 * What the picture-in-picture window offers. A station plays at its live position, so it offers
 * nothing; a Watch together is one watch for all, so it never skips ahead alone.
 */
internal fun pipActions(station: Boolean, synced: Boolean, hasNext: Boolean): List<PipAction> =
    when {
        station -> emptyList()
        synced || !hasNext -> listOf(PipAction.PlayPause)
        else -> listOf(PipAction.PlayPause, PipAction.Next)
    }

private const val PIP_CONTROL = "enterprises.legitimate.rabbitears.PIP_CONTROL"
private const val PIP_EXTRA = "action"

/**
 * [actions] as the window's buttons, which replace the media session's own: the system fills an
 * empty list from the session, with a Previous and a Next whether or not it offers them.
 */
@Composable
internal fun rememberPipActions(
    activity: Activity?,
    actions: List<PipAction>,
    playing: Boolean,
): List<RemoteAction> =
    remember(activity, actions, playing) {
        if (activity == null) return@remember emptyList()
        actions.map {
            val (icon, label) = pipLook(it, playing)
            RemoteAction(
                Icon.createWithResource(activity, icon),
                label,
                label,
                PendingIntent.getBroadcast(
                    activity,
                    it.ordinal,
                    Intent(PIP_CONTROL)
                        .setPackage(activity.packageName)
                        .putExtra(PIP_EXTRA, it.name),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
        }
    }

@DrawableRes
private fun pipLook(action: PipAction, playing: Boolean): Pair<Int, String> =
    when (action) {
        PipAction.PlayPause ->
            if (playing) R.drawable.ic_pause to "Pause" else R.drawable.ic_play to "Play"
        PipAction.Next -> R.drawable.ic_next to "Next"
    }

/** Runs the window's buttons through the screen's own [toggle] and [next], as its controls do. */
@Composable
internal fun PipActionReceiver(activity: Activity?, toggle: () -> Unit, next: () -> Unit) {
    val onToggle = rememberUpdatedState(toggle)
    val onNext = rememberUpdatedState(next)
    DisposableEffect(activity) {
        if (activity == null) return@DisposableEffect onDispose {}
        val receiver =
            object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    when (intent.getStringExtra(PIP_EXTRA)) {
                        PipAction.PlayPause.name -> onToggle.value()
                        PipAction.Next.name -> onNext.value()
                    }
                }
            }
        ContextCompat.registerReceiver(
            activity,
            receiver,
            IntentFilter(PIP_CONTROL),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        onDispose { activity.unregisterReceiver(receiver) }
    }
}
