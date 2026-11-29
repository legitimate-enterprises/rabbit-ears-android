package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection

/**
 * Search over the replica as the server's search matches: a case-insensitive substring of a movie's
 * or show's parsed or shown title, or of an episode's shown title, or of a person's name; those
 * starting with the query first, then by title. The full-text tables live in the replica file only,
 * built when a snapshot is adopted and kept by each diff. They narrow the candidates; the server's
 * own `instr(lower(…))` test decides, so non-ASCII case folds as on the server.
 */
object ReplicaSearch {
    /** Trigrams match any substring of three code points or more. */
    private const val SHORTEST = 3

    /** Changed ids re-indexed per statement: each scans the unindexed id column once. */
    private const val CHUNK = 500

    private const val INDEX_ITEMS =
        "INSERT INTO fts_item(item_id, parsed_title, title) " +
            "SELECT i.id, i.parsed_title, s.title FROM item i LEFT JOIN item_shown s ON s.item_id = i.id " +
            "WHERE i.kind IN ('movie', 'show', 'episode')"

    private const val INDEX_PEOPLE =
        "INSERT INTO fts_person(person_id, name) SELECT id, name FROM person"

    /**
     * What an item sorts by: a movie or show its sort title, else, where the server sent none, the
     * title shown; anything else its parsed title.
     */
    internal const val TITLE_ORDER =
        "CASE WHEN i.kind IN ('movie', 'show') THEN COALESCE(i.sort_title, " +
            "(SELECT st.title FROM item_shown st WHERE st.item_id = i.id), i.parsed_title) " +
            "ELSE i.parsed_title END COLLATE NOCASE, i.season_number, i.episode_number, i.id"

    fun build(db: SQLiteConnection) {
        db.execute(
            "CREATE VIRTUAL TABLE fts_item USING fts5(item_id UNINDEXED, parsed_title, title, " +
                "tokenize = 'trigram', content = '', contentless_delete = 1, contentless_unindexed = 1)",
        )
        db.execute(
            "CREATE VIRTUAL TABLE fts_person USING fts5(person_id UNINDEXED, name, " +
                "tokenize = 'trigram', content = '', contentless_delete = 1, contentless_unindexed = 1)",
        )
        db.execute(INDEX_ITEMS)
        db.execute(INDEX_PEOPLE)
    }

    /**
     * Re-indexes after a diff. [changed] holds, by table, the first key part of each row written or
     * deleted; a changed `server_info` can change every shown title.
     */
    fun update(db: SQLiteConnection, changed: Map<String, List<Any?>>) {
        if (changed["server_info"] != null) {
            db.execute("DELETE FROM fts_item")
            db.execute(INDEX_ITEMS)
        } else {
            for (ids in chunks(changed["item"].orEmpty() + changed["item_metadata"].orEmpty())) {
                val list = ids.joinToString(", ") { "?" }
                db.execute("DELETE FROM fts_item WHERE item_id IN ($list)", *ids.toTypedArray())
                db.execute("$INDEX_ITEMS AND i.id IN ($list)", *ids.toTypedArray())
            }
        }
        for (ids in chunks(changed["person"].orEmpty())) {
            val list = ids.joinToString(", ") { "?" }
            db.execute("DELETE FROM fts_person WHERE person_id IN ($list)", *ids.toTypedArray())
            db.execute("$INDEX_PEOPLE WHERE id IN ($list)", *ids.toTypedArray())
        }
    }

    private fun chunks(ids: List<Any?>): List<List<Any?>> =
        ids.distinctBy { (it as? ByteArray)?.toList() ?: it }.chunked(CHUNK)

    /** Movies, shows and episodes, in the server's order for search. */
    fun items(query: String, db: SQLiteConnection): List<String> =
        db.rows(
            "SELECT i.id FROM item i LEFT JOIN item_shown s ON s.item_id = i.id " +
                "WHERE ${candidates("fts_item", "item_id", "i.id", query)} (?1 = '' " +
                "OR i.kind IN ('movie', 'show') AND instr(lower(i.parsed_title), lower(?1)) > 0 " +
                "OR i.kind IN ('movie', 'show', 'episode') AND instr(lower(s.title), lower(?1)) > 0) " +
                "ORDER BY NOT (instr(lower(i.parsed_title), lower(?1)) = 1 " +
                "OR instr(lower(COALESCE(s.title, '')), lower(?1)) = 1), $TITLE_ORDER",
            *arguments(query),
        ) {
            Uid.text(it.getBlob(0))
        }

    fun people(query: String, db: SQLiteConnection): List<String> =
        db.rows(
            "SELECT p.id FROM person p " +
                "WHERE ${candidates("fts_person", "person_id", "p.id", query)} " +
                "instr(lower(p.name), lower(?1)) > 0 " +
                "ORDER BY instr(lower(p.name), lower(?1)) != 1, p.name COLLATE NOCASE, p.id",
            *arguments(query),
        ) {
            Uid.text(it.getBlob(0))
        }

    /**
     * The rows [table] finds for the query, as a condition on [id]; none for a query too short to
     * hold a trigram, which every row then meets.
     */
    private fun candidates(table: String, key: String, id: String, query: String) =
        if (short(query)) "" else "$id IN (SELECT $key FROM $table WHERE $table MATCH ?2) AND"

    private fun short(query: String) = query.codePointCount(0, query.length) < SHORTEST

    /** The query, and second one FTS5 string, which a trigram table reads as a substring. */
    private fun arguments(query: String): Array<Any?> =
        if (short(query)) arrayOf(query) else arrayOf(query, "\"${query.replace("\"", "\"\"")}\"")
}
