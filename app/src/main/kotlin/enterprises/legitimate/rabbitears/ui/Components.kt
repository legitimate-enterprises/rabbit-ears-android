package enterprises.legitimate.rabbitears.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.Indication
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.currentCompositeKeyHash
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import enterprises.legitimate.rabbitears.R
import enterprises.legitimate.rabbitears.api.models.Account
import enterprises.legitimate.rabbitears.api.models.Audience
import enterprises.legitimate.rabbitears.api.models.Item
import enterprises.legitimate.rabbitears.kit.Catalog
import enterprises.legitimate.rabbitears.kit.PlaceholderKind
import enterprises.legitimate.rabbitears.kit.ProfileColors
import enterprises.legitimate.rabbitears.kit.Selection
import enterprises.legitimate.rabbitears.kit.placeholderKind
import enterprises.legitimate.rabbitears.ui.theme.Palette
import enterprises.legitimate.rabbitears.ui.theme.PillShape
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** Pill buttons: goldenrod for the main action, tonal for the rest. */
@Composable
fun Pill(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    @DrawableRes icon: Int? = null,
    enabled: Boolean = true,
) {
    if (LocalTv.current)
        return TvButton(
            onClick,
            modifier,
            enabled,
            if (primary) Palette.accent else Palette.tonal,
            if (primary) Palette.onAccent else Palette.text,
            fills = !primary,
            scale = Tv.LIFT_BUTTON,
        ) {
            icon?.let { Icon(painterResource(it), null, Modifier.size(18.dp)) }
            Text(text, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
    Button(
        onClick,
        modifier.height(40.dp),
        enabled = enabled,
        shape = MaterialTheme.shapes.extraLarge,
        colors =
            if (primary) ButtonDefaults.buttonColors(Palette.accent, Palette.onAccent)
            else ButtonDefaults.buttonColors(Palette.tonal, Palette.text),
        contentPadding = PaddingValues(start = if (icon != null) 16.dp else 24.dp, end = 24.dp),
    ) {
        icon?.let {
            Icon(painterResource(it), null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(text, style = MaterialTheme.typography.labelLarge, maxLines = 1)
    }
}

@Composable
fun IconAction(
    @DrawableRes icon: Int,
    label: String,
    onClick: () -> Unit,
    tonal: Boolean = false,
    enabled: Boolean = true,
) {
    if (LocalTv.current)
        return TvButton(onClick, enabled = enabled, shape = CircleShape, padding = 10.dp) {
            Icon(painterResource(icon), label, Modifier.size(18.dp))
        }
    IconButton(
        onClick,
        enabled = enabled,
        colors =
            if (tonal)
                IconButtonDefaults.iconButtonColors(
                    containerColor = Palette.tonal,
                    contentColor = Palette.text,
                )
            else IconButtonDefaults.iconButtonColors(contentColor = Palette.text),
    ) {
        Icon(painterResource(icon), label)
    }
}

/**
 * A television's button, after the Apple TV app's: on [container] at rest; focused, it lifts and,
 * when it [fills], turns light under dark content. Disabled, it dims and takes no focus.
 */
@Composable
fun TvButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    container: Color = Palette.tonal,
    rest: Color = Palette.text,
    fills: Boolean = true,
    scale: Float = Tv.LIFT,
    shape: Shape = TvCorner,
    padding: Dp = 16.dp,
    height: Dp = 38.dp,
    gap: Dp = 8.dp,
    content: @Composable RowScope.() -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    Row(
        modifier
            .alpha(if (enabled) 1f else 0.38f)
            .focusLift(scale, shape, fills)
            .clickable(interaction, null, enabled, role = Role.Button, onClick = onClick)
            .background(container, shape)
            .heightIn(min = height)
            .padding(horizontal = padding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(gap, Alignment.CenterHorizontally),
    ) {
        val lit = focused && fills
        CompositionLocalProvider(
            LocalContentColor provides if (lit) Palette.ground else rest,
            LocalRowLit provides lit,
        ) {
            content()
        }
    }
}

/** A television's text button of its dialogs and cards; [wide] fills the width it is given. */
@Composable
fun TvButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    rest: Color = Palette.text,
    wide: Boolean = false,
    leading: @Composable () -> Unit = {},
) {
    TvButton(onClick, if (wide) modifier.fillMaxWidth() else modifier, enabled, rest = rest) {
        leading()
        Text(text, style = MaterialTheme.typography.labelLarge, maxLines = 1)
    }
}

/** A television's tab: tinted when [current], and a tab to a screen reader. */
@Composable
fun TvTab(
    onClick: () -> Unit,
    current: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    TvButton(
        onClick,
        modifier.semantics {
            role = Role.Tab
            selected = current
        },
        container = Color.White.copy(alpha = if (current) 0.26f else 0f),
        rest = if (current) Color.White else Tv.tabText,
        shape = CircleShape,
        padding = 13.dp,
        height = 28.dp,
        gap = 5.dp,
        content = content,
    )
}

/** A clickable's ripple; none on a television, where its lift alone shows focus. */
@Composable fun tvIndication(tv: Boolean): Indication? = if (tv) null else LocalIndication.current

/** The corners of a television's buttons and focused rows. */
val TvCorner = RoundedCornerShape(6.dp)

/**
 * On a television, the lift a tile takes when focused, or a list [row]'s, which fills; place it
 * before the clickable. A row's content follows [LocalContentColor] to stay legible on the fill.
 */
fun Modifier.tvLift(tv: Boolean, row: Boolean = false): Modifier =
    when {
        !tv -> this
        row -> focusLift(Tv.LIFT_ROW, RoundedCornerShape(10.dp), fills = true)
        else -> focusLift(Tv.LIFT_TILE, TvCorner, fills = false, shadow = false)
    }

/** On a television, the small lift of a link in a line of text; place it before the clickable. */
fun Modifier.tvLink(tv: Boolean): Modifier =
    if (tv) focusLift(Tv.LIFT_LINK, TvCorner, fills = false, shadow = false) else this

/** The room a lazy row or grid leaves around its tiles on a television, so their lift shows. */
private val LIFT_ROOM_X = 16.dp
private val LIFT_ROOM_Y = 14.dp

fun tvLiftRoom(tv: Boolean) =
    if (tv) PaddingValues(horizontal = LIFT_ROOM_X, vertical = LIFT_ROOM_Y) else PaddingValues()

/** On a television, widens a lazy row or grid by [tvLiftRoom] each side, so its tiles stay put. */
fun Modifier.tvBleed(tv: Boolean): Modifier =
    if (!tv) this
    else
        layout { measurable, constraints ->
            val extra = LIFT_ROOM_X.roundToPx()
            val wide = constraints.maxWidth + 2 * extra
            val placeable = measurable.measure(constraints.copy(minWidth = wide, maxWidth = wide))
            layout(constraints.maxWidth, placeable.height) { placeable.place(-extra, 0) }
        }

/**
 * On a television, room each side of a scrolled column for a lifted row; with [tvBleed] it keeps
 * its place.
 */
fun Modifier.tvSideRoom(tv: Boolean): Modifier = if (tv) padding(horizontal = LIFT_ROOM_X) else this

/**
 * A screen's grid of tiles, as many at least [min] wide as fit; on a television [tvColumns] to a
 * line, as the Apple TV app's, with room for their lift.
 */
@Composable
fun TileGrid(min: Dp, tvColumns: Int = 6, content: LazyGridScope.() -> Unit) {
    val tv = LocalTv.current
    val wide = LocalWidth.current.wide
    LazyVerticalGrid(
        if (tv) GridCells.Fixed(tvColumns) else GridCells.Adaptive(min),
        Modifier.fillMaxSize().tvBleed(tv),
        contentPadding = tvLiftRoom(tv),
        horizontalArrangement = Arrangement.spacedBy(if (tv) 20.dp else if (wide) 16.dp else 12.dp),
        verticalArrangement = Arrangement.spacedBy(if (tv) 24.dp else 16.dp),
        content = content,
    )
}

/**
 * Which tile of a television's tab opened the screen over it, by its place in the composition, so
 * the tile takes focus again once Back shows the tab.
 */
class TvReturn(opener: Int? = null) {
    /** The opener's place, until it claims focus back or is forgotten. */
    var opener by mutableStateOf(opener)
        private set

    fun opened(key: Int) {
        opener = key
    }

    /** Whether the tile at [key] takes focus back; only one does, once. */
    fun claims(key: Int): Boolean = (key == opener).also { if (it) opener = null }

    fun forget() {
        opener = null
    }

    companion object {
        val Saver: Saver<TvReturn, Int> = Saver({ it.opener }, { TvReturn(it) })
    }
}

val LocalTvReturn = staticCompositionLocalOf<TvReturn?> { null }

/**
 * What opens screens from one place of a television's tab: [focus] goes on it, and it takes focus
 * back as Back shows the tab if its [opening] wrapper opened the screen.
 */
class TvOpener(val focus: FocusRequester, private val back: TvReturn, private val place: Int) {
    fun opening(open: () -> Unit): () -> Unit = {
        back.opened(place)
        open()
    }
}

/** Puts [opener]'s focus on what it opens screens from. */
fun Modifier.tvOpener(opener: TvOpener?): Modifier =
    opener?.let { focusRequester(it.focus) } ?: this

/** The [TvOpener] of the place this is composed at; null off a television's tab. */
@Composable
fun rememberTvOpener(): TvOpener? {
    val back = LocalTvReturn.current ?: return null
    val place = currentCompositeKeyHash
    val opener = remember(back, place) { TvOpener(FocusRequester(), back, place) }
    LaunchedEffect(opener) { if (back.claims(place)) opener.focus.requestFocus() }
    return opener
}

/**
 * A television's [tab], its scroll places and the tile that opened a screen kept in [states] while
 * a screen or another tab shows.
 */
@Composable
fun TvTab(states: SaveableStateHolder, tab: Tab, content: @Composable () -> Unit) {
    states.SaveableStateProvider(tab.name) {
        val back = rememberSaveable(saver = TvReturn.Saver) { TvReturn() }
        // The opener lays out in the first frame back, or it is gone; a tile scrolled to later
        // must not take focus. A tab still shown after its opener was set opened no screen (a song
        // plays where it is), so that opener must not take focus when the bar next shows the tab.
        LaunchedEffect(back.opener) {
            if (back.opener == null) return@LaunchedEffect
            repeat(2) { withFrameNanos {} }
            back.forget()
        }
        CompositionLocalProvider(LocalTvReturn provides back, content = content)
    }
}

/** On a television, gives [focus] the focus once the screen has laid out, as [key] changes. */
@Composable
fun TvFocusOnShow(focus: FocusRequester, key: Any? = Unit) {
    if (!LocalTv.current) return
    LaunchedEffect(key) {
        withFrameNanos {}
        focus.requestFocus()
    }
}

/** `4K`, `HDR`: small caps beside a title. */
@Composable
fun Tag(text: String) {
    Text(
        text,
        Modifier.background(Palette.tag, MaterialTheme.shapes.extraSmall)
            .padding(horizontal = 6.dp, vertical = 2.dp),
        color = Color.White,
        style = MaterialTheme.typography.labelSmall,
    )
}

/** A rating as a small outlined badge. */
@Composable
fun RatingBadge(text: String) {
    Text(
        text,
        Modifier.border(1.dp, Palette.dim, MaterialTheme.shapes.extraSmall)
            .padding(horizontal = 6.dp, vertical = 2.dp),
        color = Palette.dim,
        style = MaterialTheme.typography.labelSmall,
    )
}

/** The watched fraction along the bottom of a tile; [label] is what a screen reader says of it. */
@Composable
fun BoxScope.TileBar(
    fraction: Double,
    label: String? = "${(fraction.coerceIn(0.0, 1.0) * 100).roundToInt()} percent watched",
    track: Color = Color.Black.copy(alpha = 0.45f),
) {
    Box(
        Modifier.align(Alignment.BottomStart)
            .fillMaxWidth()
            .height(4.dp)
            .background(track)
            .then(
                if (label == null) Modifier else Modifier.semantics { contentDescription = label },
            ),
    ) {
        Box(
            Modifier.fillMaxWidth(fraction.toFloat().coerceIn(0f, 1f))
                .fillMaxHeight()
                .background(Palette.accent),
        )
    }
}

/** A [fraction] of a rounded [track] filled in the accent, as wide as it is let be. */
@Composable
fun ProgressBar(
    fraction: Float,
    modifier: Modifier = Modifier,
    track: Color = Palette.tag,
    height: Dp = 4.dp,
) {
    Box(modifier.fillMaxWidth().height(height).clip(CircleShape).background(track)) {
        Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(Palette.accent, CircleShape))
    }
}

/** A play arrow in a translucent circle, centered over a tile's art: the tile plays when tapped. */
@Composable
fun BoxScope.PlayMark() {
    Icon(
        painterResource(R.drawable.ic_play),
        null,
        Modifier.align(Alignment.Center)
            .size(40.dp)
            .background(Color.Black.copy(alpha = 0.55f), CircleShape)
            .padding(10.dp),
        tint = Color.White,
    )
}

@Composable
fun Avatar(profile: Account, size: Dp, locked: Boolean = false) =
    Avatar(profile.name, profile.color, profile.avatarUrl, size, locked)

/**
 * Every person's picture in the app: their initial on [color], or their picture when the server has
 * one. The picture comes from the server, never from a third party. Only [size] differs by view.
 */
@Composable
fun Avatar(name: String, color: String?, avatarUrl: String?, size: Dp, locked: Boolean = false) {
    val store = LocalArtwork.current
    val picture by
        produceState<ImageBitmap?>(null, avatarUrl, store) {
            value = avatarUrl?.let { store?.load(it) }
        }
    val arrived by
        animateFloatAsState(if (picture != null) 1f else 0f, tween(IMAGE_FADE_MS), label = "avatar")
    Box(Modifier.size(size)) {
        Box(
            Modifier.matchParent()
                .background(Color(ProfileColors.argb(color)), CircleShape)
                .clip(CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            // The initial holds the place until the picture fades in over it.
            Text(
                name.take(1).uppercase(),
                color = Color.White,
                fontSize = (size.value * 0.42f).sp,
                fontWeight = FontWeight.Bold,
            )
            picture?.let {
                Image(
                    it,
                    null,
                    Modifier.matchParent().graphicsLayer { alpha = arrived },
                    contentScale = ContentScale.Crop,
                )
            }
        }
        if (locked)
            Box(
                Modifier.align(Alignment.BottomEnd)
                    .size(28.dp)
                    .background(Palette.ground, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(R.drawable.ic_lock),
                    "PIN required",
                    Modifier.size(14.dp),
                    tint = Palette.accent,
                )
            }
    }
}

private fun Modifier.matchParent() = fillMaxWidth().aspectRatio(Aspect.SQUARE)

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.titleMedium)
}

/** The way from a strip to the whole list it shows part of; [name] is what it lists. */
class SeeAll(val name: String, val open: () -> Unit)

/** A titled horizontal strip of tiles, bleeding off the trailing edge. */
@Composable
fun <T> Strip(
    title: String,
    items: List<T>,
    seeAll: SeeAll? = null,
    tile: @Composable (T) -> Unit,
) {
    if (items.isEmpty()) return
    val tv = LocalTv.current
    Column(verticalArrangement = Arrangement.spacedBy(if (tv) 0.dp else 10.dp)) {
        // A television ends the row with See all, as a last tile.
        if (seeAll == null || tv) SectionTitle(title)
        else
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                SectionTitle(title, Modifier.weight(1f))
                TextButton(
                    seeAll.open,
                    Modifier.semantics { contentDescription = "See all ${seeAll.name}" },
                ) {
                    Text("See all")
                }
            }
        LazyRow(
            Modifier.tvBleed(tv),
            contentPadding = tvLiftRoom(tv),
            horizontalArrangement = Arrangement.spacedBy(if (tv) 20.dp else 12.dp),
            // Centered beside See all; otherwise tiles of mixed shape, as On now's, align on top.
            verticalAlignment =
                if (tv && seeAll != null) Alignment.CenterVertically else Alignment.Top,
        ) {
            items(items) { tile(it) }
            if (tv && seeAll != null)
                item {
                    Pill(
                        "See all",
                        seeAll.open,
                        Modifier.semantics { contentDescription = "See all ${seeAll.name}" },
                    )
                }
        }
    }
}

