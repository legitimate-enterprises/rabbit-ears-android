package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import enterprises.legitimate.rabbitears.api.models.AccountKind
import enterprises.legitimate.rabbitears.api.models.Audience
import enterprises.legitimate.rabbitears.api.models.Genre
import enterprises.legitimate.rabbitears.api.models.Item
import enterprises.legitimate.rabbitears.api.models.ItemKind
import enterprises.legitimate.rabbitears.api.models.ItemMetadata
import enterprises.legitimate.rabbitears.api.models.Person
import enterprises.legitimate.rabbitears.api.models.WatchState
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * Replica rows as the generated types the screens read, field for field as the server's responses
 * carry them for the same rows, once this client has decoded them.
 */
object ReplicaRows {
    /**
     * The card of the account in [column] when the profile bound at [me] may see it through
     * account_visible, which never pairs a profile with itself; none for a deleted account.
     */
    fun visibleCard(me: String, column: String) =
        "account_card c JOIN account_visible v ON v.account_id = c.id " +
            "WHERE v.profile_id = $me AND c.id = $column"

    /** The [column] profile_art names for item [key] as the profile bound at [me] is shown it. */
    fun art(column: String, key: String, me: String) =
        "(SELECT $column FROM profile_art WHERE account_id = $me AND item_id = $key)"

    /**
     * Movies, shows, seasons and episodes as listItems answers them, over `item i`, its art bound
     * to the profile at the first two parameters; a read adds its own condition on `i`.
     */
    val ITEM_SQL =
        "SELECT ${art("poster_url", "i.id", "?")} AS poster_url, " +
            "${art("backdrop_url", "i.id", "?")} AS backdrop_url, " +
            "i.id, i.library_id, i.parent_id, i.kind, i.parsed_title, i.sort_title, i.parsed_year, " +
            "i.season_number, i.episode_number, i.added_at, i.audience, i.shown_audience, " +
            "m.item_id IS NOT NULL AS described, m.provider, m.provider_id, m.status, m.title, " +
            "m.overview, m.release_date, m.runtime_minutes, m.content_rating, m.poster_path, " +
            "m.backdrop_path, m.fetched_at, " +
            "(SELECT COUNT(*) > 0 AND COUNT(*) = COUNT(uf.missing_at) FROM item_file ux " +
            "JOIN media_file uf ON uf.id = ux.media_file_id WHERE ux.item_id = i.id) AS unavailable " +
            "FROM item i LEFT JOIN item_shown m ON m.item_id = i.id " +
            "WHERE i.kind IN ('movie', 'show', 'season', 'episode')"

    /** The catalog items [condition] keeps, each with its genres and the art [profile] is shown. */
    fun items(
        db: SQLiteConnection,
        condition: String,
        arguments: List<Any?> = emptyList(),
        profile: String,
    ): List<Item> {
        val me = id(profile)
        val rows =
            db.rows("$ITEM_SQL AND $condition", me, me, *arguments.toTypedArray()) { it.row() }
        val genres = genres(db, rows.map { Uid.text(it["id"] as ByteArray) })
        return rows.mapNotNull { item(it, genres[Uid.text(it["id"] as ByteArray)].orEmpty()) }
    }

    /** Null for a kind this build does not know. */
    fun item(row: Map<String, Any?>, genres: List<Genre>): Item? {
        val kind = ItemKind.entries.firstOrNull { it.value == row["kind"] } ?: return null
        // The replica carries neither audit instant; nothing reads them.
        val added = instant(row["added_at"] as Long)
        val shows = kind == ItemKind.movie || kind == ItemKind.show
        val audience = audience(row["audience"]).takeIf { shows }
        val shown = audience(row["shown_audience"]).takeIf { shows }
        return Item(
            id = Uid.text(row["id"] as ByteArray),
            libraryId = Uid.text(row["library_id"] as ByteArray),
            kind = kind,
            parsedTitle = row["parsed_title"] as String,
            addedAt = added,
            createdAt = added,
            modifiedAt = added,
            parentId = (row["parent_id"] as ByteArray?)?.let(Uid::text),
            sortTitle = (row["sort_title"] as String?).takeIf { shows },
            parsedYear = (row["parsed_year"] as Long?)?.toInt(),
            seasonNumber = (row["season_number"] as Long?)?.toInt(),
            episodeNumber = (row["episode_number"] as Long?)?.toInt(),
            metadata = if (row["described"] == 1L) metadata(row) else null,
            genres = genres,
            unavailable = if (row["unavailable"] == 1L) true else null,
            audience = audience,
            shownAudience = shown,
            kidsContent = if (shows) shown == Audience.kids else null,
            posterUrl = row["poster_url"] as String?,
            backdropUrl = row["backdrop_url"] as String?,
        )
    }

