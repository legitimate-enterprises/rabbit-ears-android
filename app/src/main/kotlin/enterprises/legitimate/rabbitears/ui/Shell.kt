package enterprises.legitimate.rabbitears.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.plus
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import enterprises.legitimate.rabbitears.R
import enterprises.legitimate.rabbitears.RabbitEarsApp
import enterprises.legitimate.rabbitears.SystemCapabilities
import enterprises.legitimate.rabbitears.api.models.ItemKind
import enterprises.legitimate.rabbitears.kit.AppModel
import enterprises.legitimate.rabbitears.kit.AppModel.Phase
import enterprises.legitimate.rabbitears.kit.Backoff
import enterprises.legitimate.rabbitears.kit.CatalogModel
import enterprises.legitimate.rabbitears.kit.DeepLink
import enterprises.legitimate.rabbitears.kit.LaunchPace
import enterprises.legitimate.rabbitears.kit.LaunchStage
import enterprises.legitimate.rabbitears.kit.LibrarySection
import enterprises.legitimate.rabbitears.kit.OfflineLibrary
import enterprises.legitimate.rabbitears.kit.ServerEndpoint
import enterprises.legitimate.rabbitears.kit.SyncSession
import enterprises.legitimate.rabbitears.kit.TitleState
import enterprises.legitimate.rabbitears.kit.downloadExpansion
import enterprises.legitimate.rabbitears.kit.keepArt
import enterprises.legitimate.rabbitears.ui.theme.Palette
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val RECONNECT_MS = Backoff.LONGEST

enum class Tab(
    @StringRes val label: Int,
    @DrawableRes val icon: Int,
    /** The library kind the server must have for this tab to show; Home always shows. */
    val section: LibrarySection? = null,
    /** Only a television's top bar shows it; elsewhere Search opens from each page's header. */
    val tvOnly: Boolean = false,
) {
    Home(R.string.tab_home, R.drawable.ic_home),
    TV(R.string.tab_tv, R.drawable.ic_tv, LibrarySection.tv),
    Movies(R.string.tab_movies, R.drawable.ic_movies, LibrarySection.movies),
    Music(R.string.tab_music, R.drawable.ic_music, LibrarySection.music),
    YouTube(R.string.tab_youtube, R.drawable.ic_youtube, LibrarySection.youtube),
    Search(R.string.tab_search, R.drawable.ic_search, tvOnly = true);

    companion object {
        /** The tabs to show, in bar order, for the libraries the server has. */
        fun shown(sections: Set<LibrarySection>, tv: Boolean): List<Tab> = entries.filter {
            (it.section == null || it.section in sections) && (tv || !it.tvOnly)
        }
    }
}

/** The window's capabilities, whose display is the one the player and Details report. */
val LocalCapabilities = staticCompositionLocalOf<SystemCapabilities> { error("no capabilities") }