@Composable
fun TileText(title: String, caption: String?, centered: Boolean = false) =
    TileText(title, centered) {
        if (!caption.isNullOrEmpty())
            Text(
                caption,
                fontSize = 12.sp,
                color = Palette.dim,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = if (centered) TextAlign.Center else null,
            )
    }

/** A tile's title with [caption] under it, for a caption that is not one plain line. */
@Composable
fun TileText(title: String, centered: Boolean = false, caption: @Composable () -> Unit) {
    Column(
        Modifier.padding(top = 6.dp),
        horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start,
    ) {
        Text(
            title,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = if (centered) TextAlign.Center else null,
        )
        caption()
    }
}

/** A 2:3 poster with its title and caption under it; a long press opens [item]'s menu. */
@Composable
fun PosterTile(
    item: Item,
    caption: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selection: Selection? = null,
    kind: PlaceholderKind? = null,
    overlay: @Composable BoxScope.() -> Unit = {},
) {
    val held = Held.Title(item)
    val progress = held.progress()
    val status = held.status()
    Hold(held, selection, onClick, modifier) { gesture ->
        Column(gesture.dimmedOffline(item.id)) {
            Art(
                item.posterUrl,
                artColor(item.id),
                Modifier.fillMaxWidth().aspectRatio(Aspect.POSTER).clip(MaterialTheme.shapes.small),
                kind,
            ) {
                overlay()
                status?.let { StatusDot(it) }
                progress?.let { TileBar(it) }
                StatusBadges(
                    isDownloaded(item.id),
                    downloadedLabel(item.id),
                    overBar = progress != null,
                )
            }
            TileText(Catalog.title(item), caption)
        }
    }
}

