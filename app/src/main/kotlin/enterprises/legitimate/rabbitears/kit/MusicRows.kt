package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import enterprises.legitimate.rabbitears.api.models.AccountKind
import enterprises.legitimate.rabbitears.api.models.FavoriteKind
import enterprises.legitimate.rabbitears.api.models.Genre
import enterprises.legitimate.rabbitears.api.models.MusicAlbum
import enterprises.legitimate.rabbitears.api.models.MusicAlbumSort
import enterprises.legitimate.rabbitears.api.models.MusicArtist
import enterprises.legitimate.rabbitears.api.models.MusicRecent
import enterprises.legitimate.rabbitears.api.models.MusicRecentKind
import enterprises.legitimate.rabbitears.api.models.MusicSong
import enterprises.legitimate.rabbitears.api.models.MusicSongSort

/**
 * The music listings as the server's item.Repo pages them (Artists, Albums, Songs) over the
 * replica's music views, for one profile: what profile_item lets it hear, counted clean while it is
 * a kid.
 */
object MusicRows {
    /** item.MusicFilter: null is no constraint, and [sort] null is the listing's default. */
    data class Filter(
        val artistId: String? = null,
        val albumId: String? = null,
        val genreId: String? = null,
        val id: String? = null,
        val letter: String? = null,
        val query: String? = null,
        val albumSort: MusicAlbumSort? = null,
        val songSort: MusicSongSort? = null,
        val limit: Int = 100,
        val offset: Int = 0,
        /** Only the profile's favorites; the server's listings take no such filter. */
        val favorites: Boolean = false,
        /** Only these, as the Downloaded filter keeps; null is no constraint. */
        val onDevice: Set<String>? = null,
    ) {
        /**
         * Bound at ?1 me, ?2 artist, ?3 album, ?4 genre, ?5 id, ?6 letter, ?7 q, ?8 limit, ?9
         * offset, ?10 favorites, ?11 onDevice, which every listing's statement names.
         */
        fun arguments(profile: String, limit: Int = this.limit): Array<Any?> =
            arrayOf(
                ReplicaRows.id(profile),
                artistId?.let(ReplicaRows::id),
                albumId?.let(ReplicaRows::id),
                genreId?.let(ReplicaRows::id),
                id?.let(ReplicaRows::id),
                letter,
                query,
                limit,
                offset,
                favorites,
                onDevice?.let { ReplicaRows.json(it.toList()) },
            )

        companion object {
            /** A limit that reads every row. */
            const val ALL = Int.MAX_VALUE - 1
        }
    }

    fun artists(
        db: SQLiteConnection,
        profile: String,
        filter: Filter,
    ): Pair<List<MusicArtist>, Int?> {
        val by = "${sortKey("a")}, a.id"
        val rows =
            page(
                db,
                profile,
                filter,
                "SELECT a.id, a.library_id, a.parsed_title, a.sort_title, a.added_at, " +
                    "${ReplicaRows.art("poster_url", "a.id", "?1")} AS poster_url, " +
                    "CASE WHEN k.mode THEN m.clean_album_count ELSE m.album_count END AS album_count, " +
                    "CASE WHEN k.mode THEN m.clean_song_count ELSE m.song_count END AS song_count " +
                    "${artistsFrom()} ORDER BY ${order(filter, "a", by)}",
            )
        val extras = extras(db, rows.first)
        return rows.first.map { artist(it, extras[Uid.text(it["id"] as ByteArray)]) } to rows.second
    }

    /**
     * An artist row: id, library_id, parsed_title, sort_title, added_at, album_count, song_count,
     * poster_url.
     */
    fun artist(row: Map<String, Any?>, extras: Extras?): MusicArtist {
        val title = row["parsed_title"] as String
        return MusicArtist(
            id = Uid.text(row["id"] as ByteArray),
            libraryId = Uid.text(row["library_id"] as ByteArray),
            name = title,
            sortName = (row["sort_title"] as String?)?.takeIf { it.isNotEmpty() } ?: title,
            albumCount = (row["album_count"] as Long).toInt(),
            songCount = (row["song_count"] as Long).toInt(),
            overview = extras?.overview,
            genres = extras?.genres.orEmpty(),
            musicBrainzId = extras?.mbid,
            addedAt = ReplicaRows.instant(row["added_at"] as Long),
            posterUrl = row["poster_url"] as String?,
        )
    }

    fun countArtists(db: SQLiteConnection, profile: String, filter: Filter) =
        count(db, profile, filter, artistsFrom())

