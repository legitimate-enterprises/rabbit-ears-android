package enterprises.legitimate.rabbitears.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import enterprises.legitimate.rabbitears.R
import enterprises.legitimate.rabbitears.kit.AppModel
import enterprises.legitimate.rabbitears.kit.LaunchPace
import enterprises.legitimate.rabbitears.kit.LaunchSteps
import enterprises.legitimate.rabbitears.kit.ServerEndpoint
import enterprises.legitimate.rabbitears.ui.theme.Palette

private val SLOT = 28.dp

/**
 * Covers a launch, and each start of browsing after it, until the screen beneath is ready: the
 * brand, the server it opens, and the work under way. Up at once, so the screen beneath never shows
 * half made; its own content fades in. Once [covering] ends it fades out in place, taking no
 * touches, for the caller to remove.
 */
@Composable
fun LaunchSplash(app: AppModel, covering: Boolean) {
    val launching = app.launching
    val steps = launching.steps
    val arrival = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        arrival.animateTo(1f, tween(LaunchPace.FADE_IN, easing = LinearOutSlowInEasing))
        launching.introduce()
    }
    val shown by
        animateFloatAsState(
            if (covering) 1f else 0f,
            if (covering) snap() else tween(LaunchPace.FADE_OUT, easing = LinearOutSlowInEasing),
            label = "splash",
        )
    val name = stringResource(R.string.app_name)
    val label = steps.rows.getOrNull(minOf(steps.ticked, steps.rows.lastIndex))?.stage?.label
    Box(
        Modifier.fillMaxSize()
            .graphicsLayer { alpha = shown }
            .background(Palette.ground)
            .then(
                if (covering)
                    Modifier.pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) awaitPointerEvent().changes.forEach { it.consume() }
                            }
                        }
                        .clearAndSetSemantics { contentDescription = label ?: name }
                else Modifier.clearAndSetSemantics {},
            ),
    ) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 32.dp).graphicsLayer {
                alpha = arrival.value
                scaleX = 0.97f + 0.03f * arrival.value
                scaleY = scaleX
            },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.weight(1f))
            Icon(
                painterResource(R.drawable.ic_logo),
                null,
                Modifier.size(104.dp),
                tint = Palette.accent,
            )
            Text(
                name,
                Modifier.padding(top = 18.dp),
                color = Palette.text,
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold,
            )
            val server by
                animateFloatAsState(
                    if (steps.rows.isEmpty()) 0f else 1f,
                    tween(LaunchPace.FADE_IN),
                    label = "server",
                )
            Server(app, Modifier.padding(top = 6.dp).alpha(server))
            // The brand stays where it is however many rows show beneath it.
            Box(Modifier.padding(top = 14.dp).height(170.dp)) { LaunchList(steps) }
            Spacer(Modifier.weight(2f))
        }
    }
}

/** A server that has never said its name shows by its address. */
@Composable
private fun Server(app: AppModel, modifier: Modifier) {
    val endpoint = ServerEndpoint.parse(app.lastServer)
    Row(
        modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        endpoint?.let {
            Icon(
                painterResource(if (it.encrypted) R.drawable.ic_lock else R.drawable.ic_lock_open),
                null,
                Modifier.size(12.dp),
                tint = if (it.encrypted) Palette.ok else Palette.bad,
            )
        }
        Crossfade(
            app.serverName ?: endpoint?.typed ?: app.lastServer,
            animationSpec = tween(LaunchPace.RENAME),
            label = "server name",
        ) {
            Text(
                it,
                color = Palette.dim,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Three slots over the launch's rows: the last one done, the current one and the next. The rows
 * slide up a slot as each is ticked.
 */
@Composable
private fun LaunchList(steps: LaunchSteps) {
    if (steps.rows.isEmpty()) return
    // The last row stays in the middle slot, ticked, until the splash lifts.
    val current = minOf(steps.ticked, steps.rows.lastIndex)
    val offset by animateDpAsState(SLOT * (1 - current), tween(LaunchPace.SLIDE), label = "rows")
    // As wide as the longest label, so a row coming or going moves none sideways.
    Box(Modifier.width(220.dp).height(SLOT * 3).clipToBounds()) {
        Column(
            Modifier.wrapContentHeight(Alignment.Top, unbounded = true).offset {
                IntOffset(0, offset.roundToPx())
            },
        ) {
            steps.rows.forEachIndexed { index, row ->
                key(row.stage) {
                    val opacity = remember { Animatable(0f) }
                    val target =
                        when (index) {
                            current -> 1f
                            current - 1 -> 0.5f
                            current + 1 -> 0.4f
                            else -> 0f
                        }
                    LaunchedEffect(target) { opacity.animateTo(target, tween(LaunchPace.SLIDE)) }
                    Row(
                        Modifier.height(SLOT).graphicsLayer { alpha = opacity.value },
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        LaunchMark(
                            spinning = index == current && index >= steps.ticked,
                            done = index < steps.ticked,
                        )
                        Text(
                            row.stage.label,
                            color = Palette.text,
                            fontSize = 13.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

/** A row's mark: a ring, a spinner over it while it is the current row, a tick once done. */
@Composable
internal fun LaunchMark(spinning: Boolean, done: Boolean, diameter: Dp = 16.dp) {
    val spin by
        animateFloatAsState(if (spinning) 1f else 0f, tween(LaunchPace.SLIDE), label = "spin")
    val tick by animateFloatAsState(if (done) 1f else 0f, tween(LaunchPace.SLIDE), label = "tick")
    val turn by
        rememberInfiniteTransition("spinner")
            .animateFloat(0f, 360f, infiniteRepeatable(tween(800, easing = LinearEasing)), "turn")
    Canvas(Modifier.size(diameter)) {
        val line = 1.5.dp.toPx()
        drawCircle(Palette.tonal, style = Stroke(line))
        if (spin > 0f)
            drawArc(
                Palette.accent,
                turn,
                180f,
                false,
                alpha = spin,
                style = Stroke(line, cap = StrokeCap.Round),
            )
        if (tick > 0f) {
            drawCircle(Palette.accent, alpha = tick)
            val s = size.width / 16
            val check =
                Path().apply {
                    moveTo(4.5f * s, 8.2f * s)
                    lineTo(7f * s, 10.7f * s)
                    lineTo(11.5f * s, 5.8f * s)
                }
            drawPath(
                check,
                Palette.ground,
                alpha = tick,
                style = Stroke(1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
        }
    }
}