/**
 * [PosterTile] of [item] as the catalog now holds it, opening its details; [replace] swaps the
 * page.
 */
@Composable
fun TitleTile(
    item: Item,
    modifier: Modifier = Modifier,
    selection: Selection? = null,
    replace: Boolean = false,
) {
    val nav = LocalNav.current
    val c = nav.catalog.catalog
    val shown = c.current(item)
    val route = Route.Details(shown.id)
    PosterTile(
        shown,
        c.caption(shown),
        { if (replace) nav.replace(route) else nav.open(route) },
        modifier,
        selection,
        placeholderKind(shown.kind),
    )
}

/**
 * A 16:9 tile: a movie's or show's backdrop, an episode's still, a video's thumbnail. A long press
 * opens [held]'s menu. A tile with [plays], the words a screen reader says of its tap, shows a play
 * arrow over the art and plays on [onClick]; [details] is then in the menu.
 */
@Composable
fun WideTile(
    held: Held,
    art: String?,
    title: String,
    caption: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    progress: Double? = held.progress(),
    kind: PlaceholderKind? = null,
    plays: String? = null,
    details: (() -> Unit)? = null,
) {
    Hold(held, null, onClick, modifier, details, plays) { gesture ->
        Column(gesture.dimmedOffline(held.id)) {
            Art(
                art,
                artColor(held.id),
                Modifier.fillMaxWidth().aspectRatio(Aspect.WIDE).clip(MaterialTheme.shapes.small),
                kind,
            ) {
                if (plays != null) PlayMark()
                held.status()?.let { StatusDot(it) }
                progress?.let { TileBar(it) }
                StatusBadges(
                    isDownloaded(held.id),
                    downloadedLabel(held.id),
                    overBar = progress != null,
                )
            }
            TileText(title, caption)
        }
    }
}