@Composable
fun Root(app: AppModel) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val process = context.applicationContext as RabbitEarsApp
    val capabilities = remember { SystemCapabilities(context) }
    val tv = process.tv
    // The session outlives the activity; only a cold start restores it.
    LaunchedEffect(app) { if (app.phase == Phase.Starting) app.restore() }
    // Music belongs to the profile browsing; choosing another or signing out ends it.
    LaunchedEffect(app.phase) { if (app.phase != Phase.Browsing) process.stopMusic() }
    // At Who's watching, a held link's profile is made active when it asks no PIN, tried once.
    val link = app.link
    LaunchedEffect(link, app.phase) {
        val step = link?.step(app.phase, app.profiles, null) { false }
        if (step !is DeepLink.Step.Choose) return@LaunchedEffect
        app.link = link.copy(profileId = null)
        runCatching { app.choose(step.profile) }
    }
    val launching = app.launching
    val covering = launching.covering
    // The splash has faded out whole, so what is beneath can be read and tapped.
    var revealed by remember { mutableStateOf(false) }
    LaunchedEffect(covering) {
        if (!covering) delay(LaunchPace.FADE_OUT.toLong())
        revealed = !covering
    }
    // One store for every screen that draws artwork or avatars, from Who's watching on; none before
    // the device has a token.
    val signedIn = app.api
    val artwork =
        remember(signedIn) {
            signedIn?.let { ArtworkStore(it, process.downloads.store::art) { app.offline } }
        }
    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
        BoxWithConstraints {
            CompositionLocalProvider(
                // A television takes the wide layouts, whatever its density makes of its width.
                LocalWidth provides
                    if (tv) WidthClass.Expanded else WidthClass.of(maxWidth.value.toInt()),
                LocalTv provides tv,
                LocalArtwork provides artwork,
                LocalCapabilities provides capabilities,
            ) {
                Box(if (revealed) Modifier else Modifier.clearAndSetSemantics {}) {
                    when (app.phase) {
                        // The splash covers it.
                        Phase.Starting -> {}
                        Phase.Unreachable ->
                            Unreachable(
                                app.lastServer,
                                app.needsLibrary,
                                { scope.launch { app.restore() } },
                                { scope.launch { app.signOut() } },
                            )
                        Phase.SignedOut -> SignIn(app)
                        Phase.ChoosingHousehold -> WhichHousehold(app)
                        Phase.ChoosingProfile -> Who(app)
                        Phase.Browsing -> if (launching.introduced || !covering) Browse(app)
                    }
                }
                if (covering || !revealed) key(launching.raised) { LaunchSplash(app, covering) }
            }
        }
    }
}

@Composable
private fun LibraryUnavailable() {
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Can’t load the library", style = MaterialTheme.typography.headlineMedium)
        Text(nav.catalog.error.orEmpty(), color = Palette.secondary)
        Pill("Try again", { scope.launch { nav.catalog.load() } })
    }
}

/** [needsLibrary]: no library to open offline until the server sends one. */
@Composable
private fun Unreachable(
    server: String,
    needsLibrary: Boolean,
    retry: () -> Unit,
    signOut: () -> Unit,
) {
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (needsLibrary)
            Text(
                "Your library needs an update, and the server can’t be reached.",
                color = Palette.secondary,
                textAlign = TextAlign.Center,
            )
        else Text("Can’t reach the server", style = MaterialTheme.typography.headlineMedium)
        val endpoint = ServerEndpoint.parse(server)
        Text(endpoint?.typed ?: server, color = Palette.secondary)
        if (endpoint?.encrypted == false) NotEncryptedTag()
        Pill("Try again", retry, primary = true)
        Pill("Sign out", signOut)
    }
}

