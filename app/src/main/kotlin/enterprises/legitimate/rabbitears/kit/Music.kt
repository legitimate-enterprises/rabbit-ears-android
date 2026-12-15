package enterprises.legitimate.rabbitears.kit

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.sqlite.SQLiteConnection
import enterprises.legitimate.rabbitears.api.models.AudioDetails
import enterprises.legitimate.rabbitears.api.models.Genre
import enterprises.legitimate.rabbitears.api.models.MusicAlbum
import enterprises.legitimate.rabbitears.api.models.MusicAlbumSort
import enterprises.legitimate.rabbitears.api.models.MusicArtist
import enterprises.legitimate.rabbitears.api.models.MusicSong
import enterprises.legitimate.rabbitears.api.models.MusicSongSort
import enterprises.legitimate.rabbitears.api.models.Verdict
import enterprises.legitimate.rabbitears.kit.MusicRows.Filter
import java.math.BigDecimal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull

/** Artist: the header, Popular (the five most played) and the albums, newest first. */
data class ArtistDetail(
    val artist: MusicArtist,
    val popular: List<MusicSong>,
    val albums: List<MusicAlbum>,
)

/** Album: the header and its songs in disc then track order. */
data class AlbumDetail(
    val album: MusicAlbum,
    val songs: List<MusicSong>,
    val moreByArtist: List<MusicAlbum> = emptyList(),
)

enum class AlbumSort(val label: String, val api: MusicAlbumSort) {
    Added("Recently added", MusicAlbumSort.added),
    Title("Title", MusicAlbumSort.title),
    Artist("Artist", MusicAlbumSort.artist),
    Year("Year", MusicAlbumSort.year),
}

enum class SongSort(val label: String, val api: MusicSongSort) {
    Title("Title", MusicSongSort.title),
    Artist("Artist", MusicSongSort.artist),
    Album("Album", MusicSongSort.album),
    Added("Recently added", MusicSongSort.added),
    Popular("Popular", MusicSongSort.popular),
}

/**
 * The active profile's music, read from the replica as the server's views let it hear; what reads
 * the profile's plays asks the server. The Music tab's lists load once per profile and genre, and
 * the songs once per sort too, and are kept.
 */