/**
 * The page header, one row: the title, cut short rather than wrapping, then the page's own
 * [actions], then on a phone Search and the profile; with a rail, a search pill stands in and the
 * profile sits on the rail.
 */
@Composable
fun Header(
    title: String,
    search: Route = Route.Search,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val compact = LocalWidth.current == WidthClass.Compact
    // A television's top bar names the tab and holds Search and the profile.
    if (LocalTv.current) return TvActionsRow(actions)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            Modifier.weight(1f),
            style = MaterialTheme.typography.headlineMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        actions()
        SearchEntry(search)
        if (compact) ProfileButton()
    }
}

@Composable
private fun TvActionsRow(actions: @Composable RowScope.() -> Unit) =
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically,
        content = actions,
    )

/** Search as an icon on a phone, the pill with a rail. */
@Composable
private fun SearchEntry(route: Route = Route.Search) {
    val nav = LocalNav.current
    if (LocalWidth.current == WidthClass.Compact)
        IconAction(R.drawable.ic_search, "Search", { nav.open(route) })
    else SearchPill(route)
}

/**
 * The profile's avatar, and its name when [named], opening the profile menu: switch profile, an
 * adult's preferences, and sign out.
 */
@Composable
fun ProfileButton(named: Boolean = false) {
    val nav = LocalNav.current
    val profile = nav.app.activeProfile ?: return
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    Box {
        Column(
            Modifier.clickable(null, tvIndication(LocalTv.current)) { open = true }
                .padding(6.dp)
                .semantics { contentDescription = "Profile: ${profile.name}" },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Avatar(profile, 32.dp)
            if (named)
                Text(
                    profile.name,
                    Modifier.widthIn(max = 64.dp),
                    fontSize = 11.sp,
                    color = Palette.secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
        }
        DropdownMenu(open, { open = false }) {
            MenuAction("Switch profile") {
                open = false
                scope.launch { nav.switchProfile() }
            }
            if (!nav.app.isKid)
                MenuAction("Preferences") {
                    open = false
                    nav.open(Route.Preferences())
                }
            MenuAction("Sign out") {
                open = false
                scope.launch { nav.app.signOut() }
            }
        }
    }
}

/** The tablet header's search field; it opens Search, where typing happens. */
@Composable
fun SearchPill(search: Route = Route.Search) {
    val nav = LocalNav.current
    Row(
        Modifier.widthIn(max = 320.dp)
            .fillMaxWidth()
            .height(48.dp)
            .clip(PillShape)
            .background(Palette.raised)
            .clickable { nav.open(search) }
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(painterResource(R.drawable.ic_search), null, tint = Palette.secondary)
        Text("Search", color = Palette.dim, fontSize = 16.sp)
    }
}

/**
 * The details header: Back, then Search on a phone or the search pill with a rail, then the page's
 * own [actions], such as its menu.
 */
@Composable
fun BackBar(label: String, actions: @Composable RowScope.() -> Unit = {}) {
    val nav = LocalNav.current
    // A remote's Back goes back, and the Search tab searches.
    if (LocalTv.current) return TvActionsRow(actions)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconAction(R.drawable.ic_back, label, { nav.back() })
        Spacer(Modifier.weight(1f))
        SearchEntry()
        actions()
    }
}