/** One profile's catalog, artwork and screen stack, rebuilt when the profile changes. */
@Composable
private fun Browse(app: AppModel) {
    val api = app.api ?: return
    val profile = app.activeProfile ?: return
    val session = app.sync ?: return
    val process = LocalContext.current.applicationContext as RabbitEarsApp
    val downloads = process.downloads
    // The tab shown outlives the process and a profile switch; the screens over it do neither.
    val tab = rememberSaveable { mutableStateOf(Tab.Home) }
    val nav =
        remember(api, profile.id, session) {
            val offline =
                OfflineLibrary(downloads.store, session.replica, profile.id) { app.offline }
            val catalog =
                CatalogModel(
                    api,
                    session.replica,
                    session.queue,
                    profile.id,
                    offline,
                    profile.hideKidsContent == true,
                )
            Navigator(app, catalog, process.music(api, profile.id), downloads, tab, process.tv)
        }
    val scope = rememberCoroutineScope()
    LaunchReports(app, nav, session)
    // Back online, what the profile downloaded is brought up to date.
    LaunchedEffect(nav, app.offline) {
        if (!app.offline) downloads.sync(api, profile.id, session.replica.downloadExpansion())
    }
    // Both read the replica, so again once the first snapshot or a library change lands.
    LaunchedEffect(nav, downloads.store.state, app.live.library) { nav.readPlayable() }
    val onDevice =
        downloads.store.state.titles.values
            .filter { it.state == TitleState.OnDevice }
            .map { it.itemId }
    LaunchedEffect(nav, app.offline, onDevice, app.live.library) {
        if (!app.offline) downloads.store.keepArt(api, session.replica)
    }
    // The catalog reads the replica again after commits to what it shows, the first snapshot's
    // among them; once loaded, it waits a second first, so a burst of commits costs one read.
    val live = app.live
    LaunchedEffect(nav, live.library, live.household) {
        if (nav.catalog.loaded) delay(1_000)
        nav.catalog.load()
    }
    // A held link acts once this profile's catalog is read, and only once.
    val link = app.link
    LaunchedEffect(nav, link, nav.catalog.loaded) {
        link ?: return@LaunchedEffect
        if (app.offline) nav.readPlayable()
        val catalog = nav.catalog.catalog.takeIf { nav.catalog.loaded }
        val step = link.step(app.phase, app.profiles, catalog, nav::canPlay)
        if (step == DeepLink.Step.Wait) return@LaunchedEffect
        // Albums are not titles; one the profile hears opens, for item and play alike. Asked
        // before the link is spent, which restarts this effect.
        val album = step == DeepLink.Step.NotAvailable && nav.musicLibrary.hasAlbum(link.itemId)
        app.link = null
        when (step) {
            is DeepLink.Step.Open -> nav.open(Route.Details(step.itemId))
            is DeepLink.Step.Play ->
                step.start.let { nav.play(it.itemId, it.positionMs, editionId = it.editionId) }
            DeepLink.Step.NotAvailable ->
                if (album) nav.open(Route.Album(link.itemId)) else live.notice = "Not available"
            else -> {}
        }
    }
    LaunchedEffect(nav) { live.watchChanges.collect { nav.catalog.watched(it) } }
    LaunchedEffect(nav, app.offline) { nav.downloadedFilter.offline(app.offline) }
    // Browsing downloads, the server is asked again now and then.
    LaunchedEffect(app.offline) {
        while (app.offline) {
            delay(RECONNECT_MS)
            app.reconnect()
        }
    }
    // In view, the server's live events and the replica's sync keep what is shown current; out of
    // view nothing is asked.
    LifecycleStartEffect(nav) {
        val following = scope.launch { if (live.follow(api)) app.signOut() }
        val sync = app.sync?.also { it.follow() }
        onStopOrDispose {
            following.cancel()
            sync?.unfollow()
        }
    }
    // The stars on pages and in menus read the replica, again on each change to its favorites.
    LaunchedEffect(nav, live.favorites) { nav.favorites.load() }
    // Hide kids' content belongs to the profile, so a change made on another device reaches the
    // profile read again on returning to the foreground and on a household change, and the catalog
    // follows it.
    LifecycleEventEffect(Lifecycle.Event.ON_START) {
        if (!app.offline) scope.launch { app.reload() }
        scope.launch { app.returnToPublic() }
    }
    LaunchedEffect(nav, live.household) { if (live.household > 0 && !app.offline) app.reload() }
    LaunchedEffect(nav, profile.hideKidsContent) {
        nav.catalog.hideKids(profile.hideKidsContent == true)
    }
    // The tabs follow the libraries the server has, read again on sign-in, on a library change and
    // on returning to the foreground.
    LaunchedEffect(nav, app.offline) { app.loadLibrarySections() }
    LaunchedEffect(nav) { live.events.collect { app.librariesChanged(it) } }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { scope.launch { app.loadLibrarySections() } }
    LaunchedEffect(nav, live.stations) { if (live.stations > 0) nav.stations.load() }
    LaunchedEffect(nav, live.playlists) { if (live.playlists > 0) nav.playlists.load() }
    // The Watch Together banner reads them again on each of its events, on a resync and on
    // returning to the foreground.
    LaunchedEffect(nav, live.together) { if (!app.offline) nav.invites.refresh() }
    LifecycleEventEffect(Lifecycle.Event.ON_START) {
        if (!app.offline) scope.launch { nav.invites.refresh() }
    }
    // Back in the foreground, following again resumes where the stream stood, and a music
    // station's wait the device slept through is armed again. The video station rejoins on its own
    // screen's start.
    LifecycleEventEffect(Lifecycle.Event.ON_START) { nav.music?.station?.resume() }
    CompositionLocalProvider(LocalNav provides nav) {
        Box {
            Shell(nav)
            Notice(live)
        }
    }
}