class MusicModel(
    val api: Api,
    val replica: Replica,
    val profileId: String,
    /** How long an artist page waits on the server's Popular before ranking by plays held here. */
    private val popularWaitMs: Long = POPULAR_WAIT_MS,
) {
    var albums by mutableStateOf<List<MusicAlbum>?>(null)
        private set

    var artists by mutableStateOf<List<MusicArtist>?>(null)
        private set

    var songs by mutableStateOf<List<MusicSong>?>(null)
        private set

    var error by mutableStateOf<String?>(null)
        private set

    /**
     * How many each list held when last read without a genre, which a genre's count is out of; null
     * before then.
     */
    var albumTotal by mutableStateOf<Int?>(null)
        private set

    var artistTotal by mutableStateOf<Int?>(null)
        private set

    var songTotal by mutableStateOf<Int?>(null)
        private set

    /** What each list was last read for, a watch revision included. */
    private var albumsFor: Pair<String?, Int>? = null
    private var artistsFor: Pair<String?, Int>? = null
    private var songsFor: Triple<SongSort, String?, Int>? = null

    /** The next load of each list reads it again, as a pull to refresh needs. */
    fun forget() {
        albumsFor = null
        artistsFor = null
        songsFor = null
    }

    /**
     * shortcut: each list is read whole, as the video catalog is; page on scroll once a library
     * passes tens of thousands of songs. A list is read again once [watched] has moved.
     */
    suspend fun loadAlbums(genreId: String? = null, watched: Int = 0) {
        if (albums != null && albumsFor == genreId to watched) return
        read { db, me ->
            MusicRows.albums(db, me, Filter(genreId = genreId, limit = Filter.ALL)).first
        }
            ?.let {
                albums = it
                albumsFor = genreId to watched
                if (genreId == null) albumTotal = it.size
            }
    }

    suspend fun loadArtists(genreId: String? = null, watched: Int = 0) {
        if (artists != null && artistsFor == genreId to watched) return
        read { db, me ->
            MusicRows.artists(db, me, Filter(genreId = genreId, limit = Filter.ALL)).first
        }
            ?.let {
                artists = it
                artistsFor = genreId to watched
                if (genreId == null) artistTotal = it.size
            }
    }

    /** Popular reads plays, which the replica does not hold, so it alone asks the server. */
    suspend fun loadSongs(
        sort: SongSort = SongSort.Title,
        genreId: String? = null,
        watched: Int = 0,
    ) {
        if (songs != null && songsFor == Triple(sort, genreId, watched)) return
        val read =
            if (sort == SongSort.Popular)
                call {
                    pages { o ->
                        api.call {
                                music.listMusicSongs(
                                    genreId = genreId,
                                    sort = sort.api,
                                    limit = Paging.PAGE,
                                    offset = o ?: 0,
                                )
                            }
                            .let { it.items to it.nextOffset }
                    }
                }
            else
                read { db, me ->
                    MusicRows.songs(
                            db,
                            me,
                            Filter(genreId = genreId, songSort = sort.api, limit = Filter.ALL),
                        )
                        .first
                }
        read?.let {
            songs = it
            songsFor = Triple(sort, genreId, watched)
            if (genreId == null) songTotal = it.size
        }
    }

    /** The genre menu's options: the genres of music libraries only, by name. */
    suspend fun genres(): List<Genre> = read { db, me ->
        MusicRows.genres(db, me)
    }
        .orEmpty()
        .sortedBy { it.name }

    /**
     * Popular is the server's most played across every profile. A server that has not answered
     * within [popularWaitMs] leaves it to the plays the replica holds, ranked the same way, so the
     * page opens offline and never reorders once shown.
     */
    suspend fun artist(id: String): ArtistDetail? {
        val (artist, albums) =
            read { db, me ->
                found(MusicRows.artists(db, me, Filter(id = id)).first) to
                    MusicRows.albums(
                            db,
                            me,
                            Filter(
                                artistId = id,
                                albumSort = MusicAlbumSort.year,
                                limit = Filter.ALL,
                            ),
                        )
                        .first
            } ?: return null
        return ArtistDetail(artist, popular(id) ?: return null, albums)
    }

    /** The artist page's Popular alone, as [artist] reads it; null when it could not be read. */
    suspend fun popular(id: String): List<MusicSong>? {
        val played =
            read { db, me ->
                MusicRows.songs(
                        db,
                        me,
                        Filter(artistId = id, songSort = MusicSongSort.popular, limit = POPULAR),
                    )
                    .first
            } ?: return null
        return served(id) ?: played
    }

    /** The server's Popular, or null once [popularWaitMs] passes or the call fails. */
    private suspend fun served(artistId: String): List<MusicSong>? {
        // Its own scope: a blocking call ignores cancellation, so the wait must not join it.
        val fetch =
            CoroutineScope(Dispatchers.IO).async {
                runCatching {
                    api.call {
                            music.listMusicSongs(
                                artistId = artistId,
                                sort = MusicSongSort.popular,
                                limit = POPULAR,
                            )
                        }
                        .items
                }
                    .getOrNull()
            }
        return withTimeoutOrNull(popularWaitMs) { fetch.await() }
    }

    suspend fun album(id: String): AlbumDetail? = read { db, me ->
        val album = found(MusicRows.albums(db, me, Filter(id = id)).first)
        val songs = MusicRows.songs(db, me, Filter(albumId = id, limit = Filter.ALL)).first
        val more =
            MusicRows.albums(
                    db,
                    me,
                    Filter(
                        artistId = album.artistId,
                        albumSort = MusicAlbumSort.year,
                        limit = MORE_ALBUMS + 1,
                    ),
                )
                .first
        AlbumDetail(album, songs, more.filter { it.id != id })
    }

    /** Whether [id] is an album this profile sees, as a link may name one. */
    suspend fun hasAlbum(id: String): Boolean =
        try {
            replica.read { MusicRows.albums(it, profileId, Filter(id = id)).first.isNotEmpty() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }

    /** Every song an artist plays, album by album, for Play and Shuffle on Artist. */
    suspend fun songsBy(artistId: String): List<MusicSong> = read { db, me ->
        MusicRows.songs(
                db,
                me,
                Filter(artistId = artistId, songSort = MusicSongSort.album, limit = Filter.ALL),
            )
            .first
    }
        .orEmpty()

    /** Null after an error, which [error] names. */
    private suspend fun <T> read(body: (SQLiteConnection, String) -> T): T? = call {
        replica.read { body(it, profileId) }
    }

    private suspend fun <T> call(block: suspend () -> T): T? =
        attempt({ error = it }, block = block)

    companion object {
        /** The other albums an album page lists beside the one shown. */
        private const val MORE_ALBUMS = 20
        const val POPULAR_WAIT_MS = 2_000L
        const val POPULAR = 5

        fun sorted(
            albums: List<MusicAlbum>,
            sort: AlbumSort,
            reversed: Boolean = false,
        ): List<MusicAlbum> =
            albums.sortedWith(
                ReplicaRows.ordered(
                    when (sort) {
                        AlbumSort.Title -> compareBy(String.CASE_INSENSITIVE_ORDER) { it.title }
                        AlbumSort.Artist ->
                            compareBy<MusicAlbum, String>(String.CASE_INSENSITIVE_ORDER) {
                                    it.artistName
                                }
                                .thenBy { it.year ?: 0 }
                        AlbumSort.Year -> compareByDescending { it.year ?: 0 }
                        AlbumSort.Added -> compareByDescending { it.addedAt }
                    },
                    reversed,
                ) {
                    sort == AlbumSort.Year && it.year == null
                },
            )
    }
}

/** What a by-id read of the replica found, or the server's not found. */
internal fun <T> found(rows: List<T>): T = rows.firstOrNull() ?: throw AppError("not found")

/**
 * One row of the player's file details. A [lossless] value wears the Lossless tag; [success] is
 * null for a plain value, true for the success color and false for the caution color.
 */
data class DetailRow(
    val label: String,
    val value: String,
    val lossless: Boolean = false,
    val success: Boolean? = null,
)

/** The details behind the album art, "Source" then "Delivered"; a row with no value is left out. */
fun Format.audioDetails(audio: AudioDetails): List<Pair<String, List<DetailRow>>> {
    val (source, delivered) = audio.source to audio.delivered
    return listOf(
        "Source" to
            listOfNotNull(
                source.codec?.let { DetailRow("Format", codec(it), lossless = source.lossless) },
                source.bitrate?.let { DetailRow("Bitrate", Format.bitrate(it)) },
                source.sampleRateHz?.let {
                    DetailRow(
                        "Sample rate",
                        "${BigDecimal(it).movePointLeft(3).stripTrailingZeros().toPlainString()} kHz",
                    )
                },
                source.bitDepth?.let { DetailRow("Bit depth", "$it-bit") },
                source.channels?.let {
                    DetailRow(
                        "Channels",
                        when (it) {
                            1 -> "Mono"
                            2 -> "Stereo"
                            else -> "$it channels"
                        },
                    )
                },
                source.sizeBytes?.let { DetailRow("Size", bytes(it)) },
            ),
        "Delivered" to
            listOfNotNull(
                DetailRow(
                    "Playback",
                    verdict(delivered.verdict),
                    success = delivered.verdict in listOf(Verdict.direct_play, Verdict.remux),
                ),
                DetailRow("Codec", codec(delivered.codec)),
                delivered.bitrate?.let { DetailRow("Bitrate", Format.bitrate(it)) },
            ),
    )
}

/** An ffprobe codec name as listeners know it: flac is FLAC, pcm_s16le is PCM. */
fun Format.codec(name: String): String = name.substringBefore('_').uppercase()

/** A song's length: `3:48`. */
fun Format.length(ms: Long?): String = ms?.let { clock((it + 500) / 1000) }.orEmpty()