/** A menu item that shows a check while [checked]. */
@Composable
fun Checked(label: String, checked: Boolean, onClick: () -> Unit) {
    DropdownMenuItem(
        { Text(label) },
        onClick,
        trailingIcon =
            if (checked)
                ({ Icon(painterResource(R.drawable.ic_check), null, tint = Palette.accent) })
            else null,
    )
}

val Audience.label: String
    get() =
        if (this == Audience.unknown_default_open_api) ""
        else value.replaceFirstChar { it.uppercase() }

/** A menu's "For" and the three audiences under it, [current] checked. */
@Composable
fun AudienceChoices(current: Audience?, choose: (Audience) -> Unit) {
    Text(
        "For",
        Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        color = Palette.dim,
        style = MaterialTheme.typography.labelMedium,
    )
    Audience.entries
        .filter { it != Audience.unknown_default_open_api }
        .forEach { Checked(it.label, it == current) { choose(it) } }
}

@Composable
fun Chip(label: String, selected: Boolean, onClick: () -> Unit) {
    if (LocalTv.current)
        return TvButton(
            onClick,
            Modifier.semantics { this.selected = selected },
            container = if (selected) Palette.accent else Palette.tonal,
            rest = if (selected) Palette.onAccent else Palette.text,
        ) {
            Text(label, style = MaterialTheme.typography.labelLarge)
        }
    FilterChip(
        selected,
        onClick,
        { Text(label, style = MaterialTheme.typography.labelLarge) },
        leadingIcon =
            if (selected)
                ({ Icon(painterResource(R.drawable.ic_check), null, Modifier.size(18.dp)) })
            else null,
        shape = MaterialTheme.shapes.small,
        colors =
            FilterChipDefaults.filterChipColors(
                containerColor = Color.Transparent,
                labelColor = Palette.text,
                selectedContainerColor = Palette.accent,
                selectedLabelColor = Palette.onAccent,
                selectedLeadingIconColor = Palette.onAccent,
            ),
        border =
            FilterChipDefaults.filterChipBorder(
                true,
                selected,
                borderColor = Palette.outline,
                selectedBorderColor = Palette.accent,
            ),
    )
}

