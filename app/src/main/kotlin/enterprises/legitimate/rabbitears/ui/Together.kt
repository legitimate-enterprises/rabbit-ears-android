package enterprises.legitimate.rabbitears.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.plus
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleStartEffect
import enterprises.legitimate.rabbitears.R
import enterprises.legitimate.rabbitears.api.apis.TogetherApi.ScopeLeaveWatchTogether
import enterprises.legitimate.rabbitears.api.models.WatchTogether
import enterprises.legitimate.rabbitears.api.models.WatchTogetherKind
import enterprises.legitimate.rabbitears.api.models.WatchTogetherMember
import enterprises.legitimate.rabbitears.kit.HoldMark
import enterprises.legitimate.rabbitears.kit.HoldRow
import enterprises.legitimate.rabbitears.kit.ProfileColors
import enterprises.legitimate.rabbitears.kit.WatchTogetherModel
import enterprises.legitimate.rabbitears.ui.theme.Palette
import kotlinx.coroutines.launch

/**
 * Polls while the screen shows and the app is in view, and opens the player when a member starts
 * playback. In the background nothing is asked.
 */
@Composable
fun rememberTogether(itemId: String, title: String? = null): WatchTogetherModel? {
    val nav = LocalNav.current
    val together = nav.together(itemId) ?: return null
    val scope = rememberCoroutineScope()
    SideEffect { together.onStart = { position -> nav.play(itemId, position, title = title) } }
    LifecycleStartEffect(together) {
        val polling = scope.launch { together.run() }
        onStopOrDispose { polling.cancel() }
    }
    // An invitation opened or ended shows at once, not at the next poll.
    val heard = nav.app.live.together
    LaunchedEffect(together, heard) {
        if (heard > 0 && together.current == null) together.refresh()
    }
    return together
}

/** Watch together's entry in a page's More menu: start, join or leave, as the model stands. */
@Composable
fun TogetherEntry(together: WatchTogetherModel, close: () -> Unit) {
    val scope = LocalNav.current.togetherScope
    val join = together.joinLabel
    when {
        together.lobby || together.inSync ->
            MenuAction("Leave Watch together") {
                close()
                scope.launch { together.leave(ScopeLeaveWatchTogether.self) }
            }
        join != null ->
            MenuAction(join) {
                close()
                scope.launch { together.join() }
            }
        else ->
            MenuAction("Watch together") {
                close()
                scope.launch { together.open() }
            }
    }
}

