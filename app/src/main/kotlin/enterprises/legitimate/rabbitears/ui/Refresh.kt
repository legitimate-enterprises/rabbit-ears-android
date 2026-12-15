package enterprises.legitimate.rabbitears.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import enterprises.legitimate.rabbitears.kit.Rereads
import enterprises.legitimate.rabbitears.ui.theme.Palette
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Pull to refresh over a screen's scrolling [content]. [reload] reads what the screen shows again
 * and returns once it is applied, which the indicator waits for; the content stays as it is
 * meanwhile. A television has no pull: it shows [content] alone.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Refreshable(
    reload: suspend () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    // A remote cannot pull; a television's screens read on opening and on the server's live events.
    if (LocalTv.current) return Box(modifier.fillMaxSize(), content = content)
    val app = LocalNav.current.app
    val scope = rememberCoroutineScope()
    var refreshing by remember { mutableStateOf(false) }
    val state = rememberPullToRefreshState()
    PullToRefreshBox(
        refreshing,
        {
            refreshing = true
            scope.launch {
                try {
                    app.refresh(reload)
                } finally {
                    refreshing = false
                }
            }
        },
        modifier.fillMaxSize(),
        state,
        indicator = {
            PullToRefreshDefaults.Indicator(
                state,
                refreshing,
                Modifier.align(Alignment.TopCenter),
                containerColor = Palette.raised,
                color = Palette.accent,
            )
        },
        content = content,
    )
}

/**
 * A screen's value, read when a key changes and again on [reload]. A failed read, which is null,
 * leaves what was read before.
 */
class Loaded<T> {
    var value by mutableStateOf<T?>(null)
        internal set

    internal var read: suspend () -> T? = { null }

    suspend fun reload() {
        read()?.let { value = it }
    }
}

@Composable
fun <T> rememberLoaded(vararg keys: Any?, read: suspend () -> T?): Loaded<T> {
    val loaded = remember { Loaded<T>() }
    loaded.read = read
    LaunchedEffect(*keys) { loaded.reload() }
    return loaded
}

/**
 * Moves when what a screen shows reads again for the active profile's watch changes, as [Rereads]
 * decides: at once for a change to one of the items [shows] gives, and, for an [aggregate] list,
 * under its once-a-minute rule while the app is in view. A new [key], as another sort, starts the
 * rule afresh, the list having just read.
 */
@Composable
fun rememberWatchRevision(
    shows: () -> Set<String> = { emptySet() },
    aggregate: Boolean = false,
    key: Any? = null,
): Int {
    val live = LocalNav.current.app.live
    val rereads = remember(key, aggregate) { Rereads(aggregate) }
    var revision by remember { mutableIntStateOf(0) }
    var pending by remember { mutableIntStateOf(0) }
    val current by rememberUpdatedState(shows)
    val visible =
        LocalLifecycleOwner.current.lifecycle.currentStateFlow
            .collectAsState()
            .value
            .isAtLeast(Lifecycle.State.STARTED)
    LaunchedEffect(live, rereads) {
        live.watchChanges.collect {
            if (rereads.heard(it, current())) revision++
            // Restarts any wait, so one a read just ended does not read again.
            pending++
        }
    }
    LaunchedEffect(rereads, visible, pending) {
        rereads.shown(visible)
        delay(rereads.due() ?: return@LaunchedEffect)
        rereads.read()
        revision++
    }
    return revision
}
