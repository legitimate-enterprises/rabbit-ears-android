package enterprises.legitimate.rabbitears.ui

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import enterprises.legitimate.rabbitears.kit.AppModel
import enterprises.legitimate.rabbitears.kit.CatalogModel
import enterprises.legitimate.rabbitears.kit.CollectionsModel
import enterprises.legitimate.rabbitears.kit.DownloadedFilter
import enterprises.legitimate.rabbitears.kit.Downloads
import enterprises.legitimate.rabbitears.kit.FavoritesModel
import enterprises.legitimate.rabbitears.kit.Filters
import enterprises.legitimate.rabbitears.kit.FriendsModel
import enterprises.legitimate.rabbitears.kit.HomeModel
import enterprises.legitimate.rabbitears.kit.HomeRowsModel
import enterprises.legitimate.rabbitears.kit.MusicModel
import enterprises.legitimate.rabbitears.kit.MusicPlayer
import enterprises.legitimate.rabbitears.kit.OccasionsModel
import enterprises.legitimate.rabbitears.kit.PlaylistRun
import enterprises.legitimate.rabbitears.kit.PlaylistsModel
import enterprises.legitimate.rabbitears.kit.ProgressModel
import enterprises.legitimate.rabbitears.kit.StationsModel
import enterprises.legitimate.rabbitears.kit.WatchTogetherInvites
import enterprises.legitimate.rabbitears.kit.WatchTogetherModel
import enterprises.legitimate.rabbitears.kit.YouTubeModel
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch

/** A screen pushed over the current tab. */
sealed interface Route {
    data class Details(val id: String) : Route

    data object Search : Route

    /** Search over YouTube's video titles, which the YouTube tab's Search opens. */
    data object YouTubeSearch : Route

    /**
     * [audioTrackId] is the details screen's pick. [title] names a video, which the catalog does
     * not hold. [run] is the playlist or Shuffle being played, which goes on to its next row and
     * names each row's edition. [editionId] is the edition picked in details; none plays the
     * default.
     */
    data class Player(
        val itemId: String,
        val startMs: Long = 0,
        val audioTrackId: String? = null,
        val title: String? = null,
        val run: PlaylistRun? = null,
        val editionId: String? = null,
    ) : Route

    data class Person(val id: String) : Route

    data class Artist(val id: String) : Route

    data class Album(val id: String) : Route

    data class Playlist(val id: String) : Route

    data class Collection(val id: String) : Route

    /** An occasion in season; carries it whole, as its screen shows its name and colors. */
    data class Occasion(val occasion: enterprises.legitimate.rabbitears.api.models.ActiveOccasion) :
        Route

    /** Now playing over everything, with Up next open when [queue]. */
    data class NowPlaying(val queue: Boolean = false) : Route

    data class Channel(val id: String) : Route

    data class Station(val id: String) : Route

    data class StationEditor(val stationId: String? = null) : Route

    /** Preferences' list of sections, or with [section] that section's page. */
    data class Preferences(val section: PreferenceSection? = null) : Route

    /** Account's Password and PIN pages. */
    data object Password : Route

    data object Pin : Route

    data object Friends : Route

    /** This phone's Link a TV. */
    data object LinkTV : Route

    /** Preferences' What's new. */
    data object WhatsNew : Route

    /** Preferences' Troubleshooting. */
    data object Troubleshooting : Route

    /** Tuned in to a movies or TV station; a music station plays in the music player. */
    data class Tune(val station: enterprises.legitimate.rabbitears.api.models.Station) : Route

    data class Video(val id: String) : Route
}

/**
 * Whether a television never shows [this]: the screens of editing stations, friends, the account,
 * linking a TV and what a device keeps. A phone's Preferences pages are among them.
 */
val Route.hiddenOnTv: Boolean
    get() =
        when (this) {
            is Route.StationEditor,
            Route.Friends,
            Route.LinkTV,
            Route.Password,
            Route.Pin -> true
            is Route.Preferences ->
                section in
                    setOf(
                        PreferenceSection.Downloads,
                        PreferenceSection.ThisPhone,
                        PreferenceSection.Friends,
                        PreferenceSection.Account,
                    )
            else -> false
        }

/**
 * The browsing state of one profile: its catalog, music, YouTube, playlists, collections and
 * stations, and the screens pushed over the tabs. [music] is the process's player. [tab] holds the
 * tab shown, so a holder that outlives this navigator opens the next one on it.
 */
