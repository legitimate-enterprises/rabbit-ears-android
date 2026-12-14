package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import enterprises.legitimate.rabbitears.api.models.YouTubeChannel
import enterprises.legitimate.rabbitears.api.models.YouTubeChannelSort
import enterprises.legitimate.rabbitears.api.models.YouTubeVideo
import enterprises.legitimate.rabbitears.api.models.YouTubeVideoSort
import java.net.URLEncoder
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * Channels and videos as the server's youtube.Repo reads them, over the replica for one profile. A
 * listing goes by what the profile browses (profile_item); one asked for by id, by what it may open
 * (profile_item_open).
 */
object YouTubeRows {
    enum class Audience(val view: String) {
        Browse("profile_item"),
        Open("profile_item_open"),
    }

    /**
     * Channels with videos, by title, `latest` (newest video first) or `best` (a title starting
     * with the query first), any of them [reversed]; with an id, that one, with videos or none.
     * Binds ?1 me, ?2 id, ?3 q.
     */
    fun channels(
        db: SQLiteConnection,
        profile: String,
        sort: YouTubeChannelSort? = null,
        best: Boolean = false,
        reversed: Boolean = false,
        id: String? = null,
        query: String? = null,
        audience: Audience = Audience.Browse,
    ): List<YouTubeChannel> {
        val title = "c.parsed_title COLLATE NOCASE, c.id"
        val by =
            if (best) "instr(lower(c.parsed_title), lower(?3)) != 1, $title"
            else if (sort == YouTubeChannelSort.latest) "last IS NULL, last DESC, $title" else title
        return db.rows(
                "SELECT c.id, c.library_id, c.parsed_title, c.added_at, c.audience, c.shown_audience, " +
                    "${ReplicaRows.art("poster_url", "c.id", "?1")} AS poster_url, " +
                    "(SELECT m.overview FROM item_shown m WHERE m.item_id = c.id) AS overview, " +
                    "(SELECT m.external_id FROM item_shown m WHERE m.item_id = c.id) AS external_id, " +
                    "(SELECT COUNT(*) FROM item v WHERE v.parent_id = c.id) AS video_count, " +
                    "(SELECT COUNT(*) FROM item v WHERE v.parent_id = c.id AND NOT EXISTS (SELECT 1 FROM watch_state w " +
                    "WHERE w.item_id = v.id AND w.account_id = ?1 AND w.watched = 1)) AS unwatched_count, " +
                    "(SELECT MAX(vm.published_at) FROM item v JOIN item_metadata vm ON vm.item_id = v.id " +
                    "AND vm.source = 'local' WHERE v.parent_id = c.id) AS last " +
                    "FROM item c WHERE c.kind = 'channel' " +
                    "AND c.id IN (SELECT item_id FROM ${audience.view} WHERE account_id = ?1) " +
                    "AND (?2 IS NULL AND EXISTS (SELECT 1 FROM item v WHERE v.parent_id = c.id) OR c.id = ?2) " +
                    "AND (?3 IS NULL OR instr(lower(c.parsed_title), lower(?3)) > 0) " +
                    "ORDER BY ${if (reversed) ReplicaRows.reversed(by) else by}",
                ReplicaRows.id(profile),
                id?.let(ReplicaRows::id),
                query,
            ) {
                it.row()
            }
            .map { row ->
                val external = text(row["external_id"])
                YouTubeChannel(
                    id = Uid.text(row["id"] as ByteArray),
                    libraryId = Uid.text(row["library_id"] as ByteArray),
                    title = row["parsed_title"] as String,
                    overview = text(row["overview"]),
                    videoCount = (row["video_count"] as Long).toInt(),
                    unwatchedCount = (row["unwatched_count"] as Long).toInt(),
                    lastVideoOn = (row["last"] as Long?)?.let(::day),
                    externalId = external,
                    sourceUrl = external?.let(::channelUrl),
                    audience = ReplicaRows.audience(row["audience"]),
                    shownAudience =
                        ReplicaRows.audience(row["shown_audience"])
                            ?: enterprises.legitimate.rabbitears.api.models.Audience.adults,
                    addedAt = ReplicaRows.instant(row["added_at"] as Long),
                    posterUrl = row["poster_url"] as String?,
                )
            }
    }