    /**
     * An album's `lastPlayedAt` column: the profile's latest watch_state play of any of its songs.
     * The server reads playback sessions, which the replica lacks; as for [recent], a song's last
     * play stands in.
     */
    fun lastPlayed(album: String, me: String) =
        "(SELECT MAX(w.last_played_at) FROM watch_state w JOIN item s ON s.id = w.item_id " +
            "WHERE s.parent_id = $album AND s.kind = 'song' AND w.account_id = $me) AS last_played_at"

    fun albums(
        db: SQLiteConnection,
        profile: String,
        filter: Filter,
    ): Pair<List<MusicAlbum>, Int?> {
        val by =
            mapOf(
                MusicAlbumSort.artist to
                    "${sortKey("ar")}, al.parsed_year, ${sortKey("al")}, al.id",
                MusicAlbumSort.year to
                    "al.parsed_year IS NULL, al.parsed_year DESC, ${sortKey("al")}, al.id",
                MusicAlbumSort.added to "al.added_at DESC, al.id DESC",
            )[filter.albumSort] ?: "${sortKey("al")}, al.id"
        val rows =
            page(
                db,
                profile,
                filter,
                "SELECT al.id, al.library_id, al.parent_id, al.parsed_title, al.parsed_year, al.added_at, " +
                    "m.artist_name, ${ReplicaRows.art("poster_url", "al.id", "?1")} AS poster_url, " +
                    "CASE WHEN k.mode THEN m.clean_song_count ELSE m.song_count END AS song_count, " +
                    "CASE WHEN k.mode THEN m.clean_duration_ms ELSE m.duration_ms END AS duration_ms, " +
                    "m.lossless, ${lastPlayed("al.id", "?1")} ${albumsFrom()} ORDER BY ${order(filter, "al", by)}",
            )
        val extras = extras(db, rows.first)
        return rows.first.map { album(it, extras[Uid.text(it["id"] as ByteArray)]) } to rows.second
    }

    /**
     * An album row: id, library_id, parent_id, parsed_title, parsed_year, added_at, artist_name,
     * song_count, duration_ms, lossless, last_played_at, poster_url.
     */
    fun album(row: Map<String, Any?>, extras: Extras?): MusicAlbum =
        MusicAlbum(
            id = Uid.text(row["id"] as ByteArray),
            libraryId = Uid.text(row["library_id"] as ByteArray),
            artistId = Uid.text(row["parent_id"] as ByteArray),
            artistName = row["artist_name"] as String,
            title = row["parsed_title"] as String,
            year = (row["parsed_year"] as Long?)?.toInt(),
            songCount = (row["song_count"] as Long).toInt(),
            durationMs = row["duration_ms"] as Long,
            lossless = row["lossless"] == 1L,
            overview = extras?.overview,
            genres = extras?.genres.orEmpty(),
            musicBrainzId = extras?.mbid,
            lastPlayedAt = (row["last_played_at"] as Long?)?.let(ReplicaRows::instant),
            addedAt = ReplicaRows.instant(row["added_at"] as Long),
            posterUrl = row["poster_url"] as String?,
        )

    fun countAlbums(db: SQLiteConnection, profile: String, filter: Filter) =
        count(db, profile, filter, albumsFrom())

    /**
     * listRecentlyPlayedMusic's albums and music playlists. The server ranks by playback sessions,
     * which the replica lacks, so a song's last play in watch_state stands in for its album; a
     * music playlist of the profile's own counts for itself. A kid gets albums only.
     */
    fun recent(db: SQLiteConnection, profile: String, limit: Int): List<MusicRecent> {
        val me = ReplicaRows.id(profile)
        val kid =
            db.rows("SELECT kind FROM account WHERE id = ?", me) { it.getText(0) }.firstOrNull() ==
                AccountKind.kid.value
        val albums =
            "SELECT ${FavoriteKind.album.sql} AS kind, s.parent_id AS id, MAX(w.last_played_at) AS at " +
                "FROM watch_state w JOIN item s ON s.id = w.item_id " +
                "WHERE w.account_id = ?1 AND s.kind = ${FavoriteKind.song.sql} AND " +
                "w.last_played_at IS NOT NULL " +
                "AND s.parent_id IN (SELECT item_id FROM profile_item WHERE account_id = ?1) " +
                "GROUP BY s.parent_id"
        val playlists =
            "SELECT 'playlist' AS kind, id, last_played_at AS at FROM playlist WHERE owner_id = ?1 " +
                "AND kind = 'music' AND NOT station_owned AND last_played_at IS NOT NULL"
        val rows =
            db.rows(
                "SELECT * FROM (${if (kid) albums else "$albums UNION ALL $playlists"}) " +
                    "ORDER BY at DESC, id LIMIT ?2",
                me,
                limit,
            ) {
                it.row()
            }
        val played =
            rows
                .filter { it["kind"] == FavoriteKind.album.value }
                .map { Uid.text(it["id"] as ByteArray) }
                .toSet()
        val found =
            albums(db, profile, Filter(limit = Filter.ALL, onDevice = played)).first.associateBy {
                it.id
            }
        return rows.mapNotNull { row ->
            val id = row["id"] as ByteArray
            val at = ReplicaRows.instant(row["at"] as Long)
            if (row["kind"] == FavoriteKind.album.value)
                found[Uid.text(id)]?.let { MusicRecent(MusicRecentKind.album, at, album = it) }
            else
                PlaylistRows.playlist(db, me, id)?.let {
                    MusicRecent(MusicRecentKind.playlist, at, playlist = it)
                }
        }
    }