    /** An account's `kind` column; null for a value this build does not know. */
    fun accountKind(value: String): AccountKind? =
        AccountKind.entries.firstOrNull { it.value == value }

    /** An item's `audience` column; null unmarked, or for a value this build does not know. */
    fun audience(value: Any?): Audience? = Audience.entries.firstOrNull { it.value == value }

    fun watchState(row: Map<String, Any?>) =
        WatchState(
            itemId = Uid.text(row["item_id"] as ByteArray),
            positionMs = row["position_ms"] as Long,
            watched = row["watched"] == 1L,
            playCount = (row["play_count"] as Long).toInt(),
            changedAt = instant(row["changed_at"] as Long),
            editionId = (row["edition_id"] as ByteArray?)?.let(Uid::text),
            lastPlayedAt = (row["last_played_at"] as Long?)?.let(::instant),
        )

    fun person(row: Map<String, Any?>) =
        Person(
            id = Uid.text(row["id"] as ByteArray),
            name = row["name"] as String,
            tmdbId = row["tmdb_id"] as Long?,
            profilePath = text(row["profile_path"]),
            headshotUrl = text(row["headshot_url"]),
        )

    private val KIDS_RATINGS =
        mapOf(ItemKind.movie to setOf("G"), ItemKind.show to setOf("TV-Y", "TV-Y7", "TV-G"))
    private val EVERYONE_RATINGS =
        mapOf(ItemKind.movie to setOf("PG", "PG-13"), ItemKind.show to setOf("TV-PG", "TV-14"))

    /**
     * The `item.shown_audience` of a row marked for [marked], an SQL expression: as the server's
     * item.ShownAudience, the mark, else the rating's bracket, else adults. For an UPDATE of
     * `item`, which a local write uses until the server's own value syncs.
     */
    fun shownAudienceSql(marked: String): String {
        fun list(ratings: Set<String>?) = ratings.orEmpty().joinToString(",", "(", ")") { "'$it'" }
        val rating = "(SELECT s.content_rating FROM item_shown s WHERE s.item_id = item.id)"
        val titles =
            listOf(ItemKind.movie, ItemKind.show).joinToString(" ") {
                "WHEN kind = '${it.value}' THEN COALESCE($marked, CASE " +
                    "WHEN $rating IN ${list(KIDS_RATINGS[it])} THEN 'kids' " +
                    "WHEN $rating IN ${list(EVERYONE_RATINGS[it])} THEN 'everyone' ELSE 'adults' END)"
            }
        return "CASE $titles WHEN kind = 'channel' THEN COALESCE($marked, 'adults') END"
    }

    /**
     * An absent status or provider decodes as the spec's default, as the server's answer would; a
     * value this build does not know stays unknown.
     */
    private fun metadata(row: Map<String, Any?>) =
        ItemMetadata(
            status =
                text(row["status"])?.let { s ->
                    ItemMetadata.Status.entries.firstOrNull { it.value == s }
                        ?: ItemMetadata.Status.unknown_default_open_api
                } ?: ItemMetadata.Status.unmatched,
            provider =
                text(row["provider"])?.let { p ->
                    ItemMetadata.Provider.entries.firstOrNull { it.value == p }
                        ?: ItemMetadata.Provider.unknown_default_open_api
                } ?: ItemMetadata.Provider.tmdb,
            providerId = row["provider_id"] as Long?,
            title = text(row["title"]),
            overview = text(row["overview"]),
            releaseDate = day(text(row["release_date"])),
            runtimeMinutes = (row["runtime_minutes"] as Long?)?.toInt(),
            contentRating = text(row["content_rating"]),
            posterPath = shown(text(row["poster_path"])),
            backdropPath = shown(text(row["backdrop_path"])),
            fetchedAt = (row["fetched_at"] as Long?)?.let(::instant),
        )

