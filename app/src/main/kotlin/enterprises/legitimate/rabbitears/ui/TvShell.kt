package enterprises.legitimate.rabbitears.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import enterprises.legitimate.rabbitears.kit.MusicPlayer
import kotlinx.coroutines.delay

/**
 * The television's shell, after the Apple TV app's: a top bar of tabs over the tab's content, and a
 * screen opened from it in the whole safe area without the bar. Moving focus along the bar shows
 * each tab, as the system's tab bar does; Search shows only once chosen, since it goes on to type.
 * Up from the content reaches the tab in view.
 */
@Composable
fun TvShell(nav: Navigator, tabs: List<Tab>, route: Route?, tabStates: SaveableStateHolder) {
    val tab = nav.tab
    val focus = remember { Tab.entries.associateWith { FocusRequester() } }
    var onBar by remember { mutableStateOf(false) }
    val back = TvBack.of(route != null, onBar, tab)
    BackHandler(back != TvBack.Exit) {
        when (back) {
            TvBack.Pop -> nav.back()
            TvBack.Bar -> focus.getValue(tab).requestFocus()
            // Focusing Home's tab shows it.
            TvBack.Home -> focus.getValue(Tab.Home).requestFocus()
            TvBack.Exit -> {}
        }
    }
    // The tab in view takes focus as the bar appears; a screen may take it from there.
    LaunchedEffect(route == null) {
        if (route == null && tab in tabs) focus.getValue(tab).requestFocus()
    }
    val screen = remember { FocusRequester() }
    var screenFocused by remember { mutableStateOf(false) }
    // A screen that places no focus of its own, once its content has come, gets it on its first.
    LaunchedEffect(route) {
        if (route == null) return@LaunchedEffect
        repeat(SCREEN_FOCUS_TRIES) {
            withFrameNanos {}
            delay(50)
            if (screenFocused) return@LaunchedEffect
            screen.requestFocus()
        }
    }
    Column(Modifier.fillMaxSize().padding(Tv.safeArea)) {
        nav.invites.banner?.let { TogetherBanner(it) }
        if (route == null) {
            Box(
                Modifier.fillMaxWidth()
                    .onFocusChanged { onBar = it.hasFocus }
                    .focusProperties {
                        onEnter = {
                            if (requestedFocusDirection == FocusDirection.Up)
                                focus.getValue(tab).requestFocus()
                        }
                    }
                    .focusGroup(),
            ) {
                // On every tab, so Left from the first tab reaches it: focusing a tab shows it.
                nav.music?.let { NowPlayingChip(it, Modifier.align(Alignment.CenterStart)) }
                Row(
                    Modifier.align(Alignment.Center).background(Tv.bar, CircleShape).padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    tabs.forEach {
                        TabButton(it, it == tab, focus.getValue(it)) { to ->
                            if (to != nav.tab) nav.select(to)
                        }
                    }
                }
                Box(Modifier.align(Alignment.CenterEnd).focusLift(Tv.LIFT_HEADER, fills = false)) {
                    ProfileButton()
                }
            }
            Spacer(Modifier.height(20.dp))
        }
        Destination(
            tab,
            route,
            Modifier.weight(1f).focusRequester(screen).onFocusChanged {
                screenFocused = it.hasFocus
            },
            0.dp,
            true,
            tabStates,
        )
    }
}

/** How many times, about 50 ms apart, a screen without focus is offered it as its content loads. */
private const val SCREEN_FOCUS_TRIES = 40

@Composable
private fun TabButton(tab: Tab, current: Boolean, focus: FocusRequester, select: (Tab) -> Unit) {
    FocusLift(
        { select(tab) },
        Modifier.focusRequester(focus)
            .onFocusChanged { if (it.isFocused && tab != Tab.Search) select(tab) }
            .semantics { selected = current },
        rest = if (current) Color.White else Tv.tabText,
    ) {
        Row(
            Modifier.background(Color.White.copy(alpha = if (current) 0.26f else 0f), CircleShape)
                .height(28.dp)
                .padding(horizontal = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (tab == Tab.Search)
                Icon(
                    painterResource(tab.icon),
                    null,
                    Modifier.size(14.dp),
                    LocalContentColor.current,
                )
            Text(stringResource(tab.label), style = MaterialTheme.typography.labelMedium)
        }
    }
}

/** The song playing, at the bar's start; it opens Now playing. */
@Composable
private fun NowPlayingChip(player: MusicPlayer, modifier: Modifier) {
    val song = player.current ?: return
    val nav = LocalNav.current
    FocusLift(
        { nav.open(Route.NowPlaying()) },
        // Beneath the lift, so the focused fill covers it.
        modifier.background(Tv.bar, CircleShape),
        scale = Tv.LIFT_SMALL,
    ) {
        Row(
            Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AlbumArt(song.albumId, song.posterUrl, 26.dp, 13.dp)
            Column(Modifier.widthIn(max = 150.dp).padding(end = 8.dp)) {
                Text(
                    song.title,
                    fontSize = 14.sp,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    song.artistName,
                    color = LocalContentColor.current.copy(alpha = 0.7f),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