    /**
     * With an album and no sort, in disc then track order. "popular" counts the plays of the
     * profiles the replica holds, not the server's every profile, with the server's tie-break.
     */
    fun songs(db: SQLiteConnection, profile: String, filter: Filter): Pair<List<MusicSong>, Int?> {
        val track =
            "COALESCE(s.disc_number, 1), s.track_number IS NULL, s.track_number, ${sortKey("s")}, s.id"
        val by =
            mapOf(
                MusicSongSort.title to "${sortKey("s")}, s.id",
                MusicSongSort.artist to
                    "COALESCE(pa.sort_title, pa.parsed_title, ar.sort_title, ar.parsed_title) " +
                        "COLLATE NOCASE, ${sortKey("al")}, al.id, $track",
                MusicSongSort.album to "${sortKey("al")}, al.id, $track",
                MusicSongSort.added to "s.added_at DESC, s.id DESC",
                MusicSongSort.popular to
                    "(SELECT COALESCE(SUM(w.play_count), 0) FROM watch_state w " +
                        "WHERE w.item_id = s.id) DESC, ${sortKey("s")}, s.id",
            )[filter.songSort] ?: if (filter.albumId != null) track else "${sortKey("s")}, s.id"
        val rows =
            page(
                db,
                profile,
                filter,
                "SELECT ${songColumns("?1")} ${songsFrom()} ORDER BY ${order(filter, "s", by)}",
            )
        return rows.first.map(::song) to rows.second
    }

    /**
     * Songs by id with nothing left out: unlike [songs], neither the profile's visible items nor
     * [Filter] narrow them.
     */
    fun songsById(
        db: SQLiteConnection,
        profile: String,
        ids: List<String>,
    ): Map<String, MusicSong> {
        if (ids.isEmpty()) return emptyMap()
        return db.rows(
                "SELECT ${songColumns("?1")} FROM music_song m JOIN item s ON s.id = m.item_id " +
                    "WHERE ${ReplicaRows.inIds("m.item_id", "?2")}",
                ReplicaRows.id(profile),
                ReplicaRows.json(ids),
            ) {
                song(it.row())
            }
            .associateBy { it.id }
    }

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

    fun countSongs(db: SQLiteConnection, profile: String, filter: Filter) =
        count(db, profile, filter, songsFrom())

    /**
     * The genres the profile hears something of in a music library, as listGenres answers each
     * library's.
     */
    fun genres(db: SQLiteConnection, profile: String): List<Genre> =
        db.rows(
            "SELECT DISTINCT g.id, g.name, g.tmdb_id FROM genre g JOIN item_genre_shown ig " +
                "ON ig.genre_id = g.id JOIN item i ON i.id = ig.item_id JOIN library l ON l.id = i.library_id " +
                "WHERE l.kind = 'music' AND i.id IN (SELECT item_id FROM profile_item WHERE account_id = ?)",
            ReplicaRows.id(profile),
        ) {
            genre(it.row())
        }

    /** mediafile.Lossless. */
    fun lossless(codec: String) =
        codec in setOf("flac", "alac", "wavpack") || codec.startsWith("pcm_")

    private fun genre(row: Map<String, Any?>) =
        Genre(Uid.text(row["id"] as ByteArray), row["name"] as String, row["tmdb_id"] as Long?)

    private fun artistsFrom() =
        "FROM item a JOIN music_artist m ON m.item_id = a.id JOIN profile_audience k ON k.account_id = ?1 " +
            "WHERE a.kind = 'artist' AND ${common("a", "a")}"