/**
 * The views a library screen switches between, under its header and bleeding past the content
 * padding to the window's edges, with [trailing] at the line's end. One view and nothing trailing
 * draws nothing.
 */
@Composable
fun <T> ViewTabs(
    views: List<T>,
    selected: T,
    label: (T) -> String,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    onSelect: (T) -> Unit,
) {
    if (views.size < 2 && trailing == null) return
    if (LocalTv.current) return TvViewTabs(views, selected, label, trailing, onSelect)
    val phone = LocalWidth.current.bottomBar
    // The content padding Shell gives the destination.
    val bleed = if (phone) 16.dp else 24.dp
    Column(
        Modifier.layout { measurable, constraints ->
            val extra = bleed.roundToPx()
            val placeable =
                measurable.measure(
                    constraints.copy(
                        minWidth = constraints.maxWidth + 2 * extra,
                        maxWidth = constraints.maxWidth + 2 * extra,
                    ),
                )
            layout(constraints.maxWidth, placeable.height) { placeable.place(-extra, 0) }
        },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f)
                    .horizontalScroll(rememberScrollState())
                    .padding(start = if (phone) 4.dp else 12.dp)
                    .selectableGroup(),
            ) {
                views.forEach { view ->
                    val current = view == selected
                    val interaction = remember { MutableInteractionSource() }
                    val focused by interaction.collectIsFocusedAsState()
                    Box(
                        Modifier.height(48.dp)
                            .widthIn(min = 48.dp)
                            .then(if (focused) Modifier.border(2.dp, Palette.accent) else Modifier)
                            .selectable(current, interaction, ripple(), role = Role.Tab) {
                                onSelect(view)
                            }
                            .padding(horizontal = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            label(view),
                            color = if (current) Palette.text else Palette.secondary,
                            fontWeight = if (current) FontWeight.Bold else null,
                            style = MaterialTheme.typography.labelLarge,
                        )
                        if (current)
                            Box(
                                Modifier.align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                                    .height(3.dp)
                                    .background(
                                        Palette.accent,
                                        RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp),
                                    ),
                            )
                    }
                }
            }
            trailing?.let {
                Row(
                    Modifier.padding(end = if (phone) 4.dp else 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    content = it,
                )
            }
        }
        HorizontalDivider(color = Palette.tonal)
    }
}

