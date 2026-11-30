package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.BuildConfig
import java.io.File
import java.util.UUID

/**
 * Snapshots and change pages shaped as the server's: a few tables of the v1 projection with their
 * real keys and declared types, ids BLOB, among them 2- and 3-part ones with text parts,
 * server_info's integer key, untyped columns and a reduced `item_shown`.
 */
object SyncFixture {
    val schema =
        """
        CREATE TABLE server_info(id INTEGER PRIMARY KEY, name TEXT NOT NULL, metadata_source TEXT NOT NULL,
            metadata_mode TEXT NOT NULL);
        INSERT INTO server_info VALUES (1, 'Home', 'tmdb', 'remote');
        CREATE TABLE item(id BLOB PRIMARY KEY, library_id BLOB NOT NULL DEFAULT x'00000000000070008000000000000001',
            parent_id BLOB, kind TEXT NOT NULL, parsed_title TEXT NOT NULL, season_number INTEGER,
            episode_number INTEGER, sort_title TEXT, kids_content INTEGER);
        CREATE TABLE item_metadata(item_id BLOB NOT NULL, source TEXT NOT NULL, title TEXT, overview TEXT,
            PRIMARY KEY (item_id, source));
        CREATE TABLE item_genre(item_id BLOB NOT NULL, genre_id BLOB NOT NULL, source TEXT NOT NULL,
            PRIMARY KEY (item_id, genre_id, source));
        CREATE TABLE person(id BLOB PRIMARY KEY, name TEXT NOT NULL);
        CREATE TABLE occasion_phrase(occasion_id BLOB NOT NULL, phrase TEXT NOT NULL,
            PRIMARY KEY (occasion_id, phrase));
        CREATE TABLE account(id BLOB PRIMARY KEY, kind TEXT NOT NULL, name TEXT NOT NULL, has_pin, color TEXT);
        CREATE TABLE account_card(id BLOB PRIMARY KEY, name TEXT NOT NULL, kind TEXT NOT NULL, color TEXT);
        CREATE TABLE watch_state(account_id BLOB NOT NULL, item_id BLOB NOT NULL, position_ms INTEGER NOT NULL,
            watched INTEGER NOT NULL, changed_at INTEGER NOT NULL, PRIMARY KEY (account_id, item_id));
        CREATE VIEW item_shown AS SELECT i.id AS item_id,
            CASE WHEN s.metadata_mode = 'local' THEN l.title ELSE COALESCE(r.title, l.title) END AS title
            FROM item i CROSS JOIN server_info s
            LEFT JOIN item_metadata l ON l.item_id = i.id AND l.source = 'local'
            LEFT JOIN item_metadata r ON r.item_id = i.id AND r.source = 'remote';
        """
            .trimIndent() + "\n"

    /**
     * A snapshot file at [version] whose movies are [titles], ids from uid(1), and [rows] run
     * after.
     */
    fun snapshot(
        directory: File,
        version: Long,
        titles: List<String> = emptyList(),
        rows: String = "",
    ): File {
        directory.mkdirs()
        val file = File(directory, "${UUID.randomUUID()}.sqlite")
        ReplicaFixture.driver.open(file.path).use { db ->
            db.script(schema)
            db.script(
                """
                CREATE TABLE replica_meta(schema INTEGER NOT NULL, version INTEGER NOT NULL,
                    household_id BLOB NOT NULL);
                INSERT INTO replica_meta VALUES (1, $version, ${sqlId(7)});
                """
                    .trimIndent() + "\n",
            )
            titles.forEachIndexed { i, title ->
                db.execute(
                    "INSERT INTO item(id, kind, parsed_title) VALUES (${sqlId(i + 1)}, 'movie', ?)",
                    title,
                )
            }
            if (rows.isNotEmpty()) db.script(rows.trimIndent() + "\n")
        }
        return file
    }

    fun ranges(
        apiMin: String = BuildConfig.API_VERSION,
        apiMax: String = BuildConfig.API_VERSION,
        schemaMax: Int = 1,
    ) = """{"apiMin":"$apiMin","apiMax":"$apiMax","schemaMin":1,"schemaMax":$schemaMax}"""

    fun mode(mode: String, ranges: String = ranges()) = """{"mode":"$mode","ranges":$ranges}"""

    /** uid(n) as a JSON string, for the id cells of a page. */
    fun id(n: Int) = "\"${uid(n)}\""

    /** A table's changed rows, its columns and rows each a JSON array literal. */
    data class Table(val name: String, val columns: String, val rows: String)

    /** [tombstones] as table to keys, a JSON array literal. */
    fun diff(
        version: Long,
        cursor: String? = null,
        tables: List<Table> = emptyList(),
        tombstones: List<Pair<String, String>> = emptyList(),
        ranges: String = ranges(),
    ): String {
        val t =
            tables.joinToString(",") {
                """{"name":"${it.name}","columns":${it.columns},"rows":${it.rows}}"""
            }
        val k = tombstones.joinToString(",") { """{"table":"${it.first}","keys":${it.second}}""" }
        val c = cursor?.let { ""","cursor":"$it"""" } ?: ""
        return """{"mode":"diff","ranges":$ranges,"version":$version$c,"tables":[$t],"tombstones":[$k]}"""
    }
}