/**
 * Says the catalog's and Home's part of a launch to its splash. With no replica the catalog's read
 * waits on the next snapshot, which none brings while offline.
 */
@Composable
private fun LaunchReports(app: AppModel, nav: Navigator, session: SyncSession) {
    val launching = app.launching
    val catalog = nav.catalog
    val homeShows = nav.tab == Tab.Home && !catalog.unavailable
    // Rows to show, or the answer that there are none.
    val homeReady = !homeShows || nav.home.loaded || nav.home.rows.isNotEmpty()
    LaunchedEffect(nav, catalog.loaded, homeShows, homeReady, app.offline) {
        val empty = session.replica.isEmpty
        when {
            catalog.loaded -> launching.begin(LaunchStage.Loading)
            empty && app.offline -> {}
            empty ->
                return@LaunchedEffect launching.begin(
                    if (session.outdated) LaunchStage.Updating else LaunchStage.Downloading,
                )
            else -> return@LaunchedEffect launching.begin(LaunchStage.Loading)
        }
        if (homeShows) launching.begin(LaunchStage.Home)
        if (homeReady) launching.handOff()
    }
}

@Composable
fun Shell(nav: Navigator) {
    val tab = nav.tab
    val shown = nav.app.librarySections
    val tv = LocalTv.current
    val tabs = Tab.shown(shown, tv)
    // Above the player's early return, so a tab's places outlast playing from it.
    val tabStates = rememberSaveableStateHolder()
    // A tab whose library the server lacks goes away, and its screens with it.
    val staying = LibrarySection.stay(tab.section, shown)
    LaunchedEffect(shown) { if (tab.section != staying) nav.home() }
    val select = nav::select
    BackHandler(nav.stack.isNotEmpty()) { nav.back() }
    val route = nav.stack.lastOrNull()
    LaunchedEffect(route) { nav.shown(route) }
    val music = nav.music
    music?.alert?.let {
        AlertDialog(
            { music.alert = null },
            { TextButton({ music.alert = null }) { Text("OK") } },
            text = { Text(it) },
            containerColor = Palette.raised,
        )
    }
    // The player and Now playing take the whole window, over the bar or rail.
    if (route is Route.Player) return Player(route)
    if (route is Route.NowPlaying) return NowPlaying(route)
    if (route is Route.Tune) return StationPlayer(route)
    if (tv) return TvShell(nav, tabs, route, tabStates)
    // The expanded Music tab shows the now-playing pane in place of the bar, but not for a station.
    val pane =
        tab == Tab.Music &&
            route == null &&
            LocalWidth.current == WidthClass.Expanded &&
            music?.station == null
    val bar = music?.showing == true && !pane
    // The banner takes the status bar's inset, so what it pushes down does not pad for it again.
    val banner = nav.invites.banner
    Column {
        banner?.let { TogetherBanner(it) }
        val below =
            if (banner == null) Modifier
            else Modifier.consumeWindowInsets(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
        if (LocalWidth.current.bottomBar) {
            Column(Modifier.weight(1f).then(below)) {
                Destination(tab, route, Modifier.weight(1f), 16.dp, true)
                if (bar) music?.let { MiniPlayer(it) }
                BottomBar(tabs, tab, select)
            }
        } else {
            Row(Modifier.weight(1f).then(below)) {
                Rail(tabs, tab, select)
                VerticalDivider(color = Palette.divider)
                Column(Modifier.weight(1f)) {
                    Destination(tab, route, Modifier.weight(1f), 24.dp, !bar)
                    if (bar) music?.let { NowPlayingBar(it) }
                }
            }
        }
    }
}

@Composable
private fun BottomBar(tabs: List<Tab>, selected: Tab, onSelect: (Tab) -> Unit) {
    NavigationBar(containerColor = Palette.raised) {
        val colors =
            NavigationBarItemDefaults.colors(
                selectedIconColor = Palette.accent,
                selectedTextColor = Palette.text,
                indicatorColor = Palette.indicator,
                unselectedIconColor = Palette.secondary,
                unselectedTextColor = Palette.secondary,
            )
        tabs.forEach {
            NavigationBarItem(
                selected = it == selected,
                onClick = { onSelect(it) },
                icon = { Icon(painterResource(it.icon), contentDescription = null) },
                label = { TabLabel(it, it == selected) },
                colors = colors,
            )
        }
    }
}

@Composable
private fun Rail(tabs: List<Tab>, selected: Tab, onSelect: (Tab) -> Unit) {
    NavigationRail(
        containerColor = Palette.ground,
        modifier = Modifier.width(80.dp).fillMaxHeight(),
        header = {
            Box(Modifier.height(40.dp), contentAlignment = Alignment.Center) {
                Icon(
                    painterResource(R.drawable.ic_logo),
                    contentDescription = stringResource(R.string.app_name),
                    tint = Palette.accent,
                )
            }
        },
    ) {
        val colors =
            NavigationRailItemDefaults.colors(
                selectedIconColor = Palette.accent,
                selectedTextColor = Palette.text,
                indicatorColor = Palette.indicator,
                unselectedIconColor = Palette.secondary,
                unselectedTextColor = Palette.secondary,
            )
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            tabs.forEach {
                NavigationRailItem(
                    selected = it == selected,
                    onClick = { onSelect(it) },
                    icon = { Icon(painterResource(it.icon), contentDescription = null) },
                    label = { TabLabel(it, it == selected) },
                    colors = colors,
                )
            }
        }
        Spacer(Modifier.weight(1f))
        Box(Modifier.padding(bottom = 16.dp)) { ProfileButton(named = true) }
    }
}

