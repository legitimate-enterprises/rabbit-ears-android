package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.PlaylistKind
import enterprises.legitimate.rabbitears.api.models.StationStatus
import java.time.ZoneId

/**
 * Android Auto's browse tree for one profile, read from the replica as CarPlay's lists are:
 * Recently played, Playlists, Albums and the music stations on the air. A folder opens; an album or
 * playlist plays and a station tunes in.
 */
class AutoLibrary(
    private val replica: Replica,
    private val profileId: String,
    private val stations: StationsModel,
) {
    /** A folder's [id] is one of the constants here; a playable one is `kind:uuid`. */
    data class Node(val id: String, val title: String, val subtitle: String? = null) {
        val playable
            get() = ':' in id
    }

    suspend fun children(parent: String): List<Node> =
        when (parent) {
            ROOT -> FOLDERS
            RECENT ->
                replica.read { db ->
                    MusicRows.recent(db, profileId, RECENT_LIMIT).mapNotNull { recent ->
                        recent.album?.let { album(it.id, it.title, it.artistName) }
                            ?: recent.playlist?.let {
                                Node(
                                    "$PLAYLIST:${it.id}",
                                    it.name,
                                    "Playlist · ${Format.plural(it.itemCount, "song")}",
                                )
                            }
                    }
                }
            PLAYLISTS ->
                replica.read { db ->
                    PlaylistRows.playlists(db, ReplicaRows.id(profileId))
                        .filter { it.kind == PlaylistKind.music }
                        .map {
                            Node("$PLAYLIST:${it.id}", it.name, Format.plural(it.itemCount, "song"))
                        }
                }
            ALBUMS ->
                replica.read { db ->
                    MusicRows.albums(db, profileId, MusicRows.Filter(limit = MusicRows.Filter.ALL))
                        .first
                        .map { album(it.id, it.title, it.artistName) }
                }
            STATIONS -> {
                stations.load(PlaylistKind.music)
                stations
                    .of(PlaylistKind.music)
                    .filter { it.onAir.status == StationStatus.on_air }
                    .map {
                        // On the air, a music station's caption names no time, so no zone shows.
                        val caption = Stations.caption(it.onAir, it.kind, ZoneId.systemDefault())
                        Node("$STATION:${it.id}", it.name, caption.first())
                    }
            }
            else -> emptyList()
        }

    /**
     * Plays [id]'s album or playlist, or tunes in to its station; false when it is none of those.
     */
    suspend fun play(id: String, player: MusicPlayer): Boolean {
        val kind = id.substringBefore(':', "")
        val key = id.substringAfter(':')
        val bytes = runCatching { ReplicaRows.id(key) }.getOrNull() ?: return false
        when (kind) {
            ALBUM -> {
                val (album, songs) =
                    replica.read { db ->
                        val filter = MusicRows.Filter(id = key)
                        MusicRows.albums(db, profileId, filter).first.firstOrNull() to
                            MusicRows.songs(
                                    db,
                                    profileId,
                                    MusicRows.Filter(albumId = key, limit = MusicRows.Filter.ALL),
                                )
                                .first
                    }
                if (album == null || songs.isEmpty()) return false
                player.play(songs, source = album.title)
            }
            PLAYLIST -> {
                val me = ReplicaRows.id(profileId)
                val (playlist, songs) =
                    replica.read { db ->
                        PlaylistRows.playlist(db, me, bytes) to
                            PlaylistRows.playOrder(db, me, bytes).mapNotNull { it.song }
                    }
                if (playlist == null || songs.isEmpty()) return false
                player.play(songs, source = playlist.name, playlistId = playlist.id)
            }
            STATION -> {
                val station = stations.get(key) ?: return false
                val tuner =
                    StationTuner(player.api, station, player.scope, { stations.get(key)?.onAir })
                player.tune(station, tuner)
            }
            else -> return false
        }
        return true
    }

    private fun album(id: String, title: String, artist: String) = Node("$ALBUM:$id", title, artist)

    companion object {
        const val ROOT = "root"
        const val RECENT = "recent"
        const val PLAYLISTS = "playlists"
        const val ALBUMS = "albums"
        const val STATIONS = "stations"

        /** What the car shows in place of the tree when the app at [phase] has none to browse. */
        fun unavailable(phase: AppModel.Phase): String =
            when (phase) {
                AppModel.Phase.SignedOut,
                AppModel.Phase.ChoosingHousehold -> "Sign in to Rabbit Ears on your phone."
                AppModel.Phase.ChoosingProfile ->
                    "Choose who's watching in Rabbit Ears on your phone."
                AppModel.Phase.Unreachable -> "Rabbit Ears can't reach your server."
                AppModel.Phase.Starting,
                AppModel.Phase.Browsing -> "Open Rabbit Ears on your phone to load your library."
            }

        private const val ALBUM = "album"
        private const val PLAYLIST = "playlist"
        private const val STATION = "station"
        private const val RECENT_LIMIT = 20

        private val FOLDERS =
            listOf(
                Node(RECENT, "Recently played"),
                Node(PLAYLISTS, "Playlists"),
                Node(ALBUMS, "Albums"),
                Node(STATIONS, "Stations"),
            )
    }
}