    /** The [watchStatus] of each channel's videos, by channel id. */
    fun statuses(db: SQLiteConnection, profile: String): Map<String, WatchStatus> =
        db.rows(
                "SELECT v.parent_id, COUNT(*), " +
                    "COALESCE(SUM(w.watched = 1), 0), " +
                    "COALESCE(SUM(COALESCE(w.watched, 0) = 0 AND COALESCE(w.position_ms, 0) > 0), 0) " +
                    "FROM item v LEFT JOIN watch_state w ON w.item_id = v.id AND w.account_id = ? " +
                    "WHERE v.parent_id IN (SELECT id FROM item WHERE kind = 'channel') " +
                    "GROUP BY v.parent_id",
                ReplicaRows.id(profile),
            ) {
                Uid.text(it.getBlob(0)) to
                    watchStatus(it.getLong(1).toInt(), it.getLong(2).toInt(), it.getLong(3).toInt())
            }
            .toMap()

    /** youtube.VideoFilter; null is no constraint and [sort] null is newest. */
    data class VideoFilter(
        val channelId: String? = null,
        val id: String? = null,
        val unwatched: Boolean = false,
        val inProgress: Boolean = false,
        /** Only the profile's favorites; the server's listing takes no such filter. */
        val favorites: Boolean = false,
        /** Only these, as the Downloaded filter keeps; null is no constraint. */
        val onDevice: Set<String>? = null,
        val query: String? = null,
        val sort: YouTubeVideoSort? = null,
        /** A title starting with the query first; not one of the API sorts. */
        val best: Boolean = false,
        val reversed: Boolean = false,
        val limit: Int = 100,
        val offset: Int = 0,
        val audience: Audience = Audience.Browse,
    )

    /** One page of videos with the profile's watch state, and where the next starts. */
    fun videos(
        db: SQLiteConnection,
        profile: String,
        filter: VideoFilter,
    ): Pair<List<YouTubeVideo>, Int?> {
        val newest = "m.published_at IS NULL, m.published_at DESC, v.added_at DESC, v.id DESC"
        val by =
            if (filter.best)
                "instr(lower(v.parsed_title), lower(?5)) != 1, v.parsed_title COLLATE NOCASE, v.id"
            else
                mapOf(
                    YouTubeVideoSort.oldest to
                        "m.published_at IS NULL, m.published_at, v.added_at, v.id",
                    YouTubeVideoSort.title to "v.parsed_title COLLATE NOCASE, v.id",
                    YouTubeVideoSort.channel to "c.parsed_title COLLATE NOCASE, c.id, $newest",
                    YouTubeVideoSort.length to "dur IS NULL, dur DESC, v.id",
                    YouTubeVideoSort.played to
                        "w.last_played_at IS NULL, w.last_played_at DESC, v.id",
                )[filter.sort] ?: newest
        val rows =
            db.rows(
                    "SELECT v.id, v.library_id, v.parent_id, c.parsed_title AS channel_title, v.parsed_title, " +
                        "v.added_at, ${ReplicaRows.art("poster_url", "v.id", "?1")} AS poster_url, " +
                        "${ReplicaRows.art("poster_url", "c.id", "?1")} AS channel_poster_url, " +
                        "(SELECT ms.overview FROM item_shown ms WHERE ms.item_id = v.id) AS overview, " +
                        "(SELECT ms.external_id FROM item_shown ms WHERE ms.item_id = v.id) AS external_id, " +
                        "m.published_at, (SELECT f.duration_ms FROM item_file x JOIN media_file f " +
                        "ON f.id = x.media_file_id WHERE x.item_id = v.id ORDER BY f.id LIMIT 1) AS dur, " +
                        "(SELECT t.height FROM item_file x JOIN track t ON t.media_file_id = x.media_file_id " +
                        "WHERE x.item_id = v.id AND t.kind = 'video' ORDER BY x.media_file_id, t.stream_index " +
                        "LIMIT 1) AS height, COALESCE(w.watched, 0) AS watched, " +
                        "COALESCE(w.position_ms, 0) AS position_ms, w.last_played_at, " +
                        "(SELECT COUNT(*) > 0 AND COUNT(*) = COUNT(uf.missing_at) FROM item_file ux " +
                        "JOIN media_file uf ON uf.id = ux.media_file_id WHERE ux.item_id = v.id) AS unavailable " +
                        "${videosFrom(filter)} " +
                        "ORDER BY ${if (filter.reversed) ReplicaRows.reversed(by) else by} " +
                        "LIMIT ?9 OFFSET ?10",
                    *arguments(profile, filter),
                    filter.limit + 1,
                    filter.offset,
                ) {
                    it.row()
                }
                .map { row ->
                    val external = text(row["external_id"])
                    YouTubeVideo(
                        id = Uid.text(row["id"] as ByteArray),
                        libraryId = Uid.text(row["library_id"] as ByteArray),
                        channelId = Uid.text(row["parent_id"] as ByteArray),
                        channelTitle = row["channel_title"] as String,
                        title = row["parsed_title"] as String,
                        overview = text(row["overview"]),
                        durationMs = row["dur"] as Long?,
                        publishedOn = (row["published_at"] as Long?)?.let(::day),
                        height = (row["height"] as Long?)?.toInt(),
                        watched = row["watched"] == 1L,
                        positionMs = row["position_ms"] as Long,
                        lastPlayedAt = (row["last_played_at"] as Long?)?.let(ReplicaRows::instant),
                        externalId = external,
                        sourceUrl =
                            external?.let { "https://www.youtube.com/watch?v=${query(it)}" },
                        addedAt = ReplicaRows.instant(row["added_at"] as Long),
                        unavailable = if (row["unavailable"] == 1L) true else null,
                        posterUrl = row["poster_url"] as String?,
                        channelPosterUrl = row["channel_poster_url"] as String?,
                    )
                }
        if (rows.size <= filter.limit) return rows to null
        return rows.take(filter.limit) to filter.offset + filter.limit
    }

