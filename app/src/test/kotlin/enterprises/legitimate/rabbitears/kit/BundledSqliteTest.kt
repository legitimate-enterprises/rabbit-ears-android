package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// The replica runs SQL the server ships, which Android's own SQLite is too old for on every
// supported API level; these pin the bundled engine's features that SQL relies on.
class BundledSqliteTest {
    private val driver = BundledSQLiteDriver()

    private fun memory(): SQLiteConnection = driver.open(":memory:")

    private fun SQLiteConnection.texts(sql: String): List<String> =
        prepare(sql).use { s -> buildList { while (s.step()) add(s.getText(0)) } }

    private fun SQLiteConnection.blobs(sql: String): List<ByteArray> =
        prepare(sql).use { s -> buildList { while (s.step()) add(s.getBlob(0)) } }

    @Test
    fun theVersionHasContentlessUnindexed() {
        val version = memory().use { it.texts("SELECT sqlite_version()").single() }
        val (major, minor) = version.split(".").map(String::toInt)
        assertTrue(version, major > 3 || (major == 3 && minor >= 47))
    }

    @Test
    fun fullTextSearchMatchesOnlyTheRowsWithTheTerm() {
        val titles =
            memory().use {
                it.execSQL("CREATE VIRTUAL TABLE titles USING fts5(name)")
                it.execSQL("INSERT INTO titles(name) VALUES ('Rabbit Ears'), ('Bunny Hop')")
                it.texts("SELECT name FROM titles WHERE titles MATCH 'ears'")
            }
        assertEquals(listOf("Rabbit Ears"), titles)
    }

    @Test
    fun aContentlessTableKeepsAndDeletesByItsUnindexedColumn() {
        val kept =
            memory().use {
                it.execSQL(
                    "CREATE VIRTUAL TABLE titles USING fts5(key UNINDEXED, name, " +
                        "tokenize = 'trigram', content = '', contentless_delete = 1, " +
                        "contentless_unindexed = 1)",
                )
                it.execSQL(
                    "INSERT INTO titles(key, name) VALUES (x'01', 'Rabbit Ears'), (x'02', 'Rabbit Hop')",
                )
                it.execSQL("DELETE FROM titles WHERE key IN (x'01')")
                it.blobs("SELECT key FROM titles WHERE titles MATCH 'rabbit'")
            }
        assertEquals(1, kept.size)
        assertArrayEquals(byteArrayOf(2), kept.single())
    }

    @Test
    fun unhexSkipsTheDashesOfAUuidFromAJsonList() {
        val ids =
            memory().use {
                it.blobs(
                    "SELECT unhex(value, '-') FROM " +
                        "json_each('[\"00000000-0000-7000-8000-00000000002a\"]')",
                )
            }
        assertArrayEquals(
            byteArrayOf(0, 0, 0, 0, 0, 0, 0x70, 0, -0x80, 0, 0, 0, 0, 0, 0, 0x2a),
            ids.single(),
        )
    }

    @Test
    fun anUpsertReplacesTheValueOfAnExistingKey() {
        val value =
            memory().use {
                it.execSQL("CREATE TABLE meta(key TEXT PRIMARY KEY, value TEXT)")
                for (v in listOf("a", "b")) {
                    it.execSQL(
                        "INSERT INTO meta VALUES ('cursor', '$v') " +
                            "ON CONFLICT (key) DO UPDATE SET value = excluded.value",
                    )
                }
                it.texts("SELECT value FROM meta")
            }
        assertEquals(listOf("b"), value)
    }

    @Test
    fun lagAndLeadNameARowsNeighbors() {
        val neighbors =
            memory().use {
                it.texts(
                    "WITH t(n) AS (VALUES ('a'), ('b'), ('c')) SELECT " +
                        "coalesce(LAG(n) OVER w, '-') || coalesce(LEAD(n) OVER w, '-') " +
                        "FROM t WINDOW w AS (ORDER BY n)",
                )
            }
        assertEquals(listOf("-b", "ac", "b-"), neighbors)
    }

    @Test
    fun anAttachedDatabaseFileIsQueryable() {
        val dir = Files.createTempDirectory("replica").toFile()
        try {
            val other = dir.resolve("other.sqlite").path
            driver.open(other).use {
                it.execSQL("CREATE TABLE shows(name TEXT)")
                it.execSQL("INSERT INTO shows VALUES ('Antenna')")
            }
            val names =
                driver.open(dir.resolve("main.sqlite").path).use {
                    it.prepare("ATTACH DATABASE ? AS other").use { s ->
                        s.bindText(1, other)
                        s.step()
                    }
                    it.texts("SELECT name FROM other.shows")
                }
            assertEquals(listOf("Antenna"), names)
        } finally {
            dir.deleteRecursively()
        }
    }
}
