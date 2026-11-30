package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import enterprises.legitimate.rabbitears.api.models.Genre
import enterprises.legitimate.rabbitears.api.models.MusicAlbum
import enterprises.legitimate.rabbitears.api.models.MusicArtist
import enterprises.legitimate.rabbitears.api.models.MusicSong

/**
 * Music items as the server's music views read them over the replica's music views, for one
 * profile. shortcut: only the rows a playlist entry names; the listings come with the music port.
 */
internal object MusicRows {
    /**
     * An artist row: id, library_id, parsed_title, sort_title, added_at, album_count, song_count,
     * poster_url.
     */
    fun artist(row: Map<String, Any?>, extras: Extras?): MusicArtist {
        val sortTitle = row["sort_title"] as String?
        return MusicArtist(
            id = Uid.text(row["id"] as ByteArray),
            libraryId = Uid.text(row["library_id"] as ByteArray),
            name = row["parsed_title"] as String,
            sortName = sortTitle?.takeIf { it.isNotEmpty() } ?: row["parsed_title"] as String,
            albumCount = (row["album_count"] as Long).toInt(),
            songCount = (row["song_count"] as Long).toInt(),
            genres = extras?.genres.orEmpty(),
            addedAt = ReplicaRows.instant(row["added_at"] as Long),
            overview = extras?.overview,
            musicBrainzId = extras?.mbid,
            posterUrl = row["poster_url"] as String?,
        )
    }

    /**
     * An album row: id, library_id, parent_id, parsed_title, parsed_year, added_at, artist_name,
     * song_count, duration_ms, lossless, poster_url.
     */
    fun album(row: Map<String, Any?>, extras: Extras?) =
        MusicAlbum(
            id = Uid.text(row["id"] as ByteArray),
            libraryId = Uid.text(row["library_id"] as ByteArray),
            artistId = Uid.text(row["parent_id"] as ByteArray),
            artistName = row["artist_name"] as String,
            title = row["parsed_title"] as String,
            songCount = (row["song_count"] as Long).toInt(),
            durationMs = row["duration_ms"] as Long,
            lossless = row["lossless"] == 1L,
            genres = extras?.genres.orEmpty(),
            addedAt = ReplicaRows.instant(row["added_at"] as Long),
            year = (row["parsed_year"] as Long?)?.toInt(),
            overview = extras?.overview,
            musicBrainzId = extras?.mbid,
            posterUrl = row["poster_url"] as String?,
        )

    /**
     * The columns a song row maps from, `s` the song's item and `m` its music_song, its art as the
     * profile bound at [me] is shown it.
     */
    fun songColumns(me: String) =
        "${ReplicaRows.art("poster_url", "s.id", me)} AS poster_url, s.id, s.library_id, " +
            "s.parent_id, s.parsed_title, s.disc_number, s.track_number, m.album_title, " +
            "m.album_artist_id, m.performer_id, m.artist_name, m.duration_ms, m.year, m.codec, " +
            "m.unavailable"

    fun song(row: Map<String, Any?>): MusicSong {
        val codec = row["codec"] as String?
        return MusicSong(
            id = Uid.text(row["id"] as ByteArray),
            libraryId = Uid.text(row["library_id"] as ByteArray),
            albumId = Uid.text(row["parent_id"] as ByteArray),
            albumTitle = row["album_title"] as String,
            albumArtistId = Uid.text(row["album_artist_id"] as ByteArray),
            artistId = Uid.text(row["performer_id"] as ByteArray),
            artistName = row["artist_name"] as String,
            title = row["parsed_title"] as String,
            lossless = lossless(codec.orEmpty()),
            discNumber = (row["disc_number"] as Long?)?.toInt(),
            trackNumber = (row["track_number"] as Long?)?.toInt(),
            durationMs = row["duration_ms"] as Long?,
            year = (row["year"] as Long?)?.toInt(),
            codec = codec?.takeIf { it.isNotEmpty() },
            unavailable = if (row["unavailable"] == 1L) true else null,
            posterUrl = row["poster_url"] as String?,
        )
    }

    /** mediafile.Lossless. */
    fun lossless(codec: String) =
        codec in setOf("flac", "alac", "wavpack") || codec.startsWith("pcm_")

    class Extras(
        var overview: String? = null,
        var mbid: String? = null,
        val genres: MutableList<Genre> = mutableListOf(),
    )

    /** The provider facts and genres the server adds to artists and albums, by item. */
    fun extras(db: SQLiteConnection, rows: List<Map<String, Any?>>): Map<String, Extras> {
        val ids = ReplicaRows.json(rows.map { Uid.text(it["id"] as ByteArray) })
        val out = mutableMapOf<String, Extras>()
        db.rows(
                "SELECT item_id, overview, status, external_id FROM item_shown " +
                    "WHERE item_id IN (SELECT unhex(value, '-') FROM json_each(?))",
                ids,
            ) {
                it.row()
            }
            .forEach { row ->
                val external = row["external_id"] as String?
                out[Uid.text(row["item_id"] as ByteArray)] =
                    Extras(
                        overview = (row["overview"] as String?)?.takeIf { it.isNotEmpty() },
                        mbid = external?.takeIf { row["status"] == "matched" && it.isNotEmpty() },
                    )
            }
        db.rows(
                "SELECT ig.item_id, g.id, g.name, g.tmdb_id FROM genre g " +
                    "JOIN item_genre_shown ig ON ig.genre_id = g.id " +
                    "WHERE ig.item_id IN (SELECT unhex(value, '-') FROM json_each(?)) ORDER BY g.name",
                ids,
            ) {
                Uid.text(it.getBlob(0)) to
                    Genre(
                        Uid.text(it.getBlob(1)),
                        it.getText(2),
                        if (it.isNull(3)) null else it.getLong(3),
                    )
            }
            .forEach { (item, genre) -> out.getOrPut(item) { Extras() }.genres += genre }
        return out
    }
}