    /** The videos of [ids] the profile browses, by id. */
    fun videos(db: SQLiteConnection, profile: String, ids: Collection<String>) =
        if (ids.isEmpty()) emptyMap()
        else
            videos(db, profile, VideoFilter(onDevice = ids.toSet(), limit = ids.size))
                .first
                .associateBy { it.id }

    /** How many videos match [filter], past its page. */
    fun countVideos(db: SQLiteConnection, profile: String, filter: VideoFilter): Int =
        db.rows("SELECT COUNT(*) ${videosFrom(filter)}", *arguments(profile, filter)) {
                it.getLong(0).toInt()
            }
            .single()

    /**
     * Binds ?1 me, ?2 channel, ?3 id, ?4 unwatched, ?5 q, ?6 progress, ?7 favorites, ?8 onDevice,
     * each of which it names.
     */
    private fun videosFrom(filter: VideoFilter) =
        "FROM item v JOIN item c ON c.id = v.parent_id " +
            "LEFT JOIN item_metadata m ON m.item_id = v.id AND m.source = 'local' " +
            "LEFT JOIN watch_state w ON w.item_id = v.id AND w.account_id = ?1 " +
            "WHERE v.kind = 'video' " +
            "AND v.id IN (SELECT item_id FROM ${filter.audience.view} WHERE account_id = ?1) " +
            "AND (?2 IS NULL OR v.parent_id = ?2) AND (?3 IS NULL OR v.id = ?3) " +
            "AND (NOT ?4 OR COALESCE(w.watched, 0) = 0) " +
            "AND (?5 IS NULL OR instr(lower(v.parsed_title), lower(?5)) > 0) " +
            "AND (NOT ?6 OR COALESCE(w.position_ms, 0) > 0) " +
            "AND (NOT ?7 OR v.id IN (SELECT item_id FROM favorite WHERE account_id = ?1)) " +
            "AND (?8 IS NULL OR ${ReplicaRows.inIds("v.id", "?8")})"

    /** A page's limit and offset follow at ?9 and ?10. */
    private fun arguments(profile: String, filter: VideoFilter): Array<Any?> =
        arrayOf(
            ReplicaRows.id(profile),
            filter.channelId?.let(ReplicaRows::id),
            filter.id?.let(ReplicaRows::id),
            filter.unwatched,
            filter.query,
            filter.inProgress,
            filter.favorites,
            filter.onDevice?.let { ReplicaRows.json(it.toList()) },
        )

    /** The YouTube page of a channel id (UC...) or playlist id (PL...). */
    private fun channelUrl(id: String) =
        if (id.startsWith("PL")) "https://www.youtube.com/playlist?list=${query(id)}"
        else "https://www.youtube.com/channel/${path(id)}"

    /** Go's url.QueryEscape. */
    private fun query(text: String) =
        URLEncoder.encode(text, "UTF-8").replace("*", "%2A").replace("%7E", "~")

    /** Go's url.PathEscape. */
    private fun path(text: String) =
        text.toByteArray().joinToString("") {
            val c = (it.toInt() and 0xff).toChar()
            if (c.isLetterOrDigit() && c.code < 128 || c in "-_.~$&+,:;=@") "$c"
            else "%%%02X".format(it.toInt() and 0xff)
        }

    /** The UTC calendar day of an instant, as the API's dates read. */
    private fun day(ms: Long): LocalDate =
        ReplicaRows.instant(ms).withOffsetSameInstant(ZoneOffset.UTC).toLocalDate()

    /** An empty text is absent, as the server leaves it out. */
    private fun text(value: Any?) = (value as String?)?.takeIf { it.isNotEmpty() }
}