/** The television's view tabs, as its top bar's tabs, then [trailing]; no line under them. */
@Composable
private fun <T> TvViewTabs(
    views: List<T>,
    selected: T,
    label: (T) -> String,
    trailing: (@Composable RowScope.() -> Unit)?,
    onSelect: (T) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f).selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (views.size > 1)
                views.forEach { view ->
                    TvTab({ onSelect(view) }, view == selected) {
                        Text(label(view), style = MaterialTheme.typography.labelMedium)
                    }
                }
        }
        trailing?.let {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                content = it,
            )
        }
    }
}

/** Every details screen's keys, whose longest sets the one width of their column. */
private val DETAIL_KEYS =
    listOf("Audio", "Subtitles", "Video", "File", "Chapters", "Added", "Source")

/** A key and value row in a details list, such as Video. */
@Composable
fun KeyValue(key: String, value: @Composable () -> Unit) {
    val measurer = rememberTextMeasurer()
    val style = LocalTextStyle.current
    val density = LocalDensity.current
    val keyWidth =
        remember(style, density) {
            with(density) { DETAIL_KEYS.maxOf { measurer.measure(it, style).size.width }.toDp() } +
                16.dp
        }
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(key, Modifier.width(keyWidth), color = Palette.dim, maxLines = 1)
        Box(Modifier.weight(1f)) { value() }
    }
}

