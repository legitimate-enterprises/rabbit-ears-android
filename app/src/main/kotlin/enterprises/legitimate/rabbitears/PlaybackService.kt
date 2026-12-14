package enterprises.legitimate.rabbitears

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Process
import androidx.annotation.OptIn
import androidx.compose.runtime.snapshotFlow
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.session.CacheBitmapLoader
import androidx.media3.session.CommandButton
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.google.common.util.concurrent.SettableFuture
import enterprises.legitimate.rabbitears.kit.Api
import enterprises.legitimate.rabbitears.kit.AppModel
import enterprises.legitimate.rabbitears.kit.AutoLibrary
import enterprises.legitimate.rabbitears.kit.FavoritesModel
import enterprises.legitimate.rabbitears.kit.HoldId
import enterprises.legitimate.rabbitears.kit.MusicPlayer
import enterprises.legitimate.rabbitears.kit.StationsModel
import java.io.IOException
import java.util.concurrent.Executors
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Keeps music playing with the app in the background and gives the system its notification and lock
 * screen controls, and Android Auto its library. Previous, next, play, pause and stop go to the
 * music player, which owns the queue and the server's sessions; seeking goes straight to ExoPlayer.
 * On a music station the system offers Stop alone.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaLibraryService() {
    private var session: MediaLibrarySession? = null
    private var watch: Job? = null
    private var castWatch: Job? = null
    private lateinit var musicBase: Player

    /** A car's pick being started, which Play waits for so it does not resume the old queue. */
    private var starting: Job? = null

    /** The tree of the profile it was built for, kept while that profile browses. */
    private var library: Pair<List<Any>, AutoLibrary>? = null

    /** The stars of the profile it was built for, which the star button on the player reads. */
    private var stars: Pair<List<Any>, FavoritesModel>? = null
    private var starWatch: Job? = null

    private val app
        get() = application as RabbitEarsApp

    override fun onCreate() {
        super.onCreate()
        running = true
        val app = app
        musicBase = app.audio.player
        val player = musicPlayer(musicBase)
        val art =
            DataSourceBitmapLoader.Builder(this)
                .setDataSourceFactory(
                    DefaultHttpDataSource.Factory().setDefaultRequestProperties(Api.clientHeaders),
                )
                .build()
        session =
            MediaLibrarySession.Builder(this, player, Callback())
                .setSessionActivity(openApp(this))
                .setBitmapLoader(CacheBitmapLoader(ServerArt(art) { app.app.api }))
                .build()
        watch =
            app.scope.launch {
                snapshotFlow { (app.music?.station != null) to starred() }
                    .collect { (station, starred) -> offer(station, starred) }
            }
        // On a receiver the music's controls follow the Cast session; a video cast there has its
        // own session, shown here so the notification and the lock screen carry it.
        castWatch =
            app.scope.launch {
                snapshotFlow { app.musicOutput.casting?.player to Casting.videoSession }
                    .collect { (cast, video) ->
                        val base = cast ?: app.audio.player
                        if (base !== musicBase) {
                            musicBase = base
                            session?.player = musicPlayer(base)
                        }
                        if (video != null && !isSessionAdded(video)) addSession(video)
                    }
            }
        withdraw = { if (isSessionAdded(it)) removeSession(it) }
        // The stars load again on each change to the replica's favorites, as the screens' do.
        starWatch =
            app.scope.launch { snapshotFlow { app.app.live.favorites }.collect { stars()?.load() } }
    }

    /**
     * The music player as the session shows it, over [base]: ExoPlayer, or the Cast session's
     * player while the music plays on a receiver.
     */
    private fun musicPlayer(base: Player): Player {
        val app = app
        val music = { block: suspend MusicPlayer.() -> Unit ->
            app.music?.let { app.scope.launch { it.block() } }
            Unit
        }
        return object : ForwardingPlayer(base) {
            override fun getAvailableCommands(): Player.Commands =
                super.getAvailableCommands()
                    .buildUpon()
                    .addAll(
                        COMMAND_SEEK_TO_NEXT,
                        COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                        COMMAND_SEEK_TO_PREVIOUS,
                        COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                    )
                    .build()

            override fun isCommandAvailable(command: Int) = availableCommands.contains(command)

            override fun play() = music {
                starting?.join()
                resume()
            }

            override fun pause() = music { pause() }

            override fun seekToNext() = music { next() }

            override fun seekToNextMediaItem() = music { next() }

            override fun seekToPrevious() = music { previous() }

            override fun seekToPreviousMediaItem() = music { previous() }

            // Stop ends the song or station, empties the queue and takes the notification away.
            override fun stop() = music { stop() }

            // A controller's items are the browse tree's, which play through the music player;
            // none ever becomes ExoPlayer's own item.
            override fun setMediaItem(mediaItem: MediaItem) = start(mediaItem)

            override fun setMediaItem(mediaItem: MediaItem, startPositionMs: Long) =
                start(mediaItem)

            override fun setMediaItem(mediaItem: MediaItem, resetPosition: Boolean) =
                start(mediaItem)

            override fun setMediaItems(mediaItems: MutableList<MediaItem>) =
                start(mediaItems.firstOrNull())

            override fun setMediaItems(
                mediaItems: MutableList<MediaItem>,
                resetPosition: Boolean,
            ) = start(mediaItems.firstOrNull())

            override fun setMediaItems(
                mediaItems: MutableList<MediaItem>,
                startIndex: Int,
                startPositionMs: Long,
            ) = start(mediaItems.getOrNull(startIndex))
        }
    }

    private inner class Callback : MediaLibrarySession.Callback {
        /**
         * Only this app, the system's own controllers (the notification, the lock screen, System
         * UI) and Android Auto connect: any other app could load what it liked.
         */
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            val allowed =
                controller.uid == Process.myUid() ||
                    controller.isTrusted ||
                    session.isMediaNotificationController(controller) ||
                    session.isAutoCompanionController(controller) ||
                    session.isAutomotiveController(controller) ||
                    Build.VERSION.SDK_INT < Build.VERSION_CODES.P &&
                        controller.packageName ==
                            MediaSession.ControllerInfo.LEGACY_CONTROLLER_PACKAGE_NAME
            if (!allowed) return MediaSession.ConnectionResult.reject()
            val station = app.music?.station != null
            val result = MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
            if (station && session.isMediaNotificationController(controller))
                return result
                    .setAvailablePlayerCommands(STATION_COMMANDS)
                    .setMediaButtonPreferences(listOf(STOP))
                    .build()
            // Android Auto draws a custom action only for a controller granted its command.
            return result
                .setAvailableSessionCommands(
                    MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
                        .add(FAVORITE)
                        .build(),
                )
                .build()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            if (customCommand.customAction != FAVORITE.customAction)
                return Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
            val id = playing()
            val stars = stars()
            if (id != null && stars != null) app.scope.launch { stars.toggle(id) }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> =
            Futures.immediateFuture(
                LibraryResult.ofItem(item(AutoLibrary.Node(AutoLibrary.ROOT, "Music")), params),
            )

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val answer = SettableFuture.create<LibraryResult<ImmutableList<MediaItem>>>()
            app.scope.launch {
                val model = app.app
                // A car can start the process before any activity has resumed the session.
                if (model.phase == AppModel.Phase.Starting) runCatching { model.restore() }
                val library = library()
                if (library == null) {
                    // Media3 shows this error in Android Auto in place of the tree.
                    val error =
                        SessionError(
                            SessionError.ERROR_SESSION_AUTHENTICATION_EXPIRED,
                            AutoLibrary.unavailable(model.phase),
                        )
                    answer.set(LibraryResult.ofError(error))
                    return@launch
                }
                val nodes = runCatching { library.children(parentId) }.getOrNull().orEmpty()
                val shown = nodes.drop(page * pageSize).take(pageSize)
                answer.set(LibraryResult.ofItemList(shown.map(::item), params))
            }
            return answer
        }

        /** The items pass through as they are: only [start] reads them, by id. */
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> = Futures.immediateFuture(mediaItems)
    }

    /** Plays a node of the browse tree; an item of anything else is ignored. */
    private fun start(item: MediaItem?) {
        val id = item?.mediaId ?: return
        val library = library() ?: return
        val model = app.app
        val api = model.api ?: return
        val profileId = model.activeProfile?.id ?: return
        val player = app.music(api, profileId)
        starting = app.scope.launch { runCatching { library.play(id, player) } }
    }

    /**
     * The browse tree of the profile browsing now; null signed out, at Who's watching or before the
     * replica opens.
     */
    private fun library(): AutoLibrary? {
        val model = app.app
        val sync = model.sync
        val api = model.api
        val profile = model.activeProfile
        if (
            sync == null || api == null || profile == null || model.phase != AppModel.Phase.Browsing
        )
            return null
        val key = listOf(sync, api, profile.id)
        library?.let { (built, tree) -> if (built == key) return tree }
        val stations =
            StationsModel(api, sync.replica, sync.queue, profile.id, zone = { model.serverZone })
        return AutoLibrary(sync.replica, profile.id, stations).also { library = key to it }
    }

    /** The id of the song playing from the library; none on a station, which has no star. */
    private fun playing(): String? = app.music?.takeIf { it.station == null }?.current?.id

    /** The star of the profile browsing now, loaded once built; null where [library] is. */
    private fun stars(): FavoritesModel? {
        val model = app.app
        val sync = model.sync
        val profile = model.activeProfile
        if (sync == null || profile == null || model.phase != AppModel.Phase.Browsing) return null
        val key = listOf(sync, profile.id)
        stars?.let { (built, favorites) -> if (built == key) return favorites }
        return FavoritesModel(sync.replica, sync.queue, profile.id).also {
            stars = key to it
            app.scope.launch { it.load() }
        }
    }

    /** Whether the song playing is starred; null when there is none to star. */
    private fun starred(): Boolean? {
        val id = playing() ?: return null
        return stars()?.let { id in it }
    }

    private fun item(node: AutoLibrary.Node): MediaItem =
        MediaItem.Builder()
            .setMediaId(node.id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(node.title)
                    .setSubtitle(node.subtitle)
                    .setIsBrowsable(!node.playable)
                    .setIsPlayable(node.playable)
                    .setMediaType(
                        if (node.playable) MediaMetadata.MEDIA_TYPE_MUSIC
                        else MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
                    )
                    .build(),
            )
            .build()

    /**
     * The notification controller's commands are what the notification, the lock screen and other
     * system controls offer, so tuning in or out of a station swaps them.
     */
    private fun offer(station: Boolean, starred: Boolean?) {
        val session = session ?: return
        session.mediaNotificationControllerInfo?.let {
            session.setAvailableCommands(
                it,
                MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS,
                if (station) STATION_COMMANDS
                else MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS,
            )
        }
        session.setMediaButtonPreferences(
            if (station) listOf(STOP) else listOfNotNull(starred?.let(::star)),
        )
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onDestroy() {
        running = false
        watch?.cancel()
        castWatch?.cancel()
        withdraw = null
        starWatch?.cancel()
        session?.release()
        session = null
        super.onDestroy()
    }

    companion object {
        /** What a tap on a media notification does: open the app. */
        fun openApp(context: Context): PendingIntent =
            PendingIntent.getActivity(
                context,
                0,
                Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE,
            )

        private val STATION_COMMANDS =
            Player.Commands.Builder()
                .addAll(
                    Player.COMMAND_STOP,
                    Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                    Player.COMMAND_GET_METADATA,
                    Player.COMMAND_GET_TIMELINE,
                    Player.COMMAND_GET_AUDIO_ATTRIBUTES,
                )
                .build()

        private val STOP =
            CommandButton.Builder(CommandButton.ICON_STOP)
                .setPlayerCommand(Player.COMMAND_STOP)
                .setDisplayName("Stop")
                .build()

        private val FAVORITE =
            SessionCommand("enterprises.legitimate.rabbitears.FAVORITE", Bundle())

        /**
         * An empty star, or a filled one while the song is a favorite; it names no word on screen.
         */
        private fun star(on: Boolean) =
            CommandButton.Builder(
                    if (on) CommandButton.ICON_STAR_FILLED else CommandButton.ICON_STAR_UNFILLED,
                )
                .setSessionCommand(FAVORITE)
                .setCustomIconResId(if (on) R.drawable.ic_star_filled else R.drawable.ic_star)
                .setDisplayName((if (on) HoldId.Unfavorite else HoldId.Favorite).label)
                .build()

        /** Takes a video session out of the notification, before it is released. */
        var withdraw: ((MediaSession) -> Unit)? = null
            private set

        /** Whether the service is up; it is started once, from the foreground. */
        var running = false
            private set
    }
}

/**
 * Album art from the signed-in server is behind the device token, so it is fetched through the
 * session's own client, which takes it wherever the server is reached and trusts only its key; art
 * from anywhere else goes through [other], without the token.
 */
@OptIn(UnstableApi::class)
private class ServerArt(
    private val other: DataSourceBitmapLoader,
    private val signedIn: () -> Api?,
) : BitmapLoader by other {
    private val fetching = MoreExecutors.listeningDecorator(Executors.newSingleThreadExecutor())

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
        val api =
            signedIn()?.takeIf { it.endpoint.serves(uri.toString()) }
                ?: return other.loadBitmap(uri)
        return fetching.submit<Bitmap> {
            val bytes = api.bytes(uri.toString()).body ?: throw IOException("No art at $uri")
            other.decodeBitmap(bytes).get()
        }
    }
}