/** The lobby, while this device is in one no member has played yet, and any error. */
@Composable
fun TogetherLobby(together: WatchTogetherModel) {
    together.error?.let { Text(it, color = Palette.dim, fontSize = 13.sp, lineHeight = 18.sp) }
    val members = together.current?.members?.takeIf { together.lobby } ?: return
    Column(
        Modifier.fillMaxWidth()
            .background(Palette.raised, RoundedCornerShape(16.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                painterResource(R.drawable.ic_people),
                null,
                Modifier.size(18.dp),
                tint = Palette.accent,
            )
            Text(together.lobbyHeading, fontWeight = FontWeight.SemiBold)
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            members.zip(together.chips).forEach { (member, label) ->
                Row(
                    Modifier.background(Palette.tonal, CircleShape)
                        .padding(start = 4.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Initial(member, 24.dp)
                    Text(label, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
        Text(
            "The lobby will stay open until someone presses play.",
            color = Palette.dim,
            fontSize = 13.sp,
            lineHeight = 18.sp,
        )
    }
}

/** A member's initial on a color of their own. */
@Composable
private fun Initial(member: WatchTogetherMember, size: Dp) {
    // shortcut: a profile outside the household shows its color by id, not one it stored; read
    // the replica's people if that is seen.
    val color =
        LocalNav.current.app.profiles.firstOrNull { it.id == member.accountId }?.color
            ?: ProfileColors.shown(member.accountId)
    Box(
        Modifier.size(size).background(Color(ProfileColors.argb(color)), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            member.name.take(1).uppercase(),
            color = Color.White,
            fontSize = (size.value * 0.45f).sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

/**
 * Offers the newest open Watch Together this device is not in, across the top of the app below the
 * status bar. Join opens the title's details, which opens the player if it already plays.
 */
@Composable
fun TogetherBanner(t: WatchTogether) {
    val nav = LocalNav.current
    val scope = nav.togetherScope
    Column(
        Modifier.fillMaxWidth()
            .background(Palette.raised)
            .windowInsetsPadding(
                WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
            )
            .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                t.members.take(3).forEach { Initial(it, 28.dp) }
            }
            Text(nav.invites.text(t), Modifier.weight(1f), fontSize = 14.sp, lineHeight = 20.sp)
        }
        Row(
            Modifier.align(Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TextButton({ nav.invites.dismiss(t.id) }) { Text("Dismiss", color = Palette.text) }
            Pill(
                "Join",
                {
                    scope.launch {
                        val error = nav.invites.join(t)
                        if (error != null) nav.app.live.notice = error
                        else if (t.kind == WatchTogetherKind.video) nav.open(Route.Video(t.itemId))
                        else nav.open(Route.Details(t.itemId))
                    }
                },
                primary = true,
            )
        }
    }
}

/** Asked on closing the player while others are in it; dismissing it keeps watching. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LeavingSheet(body: String, keep: () -> Unit, leave: () -> Unit, endForAll: () -> Unit) {
    ModalBottomSheet(
        keep,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Palette.raised,
    ) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 24.dp)) {
            Text("Leaving the player", style = MaterialTheme.typography.titleLarge)
            Text(
                body,
                Modifier.padding(top = 8.dp, bottom = 12.dp),
                color = Palette.secondary,
            )
            listOf(
                    Triple("Keep watching", Palette.accent, keep),
                    Triple("Leave Watch Together", Palette.text, leave),
                    Triple("End for all", Palette.bad, endForAll),
                )
                .forEach { (label, color, onClick) ->
                    TextButton(onClick, Modifier.fillMaxWidth()) {
                        Text(
                            label,
                            Modifier.fillMaxWidth(),
                            color = color,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
        }
    }
}

@Composable
fun SyncChip(label: String, onLeave: () -> Unit) {
    Row(
        Modifier.height(40.dp)
            .background(Palette.ok.copy(alpha = 0.16f), RoundedCornerShape(20.dp))
            .padding(start = 14.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(painterResource(R.drawable.ic_people), null, Modifier.size(18.dp), tint = Palette.ok)
        Text(label, color = Palette.ok, fontWeight = FontWeight.Medium, fontSize = 14.sp)
        Text(
            "Leave",
            Modifier.background(Palette.tonal, RoundedCornerShape(16.dp))
                .clickable(onClick = onLeave)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

/**
 * Over the paused player while a hold lasts: who is yet to be ready. With [finishing] every row is
 * ticked and the card fades out over the ticks' time. It takes no touches, so the controls beneath
 * stay usable.
 */
@Composable
fun WaitingForEveryone(rows: List<HoldRow>, finishing: Boolean, modifier: Modifier = Modifier) {
    val shown by
        animateFloatAsState(
            if (finishing) 0f else 1f,
            tween(WatchTogetherModel.READY_TICKED_MS.toInt()),
            label = "waiting",
        )
    Box(
        modifier
            .fillMaxSize()
            .graphicsLayer { alpha = shown }
            .background(Color.Black.copy(alpha = 0.6f)),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            Modifier.padding(top = 72.dp, start = 24.dp, end = 24.dp)
                .widthIn(max = 380.dp)
                .background(Palette.raised, RoundedCornerShape(20.dp))
                .padding(20.dp),
        ) {
            Text("Waiting for everyone", fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text(
                "Playback starts when everyone is ready.",
                Modifier.padding(top = 4.dp, bottom = 12.dp),
                color = Palette.secondary,
                fontSize = 14.sp,
            )
            rows.forEach { row ->
                Row(
                    Modifier.height(32.dp).alpha(if (row.dimmed) 0.45f else 1f).semantics(true) {},
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LaunchMark(
                        spinning = row.mark == HoldMark.Spinner,
                        done = row.mark == HoldMark.Ready,
                        diameter = 20.dp,
                    )
                    Text(
                        buildAnnotatedString {
                            append(row.name)
                            withStyle(SpanStyle(color = Palette.dim)) { append(" ${row.details}") }
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontSize = 15.sp,
                    )
                }
            }
        }
    }
}
