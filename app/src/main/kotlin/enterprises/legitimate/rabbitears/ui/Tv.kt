package enterprises.legitimate.rabbitears.ui

import android.content.res.Configuration
import android.view.KeyEvent as AndroidKey
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.layer.setOutline
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import enterprises.legitimate.rabbitears.ui.theme.Palette
import kotlinx.coroutines.launch

/** Whether a configuration's [uiMode] is a television's; it never changes while the app runs. */
fun isTelevision(uiMode: Int): Boolean =
    uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_TELEVISION

/** True on a television, where the ten-foot shell and [focusLift] apply. */
val LocalTv = staticCompositionLocalOf { false }

/**
 * The ten-foot metrics, after the Apple TV app's: its points on a 1920 by 1080 screen are halved to
 * dp on a 960 by 540 dp television.
 */
object Tv {
    /** Overscan margin every screen keeps its content inside. */
    val safeArea = PaddingValues(start = 40.dp, top = 30.dp, end = 40.dp, bottom = 30.dp)
    const val LIFT = 1.08f

    // Smaller lifts for elements whose size or neighbors leave less room to grow.
    const val LIFT_ROW = 1.03f
    const val LIFT_LINK = 1.04f
    const val LIFT_SMALL = 1.05f
    const val LIFT_BUTTON = 1.06f
    const val LIFT_TILE = 1.1f
    const val LIFT_HEADER = 1.14f
    const val FOCUS_MS = 150
    val shadow = 15.dp
    val bar = Color(0xFF48484C).copy(alpha = 0.7f)
    val tabText = Color(0xFFD1D1D6)
}

/** Whether the television row around is focused, so filled light under dark content. */
val LocalRowLit = staticCompositionLocalOf { false }

/** [content] on a television list row that is [lit]: dark content on the light fill. */
@Composable
fun LitContent(lit: Boolean, content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalContentColor provides if (lit) Palette.ground else LocalContentColor.current,
        LocalRowLit provides lit,
        content = content,
    )
}

/** The color of a row's secondary text: [rest], or a tint of the dark content on a lit row. */
fun detailColor(lit: Boolean, rest: Color): Color =
    if (lit) Palette.ground.copy(alpha = LIT_DETAIL_ALPHA) else rest

/** [detailColor] for the row around, which gray text would be unreadable on when lit. */
@Composable fun rowDetail(rest: Color = Palette.secondary) = detailColor(LocalRowLit.current, rest)

private const val LIT_DETAIL_ALPHA = 0.7f

/**
 * The focus treatment in place of the system's: focused, it grows by [scale], lifts on a shadow and
 * draws above its neighbors, and when [fills] puts a light [shape] behind itself. Place it before
 * the clickable or focusable it follows. The light fill wants dark content; [FocusLift] sets it.
 * Content not opaque across [shape], as a tile's text under its art, takes no [shadow], which would
 * show through it.
 */
fun Modifier.focusLift(
    scale: Float = Tv.LIFT,
    shape: Shape = CircleShape,
    fills: Boolean = true,
    shadow: Boolean = true,
): Modifier = this then FocusLiftElement(scale, shape, fills, shadow)

/**
 * A clickable with [focusLift], whose content is [rest] colored, and dark on the focused fill. Its
 * content must not set its own color, which would win over the dark one.
 */
@Composable
fun FocusLift(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    scale: Float = Tv.LIFT,
    shape: Shape = CircleShape,
    fills: Boolean = true,
    rest: Color = Palette.text,
    content: @Composable BoxScope.() -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    Box(
        modifier
            .focusLift(scale, shape, fills)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
    ) {
        CompositionLocalProvider(
            LocalContentColor provides if (focused && fills) Palette.ground else rest,
        ) {
            content()
        }
    }
}

/**
 * Lets a remote's Up and Down leave a one-line text field with its keyboard closed. A field moves
 * its cursor on them instead when the remote reports itself virtual, as a phone's remote app does.
 */