    private fun albumsFrom() =
        "FROM item al JOIN music_album m ON m.item_id = al.id JOIN item ar ON ar.id = al.parent_id " +
            "JOIN profile_audience k ON k.account_id = ?1 " +
            "WHERE al.kind = 'album' AND (?2 IS NULL OR al.parent_id = ?2) AND ${common("al", "al")}"

    private fun songsFrom() =
        "FROM item s JOIN music_song m ON m.item_id = s.id JOIN item al ON al.id = s.parent_id " +
            "JOIN item ar ON ar.id = al.parent_id LEFT JOIN item pa ON pa.id = s.artist_id " +
            "WHERE s.kind = 'song' AND (?2 IS NULL OR al.parent_id = ?2 OR s.artist_id = ?2) " +
            "AND (?3 IS NULL OR s.parent_id = ?3) AND ${common("s", "al")}"

    /**
     * The server's common over [alias]: genre on it or on [album]; letter; query; id; and what the
     * profile hears. It names ?11, so every statement holding it takes all of [Filter.arguments].
     */
    private fun common(alias: String, album: String) =
        "$alias.id IN (SELECT item_id FROM profile_item WHERE account_id = ?1) " +
            "AND (?4 IS NULL OR EXISTS (SELECT 1 FROM item_genre_shown ig " +
            "WHERE ig.item_id IN ($alias.id, $album.id) AND ig.genre_id = ?4)) " +
            "AND (?6 IS NULL OR ${letterOf(alias)} = ?6) " +
            "AND (?7 IS NULL OR instr(lower($alias.parsed_title), lower(?7)) > 0) " +
            "AND (?5 IS NULL OR $alias.id = ?5) " +
            "AND (NOT ?10 OR $alias.id IN (SELECT item_id FROM favorite WHERE account_id = ?1)) " +
            "AND (?11 IS NULL OR ${ReplicaRows.inIds("$alias.id", "?11")})"

    private fun sortKey(alias: String) =
        "COALESCE($alias.sort_title, $alias.parsed_title) COLLATE NOCASE"

    private fun letterOf(alias: String): String {
        val first = "upper(substr(COALESCE($alias.sort_title, $alias.parsed_title), 1, 1))"
        return "CASE WHEN $first BETWEEN 'A' AND 'Z' THEN $first ELSE '#' END"
    }

    /** A query's prefix matches first unless a sort was asked for. */
    private fun order(filter: Filter, alias: String, by: String) =
        if (filter.query != null && filter.albumSort == null && filter.songSort == null)
            "instr(lower($alias.parsed_title), lower(?7)) != 1, $by"
        else by

    /** One page, and where the next starts when there is more. */
    private fun page(
        db: SQLiteConnection,
        profile: String,
        filter: Filter,
        query: String,
    ): Pair<List<Map<String, Any?>>, Int?> {
        val rows =
            db.rows("$query LIMIT ?8 OFFSET ?9", *filter.arguments(profile, filter.limit + 1)) {
                it.row()
            }
        if (rows.size <= filter.limit) return rows to null
        return rows.take(filter.limit) to filter.offset + filter.limit
    }

    /** A count names ?11 but not ?8 or ?9, so binding all eleven stays in range. */
    private fun count(db: SQLiteConnection, profile: String, filter: Filter, from: String): Int =
        db.rows("SELECT COUNT(*) $from", *filter.arguments(profile)) { it.getLong(0).toInt() }
            .single()

    class Extras(val overview: String? = null, val mbid: String? = null) {
        val genres = mutableListOf<Genre>()
    }

    /** The provider facts and genres the server adds to artists and albums, by item. */
    fun extras(db: SQLiteConnection, rows: List<Map<String, Any?>>): Map<String, Extras> {
        val ids = ReplicaRows.json(rows.map { Uid.text(it["id"] as ByteArray) })
        val out = mutableMapOf<String, Extras>()
        db.rows(
                "SELECT item_id, overview, status, external_id FROM item_shown " +
                    "WHERE ${ReplicaRows.inIds("item_id", "?")}",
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
                "SELECT ig.item_id, g.id, g.name, g.tmdb_id FROM genre g JOIN item_genre_shown ig " +
                    "ON ig.genre_id = g.id WHERE ${ReplicaRows.inIds("ig.item_id", "?")} " +
                    "ORDER BY g.name",
                ids,
            ) {
                it.row()
            }
            .forEach { row ->
                out.getOrPut(Uid.text(row["item_id"] as ByteArray)) { Extras() }.genres +=
                    genre(row)
            }
        return out
    }
}