    /**
     * An image path as the server shows it to all but an admin: TMDB's (`/<name>`) whole, and an
     * address in the server's own store (`<store>/<name>`) by its file name.
     */
    private fun shown(path: String?): String? =
        if (path == null || path.startsWith("/")) path else path.split("/").lastOrNull()

    /** Each item's genres by name, as the server reads them. */
    private fun genres(db: SQLiteConnection, ids: List<String>): Map<String, List<Genre>> =
        db.rows(
                "SELECT ig.item_id, g.id, g.name, g.tmdb_id FROM genre g " +
                    "JOIN item_genre_shown ig ON ig.genre_id = g.id " +
                    "WHERE ${inIds("ig.item_id", "?")} ORDER BY g.name",
                json(ids),
            ) {
                Uid.text(it.getBlob(0)) to
                    Genre(
                        Uid.text(it.getBlob(1)),
                        it.getText(2),
                        if (it.isNull(3)) null else it.getLong(3),
                    )
            }
            .groupBy({ it.first }, { it.second })

    /**
     * The argument for [inIds] and [idList], the one way to bind a list of ids: a JSON array of
     * their strings.
     */
    fun json(ids: Iterable<String>) = ids.joinToString(",", "[", "]") { "\"$it\"" }

    /** Text compared with a BLOB id matches nothing, so the unhex is required. */
    fun idList(param: String) = "SELECT unhex(value, '-') FROM json_each($param)"

    /** `<column> IN` the ids of the [json] bound at [param]. */
    fun inIds(column: String, param: String) = "$column IN (${idList(param)})"

    /** An empty text is absent, as the server leaves it out. */
    private fun text(value: Any?) = (value as String?)?.takeIf { it.isNotEmpty() }

    /** A release date the server sends only when it reads as a calendar day. */
    private fun day(value: String?): LocalDate? = value?.let {
        runCatching { LocalDate.parse(it) }.getOrNull()
    }

    /** The replica's instants are Unix milliseconds. */
    fun instant(ms: Long): OffsetDateTime =
        OffsetDateTime.ofInstant(Instant.ofEpochMilli(ms), ZoneOffset.UTC)

    /**
     * An ORDER BY list run backwards: every term flips but an `… IS NULL` one, so the rows lacking
     * that value stay last. Each list ends on an id, so the reversal is whole and pages as the
     * forward order does.
     */
    fun reversed(order: String): String {
        val terms = mutableListOf<String>()
        var term = StringBuilder()
        var depth = 0
        for (c in order) {
            if (c == ',' && depth == 0) {
                terms += term.toString()
                term = StringBuilder()
                continue
            }
            if (c == '(') depth++ else if (c == ')') depth--
            term.append(c)
        }
        terms += term.toString()
        return terms.joinToString(", ") {
            val t = it.trim()
            when {
                t.endsWith(" IS NULL") -> t
                t.endsWith(" DESC") -> t.removeSuffix(" DESC")
                else -> "$t DESC"
            }
        }
    }

    /**
     * [order] run forward or backwards, as [reversed] runs an ORDER BY: the rows [lacks] holds
     * last.
     */
    fun <T> ordered(order: Comparator<T>, reversed: Boolean, lacks: (T) -> Boolean): Comparator<T> =
        compareBy(lacks).then(if (reversed) order.reversed() else order)

    /** An id as the replica stores it. */
    fun id(text: String): ByteArray =
        Uid.bytes(text) ?: throw IllegalArgumentException("Not an id: $text")
}

/** The current row by column name, each value in the class SQLite stores it in. */
internal fun SQLiteStatement.row(): Map<String, Any?> =
    (0 until getColumnCount()).associate { getColumnName(it) to value(it) }