@Composable
fun Modifier.tvFieldExits(): Modifier {
    val focus = LocalFocusManager.current
    return onPreviewKeyEvent {
        if (it.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        when (it.key) {
            Key.DirectionUp -> focus.moveFocus(FocusDirection.Up)
            Key.DirectionDown -> focus.moveFocus(FocusDirection.Down)
            else -> false
        }
    }
}

/** A remote's key as the television's screens hear it. */
enum class RemoteKey {
    Select,
    PlayPause,
    Play,
    Pause,
    Up,
    Down,
    Left,
    Right,
    Rewind,
    FastForward,
    Other;

    companion object {
        fun of(keyCode: Int): RemoteKey =
            when (keyCode) {
                AndroidKey.KEYCODE_DPAD_CENTER,
                AndroidKey.KEYCODE_ENTER,
                AndroidKey.KEYCODE_NUMPAD_ENTER -> Select
                AndroidKey.KEYCODE_MEDIA_PLAY_PAUSE -> PlayPause
                AndroidKey.KEYCODE_MEDIA_PLAY -> Play
                AndroidKey.KEYCODE_MEDIA_PAUSE -> Pause
                AndroidKey.KEYCODE_DPAD_UP -> Up
                AndroidKey.KEYCODE_DPAD_DOWN -> Down
                AndroidKey.KEYCODE_DPAD_LEFT -> Left
                AndroidKey.KEYCODE_DPAD_RIGHT -> Right
                AndroidKey.KEYCODE_MEDIA_REWIND -> Rewind
                AndroidKey.KEYCODE_MEDIA_FAST_FORWARD -> FastForward
                else -> Other
            }
    }
}

/** What Back does on a television, given what it is showing. */
enum class TvBack {
    /** Closes the screen over the tab. */
    Pop,
    /** Moves focus from the tab's content up to its tab. */
    Bar,
    /** Shows Home in place of another tab. */
    Home,
    /** Leaves the app, from Home's tab. */
    Exit;

    companion object {
        fun of(stacked: Boolean, onBar: Boolean, tab: Tab): TvBack =
            when {
                stacked -> Pop
                !onBar -> Bar
                tab != Tab.Home -> Home
                else -> Exit
            }
    }
}

private data class FocusLiftElement(
    val scale: Float,
    val shape: Shape,
    val fills: Boolean,
    val shadow: Boolean,
) : ModifierNodeElement<FocusLiftNode>() {
    override fun create() = FocusLiftNode(scale, shape, fills, shadow)

    override fun update(node: FocusLiftNode) {
        node.scale = scale
        node.shape = shape
        node.fills = fills
        node.shadow = shadow
        node.invalidateDraw()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "focusLift"
        properties["scale"] = scale
        properties["shape"] = shape
        properties["fills"] = fills
        properties["shadow"] = shadow
    }
}

private class FocusLiftNode(
    var scale: Float,
    var shape: Shape,
    var fills: Boolean,
    var shadow: Boolean,
) : Modifier.Node(), FocusEventModifierNode, LayoutModifierNode, DrawModifierNode {
    private val lift = Animatable(0f)
    private var focused by mutableStateOf(false)
    private var layer: GraphicsLayer? = null

    override fun onAttach() {
        layer = requireGraphicsContext().createGraphicsLayer()
    }

    override fun onDetach() {
        layer?.let { requireGraphicsContext().releaseGraphicsLayer(it) }
        layer = null
    }

    override fun onFocusEvent(focusState: FocusState) {
        if (focusState.isFocused == focused) return
        focused = focusState.isFocused
        val target = if (focused) 1f else 0f
        coroutineScope.launch { lift.animateTo(target, tween(Tv.FOCUS_MS, easing = EaseOut)) }
    }

    // Raised over its siblings, so a lifted tile is not drawn under the next.
    override fun MeasureScope.measure(
        measurable: Measurable,
        constraints: Constraints,
    ): MeasureResult {
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) {
            placeable.place(0, 0, zIndex = if (focused) 1f else 0f)
        }
    }

    // One layer holds the fill and the content, so both grow together over one shadow.
    override fun ContentDrawScope.draw() {
        val layer = layer ?: return drawContent()
        val p = lift.value
        val outline = shape.createOutline(size, layoutDirection, this)
        layer.scaleX = 1 + (scale - 1) * p
        layer.scaleY = layer.scaleX
        layer.shadowElevation = if (shadow) Tv.shadow.toPx() * p else 0f
        layer.ambientShadowColor = Color.Black
        layer.spotShadowColor = Color.Black
        layer.setOutline(outline)
        layer.record {
            if (fills && p > 0f) drawOutline(outline, Palette.text, alpha = p)
            this@draw.drawContent()
        }
        drawLayer(layer)
    }
}