class Navigator(
    val app: AppModel,
    val catalog: CatalogModel,
    val music: MusicPlayer? = null,
    downloads: Downloads? = null,
    tab: MutableState<Tab> = mutableStateOf(Tab.Home),
    /** On a television: no downloads, and [open] drops the screens [hiddenOnTv] names. */
    val tv: Boolean = false,
) {
    val downloads = downloads.takeIf { !tv }
    private val offline = catalog.offline
    val downloadedFilter = DownloadedFilter()

    /** Each list's filters by its name, kept while the app runs and gone on the next launch. */
    val listFilters = mutableStateMapOf<String, Filters>()
    private var playableIds by mutableStateOf(emptySet<String>())

    /** What this device can play, as [readPlayable] last read it, for a composable to follow. */
    fun playable(): Set<String>? = playableIds.takeIf { offline != null }

    /** Reads again what this device can play, as on each change to the downloads. */
    suspend fun readPlayable() {
        playableIds = offline?.playableIds().orEmpty()
    }

    /** Whether [itemId] plays now: from the server, or from this device while the server is out. */
    fun canPlay(itemId: String) = !app.offline || playable()?.contains(itemId) == true

    var tab by tab
        private set

    private val stacks = Tab.entries.associateWith { mutableStateListOf<Route>() }

    /** The id of what the screen shown is about, whose own Go to a menu leaves out. */
    val page: String?
        get() =
            when (val route = stack.lastOrNull()) {
                is Route.Details -> route.id
                is Route.Video -> route.id
                is Route.Channel -> route.id
                is Route.Artist -> route.id
                is Route.Album -> route.id
                is Route.Playlist -> route.id
                is Route.Collection -> route.id
                else -> null
            }

    /** The screens over the shown tab's own, kept while another tab shows. */
    val stack: SnapshotStateList<Route>
        get() = stacks.getValue(tab)

    val musicLibrary by lazy { MusicModel(catalog.api, catalog.replica, catalog.profileId) }
    val youtube by lazy {
        YouTubeModel(catalog.api, catalog.replica, catalog.queue, catalog.profileId)
    }
    val playlists by lazy {
        PlaylistsModel(
            catalog.api,
            catalog.replica,
            catalog.queue,
            catalog.profileId,
            adult = !app.isKid,
        )
    }
    val collections by lazy { CollectionsModel(catalog.replica, catalog.profileId) }
    val progress by lazy {
        ProgressModel(
            catalog.api,
            catalog.replica,
            catalog.queue,
            catalog.profileId,
            playlists,
            collections,
        )
    }
    val stations by lazy {
        StationsModel(
            catalog.api,
            catalog.replica,
            catalog.queue,
            catalog.profileId,
            zone = { app.serverZone },
        )
    }
    val occasions by lazy { OccasionsModel(catalog.replica, catalog.profileId) }
    val home by lazy { HomeModel(catalog.api, catalog.replica, catalog.profileId) }
    val homeRows by lazy { HomeRowsModel(catalog.replica, catalog.queue, catalog.profileId) }
    val favorites by lazy { FavoritesModel(catalog.replica, catalog.queue, catalog.profileId) }
    val friends by lazy {
        FriendsModel(
            catalog.api,
            catalog.replica,
            catalog.queue,
            app.sync?.engine,
            catalog.profileId,
            adult = !app.isKid,
        )
    }
    private val togethers = mutableMapOf<String, WatchTogetherModel>()

    /** Watch together on a title, kept from details into the player. */
    fun together(itemId: String): WatchTogetherModel? =
        togethers.getOrPut(itemId) { WatchTogetherModel(catalog.api, catalog.profileId, itemId) }

    /**
     * Runs Watch together's requests, which outlive the menu or banner that asked: the answer can
     * take either away mid-request.
     */
    val togetherScope = MainScope()

    /**
     * Tells every Watch together whether [route] is a screen of its title, so one leaves when the
     * screens give way to anything else.
     */
    fun shown(route: Route?) {
        val id =
            when (route) {
                is Route.Details -> route.id
                is Route.Video -> route.id
                is Route.Player -> route.itemId
                else -> null
            }
        togethers.forEach { (item, t) -> togetherScope.launch { t.shown(item == id) } }
    }

    /** The open Watch Togethers of any title, for the banner. */
    val invites by lazy { WatchTogetherInvites(catalog.api) }

    fun open(route: Route) {
        if (tv && route.hiddenOnTv) return
        stack += route
    }

    /** Shows [route] in place of the top screen, so Back goes where that screen's would. */
    fun replace(route: Route) {
        stack.removeLastOrNull()
        stack += route
    }

    fun back() {
        stack.removeLastOrNull()
    }

    /** Shows [to] as it was left; the tab already shown goes back to its own screen. */
    fun select(to: Tab) {
        if (to == tab) stack.clear() else tab = to
    }

    /** Home, with every tab's screens gone, as when a tab's library goes away. */
    fun home() {
        stacks.values.forEach { it.clear() }
        tab = Tab.Home
    }

    fun play(
        itemId: String,
        startMs: Long = 0,
        audioTrackId: String? = null,
        title: String? = null,
        run: PlaylistRun? = null,
        editionId: String? = null,
    ) = open(Route.Player(itemId, startMs, audioTrackId, title, run, editionId))

    suspend fun switchProfile() = app.switchProfile()
}

val LocalNav = compositionLocalOf<Navigator> { error("no navigator") }

val LocalWidth = compositionLocalOf { WidthClass.Compact }