/** Why a screen's read failed, with Try again. */
@Composable
fun ErrorNote(text: String, retry: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(text, color = Palette.accent, textAlign = TextAlign.Center)
        Pill("Try again", retry)
    }
}

/** Asks before a destructive [confirm], with [text] under the [title] when there is one. */
@Composable
fun ConfirmDialog(
    title: String,
    text: String?,
    confirm: String,
    onConfirm: () -> Unit,
    onDone: () -> Unit,
) {
    AlertDialog(
        onDone,
        {
            TextButton(
                {
                    onDone()
                    onConfirm()
                },
            ) {
                Text(confirm, color = Palette.accent)
            }
        },
        dismissButton = { TextButton(onDone) { Text("Cancel") } },
        title = { Text(title) },
        text = text?.let { { Text(it) } },
        containerColor = Palette.raised,
    )
}

/**
 * A dialog asking for one name, with [extra] under it; [onSubmit] answers whether it was taken,
 * [error] why not.
 */
@Composable
fun NameDialog(
    title: String,
    confirm: String,
    initial: String,
    error: String?,
    onSubmit: suspend (String) -> Boolean,
    extra: @Composable () -> Unit = {},
    onDone: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDone,
        confirmButton = {
            TextButton(
                { scope.launch { if (onSubmit(name)) onDone() } },
                enabled = name.isNotBlank(),
            ) {
                Text(confirm)
            }
        },
        dismissButton = { TextButton(onDone) { Text("Cancel") } },
        title = { Text(title) },
        containerColor = Palette.raised,
        text = {
            Column {
                OutlinedTextField(
                    name,
                    { name = it },
                    Modifier.fillMaxWidth(),
                    label = { Text("Name") },
                    singleLine = true,
                )
                error?.let { Text(it, color = Palette.accent) }
                extra()
            }
        },
    )
}

/**
 * A password field, or [keyboardType] PIN's, that shows [error] under it; [onGo] runs on the
 * keyboard's Go.
 */
@Composable
internal fun SecretField(
    label: String,
    value: String,
    error: String?,
    modifier: Modifier = Modifier,
    keyboardType: KeyboardType = KeyboardType.Password,
    imeAction: ImeAction = ImeAction.Default,
    onGo: () -> Unit = {},
    onChange: (String) -> Unit,
) =
    OutlinedTextField(
        value,
        onChange,
        Modifier.fillMaxWidth().then(modifier),
        label = { Text(label) },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = imeAction),
        keyboardActions = KeyboardActions(onGo = { onGo() }),
        isError = error != null,
        supportingText = error?.let { { Text(it) } },
    )

@Composable
internal fun EmailField(value: String, modifier: Modifier = Modifier, onChange: (String) -> Unit) =
    OutlinedTextField(
        value,
        onChange,
        Modifier.fillMaxWidth().then(modifier),
        label = { Text("Email") },
        singleLine = true,
        keyboardOptions =
            KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
    )