@Composable
private fun TabLabel(tab: Tab, selected: Boolean) {
    Text(
        stringResource(tab.label),
        style = MaterialTheme.typography.labelMedium,
        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
    )
}

@Composable
internal fun Destination(
    tab: Tab,
    route: Route?,
    modifier: Modifier,
    gutter: Dp,
    bottom: Boolean,
    tabStates: SaveableStateHolder? = null,
) {
    // The bottom bar, the rail or the now-playing bar already pads for the system bars on its
    // side.
    val sides =
        if (LocalWidth.current.bottomBar) WindowInsetsSides.Top + WindowInsetsSides.Horizontal
        else if (bottom) WindowInsetsSides.Top + WindowInsetsSides.End + WindowInsetsSides.Bottom
        else WindowInsetsSides.Top + WindowInsetsSides.End
    // An occasion's wash spans the gutters and the status bar too, behind the content.
    Box(
        modifier
            .fillMaxSize()
            .occasionWash((route as? Route.Occasion)?.occasion)
            .padding(horizontal = gutter)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(sides)),
    ) {
        when (route) {
            is Route.Details -> key(route.id) { Details(route.id) }
            Route.Search -> Search()
            Route.YouTubeSearch -> YouTubeSearch()
            is Route.Person -> PersonScreen(route.id)
            is Route.Artist -> ArtistScreen(route.id)
            is Route.Album -> AlbumScreen(route.id)
            is Route.Playlist -> PlaylistScreen(route.id)
            is Route.Collection -> CollectionScreen(route.id)
            is Route.Occasion -> OccasionScreen(route.occasion)
            is Route.Channel -> ChannelScreen(route.id)
            is Route.Video -> key(route.id) { VideoScreen(route.id) }
            is Route.Station -> StationScreen(route.id)
            is Route.StationEditor -> StationEditor(route.stationId)
            is Route.Preferences -> Preferences(route.section)
            Route.Password -> ChangePassword()
            Route.Pin -> ChangePin()
            Route.Friends -> Friends()
            Route.LinkTV -> LinkTV()
            Route.WhatsNew -> WhatsNew()
            Route.Troubleshooting -> TroubleshootingPage()
            else ->
                if (LocalNav.current.catalog.unavailable) LibraryUnavailable()
                else if (tabStates != null) TvTab(tabStates, tab) { TabContent(tab) }
                else TabContent(tab)
        }
    }
}

@Composable
private fun TabContent(tab: Tab) =
    when (tab) {
        Tab.Home -> Home()
        Tab.TV -> Grid(ItemKind.show)
        Tab.Movies -> Grid(ItemKind.movie)
        Tab.Music -> MusicTab()
        Tab.YouTube -> YouTubeTab()
        Tab.Search -> Search()
    }
