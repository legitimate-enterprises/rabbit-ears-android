package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.UUID
import java.util.zip.GZIPInputStream

/** uid.N(n) as the server's tests write it, as its canonical string. */
fun uid(n: Int): String = "00000000-0000-7000-8000-%012x".format(n)

/** uid.N(n) as a SQL blob literal. */
fun sqlId(n: Int): String = "x'00000000000070008000%012x'".format(n)

/** uid.N(n) as its 16 bytes. */
fun idBytes(n: Int): ByteArray = Uid.bytes(uid(n))!!

/** Runs each statement of [sql], which ends each with a semicolon at the end of a line. */
fun SQLiteConnection.script(sql: String) {
    sql.split(Regex(";\\s*\\n"))
        .map { it.trim().removeSuffix(";") }
        .filter { it.isNotEmpty() }
        .forEach { execute(it) }
}

/** A test resource under replica/. */
fun resource(name: String): String =
    ReplicaFixture::class.java.getResource("/replica/$name")!!.readText()

/**
 * A replica directory of its own, and snapshots shaped as the server ships them: tables with
 * primary keys and no foreign keys, a view, an index and the one-row `replica_meta`.
 */
class ReplicaFixture {
    private val root = Files.createTempDirectory("replica").toFile()
    val directory = File(root, "Replica")
    val downloads = File(root, "Snapshots")
    private val opened = mutableListOf<Replica>()

    val queue
        get() = File(directory, "queue.sqlite")

    val pointer
        get() = File(directory, "current")

    suspend fun open(): Replica =
        Replica(directory).also {
            opened += it
            it.open()
        }

    /**
     * A downloaded snapshot at [version] of household uid(7) whose items are [titles], ids from
     * uid(1).
     */
    fun snapshot(version: Long, schema: Long = 1, titles: List<String> = listOf("Antenna")): File {
        val file = part()
        driver.open(file.path).use { db ->
            db.script(
                """
                CREATE TABLE replica_meta(schema INTEGER NOT NULL, version INTEGER NOT NULL,
                    household_id BLOB NOT NULL);
                CREATE TABLE item(id BLOB PRIMARY KEY, title TEXT NOT NULL);
                CREATE TABLE watch_state(account_id BLOB NOT NULL, item_id BLOB NOT NULL,
                    position_ms INTEGER NOT NULL, PRIMARY KEY (account_id, item_id));
                CREATE TABLE playlist(id BLOB PRIMARY KEY, account_id BLOB NOT NULL, name TEXT NOT NULL);
                CREATE VIEW item_shown AS SELECT * FROM item;
                CREATE INDEX item_title ON item(title);
                """
                    .trimIndent() + "\n",
            )
            db.execute("INSERT INTO replica_meta VALUES (?, ?, ${sqlId(7)})", schema, version)
            titles.forEachIndexed { i, title ->
                db.execute("INSERT INTO item VALUES (${sqlId(i + 1)}, ?)", title)
            }
        }
        return file
    }

    /** The server's real snapshot of its seeded test fixture, as downloaded. */
    fun served(): File =
        part().also { file ->
            GZIPInputStream(javaClass.getResourceAsStream("/replica/snapshot.sqlite.gz")!!).use {
                file.outputStream().use(it::copyTo)
            }
        }

    /**
     * A replica of "Antenna" and one kept value, left closed as when the app ends, so damage to its
     * files is not masked by open ones.
     */
    suspend fun closedWithAKeptValue() {
        val replica = open()
        replica.adopt(snapshot(version = 5, titles = listOf("Antenna")))
        replica.write { it.execute(keep("a")) }
        replica.close()
        for (name in listOf(current(), "queue.sqlite")) {
            check(!File(directory, "$name-wal").exists()) { "$name is open" }
        }
    }

    /** The name `current` holds. */
    fun current(): String = pointer.readText()

    fun names(): List<String> = directory.list().orEmpty().sorted()

    /** What open would delete: anything but the pointer, the file it names and the queue. */
    fun strays(): List<String> {
        val current = runCatching { current() }.getOrNull()
        return names().filter {
            it != "current" &&
                !it.startsWith("queue.sqlite") &&
                (current == null || !it.startsWith(current))
        }
    }

    /** The keys of the queue's `meta`, in order. */
    fun kept(): List<String> =
        driver.open(queue.path).use { db ->
            db.rows("SELECT key FROM meta ORDER BY key") { it.getText(0) }
        }

    fun queuedActions(): List<String> =
        driver.open(queue.path).use { db ->
            db.rows("SELECT uuid FROM action ORDER BY seq") { it.getText(0) }
        }

    suspend fun remove() {
        opened.forEach { runCatching { it.wipe() } }
        root.deleteRecursively()
    }

    /**
     * A replica in sync schema 1, as adopted from a snapshot: its search index built and [rows]
     * written first. Without [sample] it holds only `server_info`, whose settings show TMDB's
     * metadata alone; with it, the server's seeded test fixture.
     */
    suspend fun v1(sample: Boolean = false, rows: (SQLiteConnection) -> Unit = {}): Replica {
        val replica = open()
        replica.adopt(v1File(sample, rows), ReplicaSearch::build)
        return replica
    }

    /** The snapshot [v1] adopts, at version 1, as the server serves it. */
    fun v1File(sample: Boolean = false, rows: (SQLiteConnection) -> Unit = {}): File {
        val file = part()
        driver.open(file.path).use { db ->
            db.script(resource("v1.sql"))
            if (sample) db.script(resource("sample.sql"))
            else {
                db.execute("INSERT INTO replica_meta VALUES (1, 1, ${sqlId(7)})")
                db.execute("INSERT INTO server_info VALUES (1, 'Home', 'remote', 'only')")
            }
            rows(db)
        }
        return file
    }

    private fun part(): File {
        downloads.mkdirs()
        return File(downloads, "${UUID.randomUUID()}.part")
    }

    companion object {
        val driver = BundledSQLiteDriver()

        fun enqueue(uuid: String) =
            "INSERT INTO queue.action(uuid, operation_id, method, path, body, profile_id, at) " +
                "VALUES ('$uuid', 'putWatchState', 'PUT', '/profiles/${uid(1)}/watch-state/${uid(5)}', " +
                "x'7b7d', ${sqlId(1)}, 1800000000000)"

        /** A queued reportClientErrors, which writes no replica row. */
        fun enqueueReport(uuid: String) =
            "INSERT INTO queue.action(uuid, operation_id, method, path, body, profile_id, at) " +
                "VALUES ('$uuid', 'reportClientErrors', 'POST', '/client-errors', x'7b7d', " +
                "${sqlId(1)}, 1800000000000)"

        /** A value kept in the queue's `meta`, which outlives every snapshot. */
        fun keep(key: String) = "INSERT INTO queue.meta VALUES ('$key', 1)"

        /** SQLite no longer knows the file as a database. */
        fun breakHeader(file: File) = overwrite(file, 0, 100)

        /** The header stands; the second page, a table's root, is garbage. */
        fun breakPage(file: File) = overwrite(file, 4096, 4096)

        private fun overwrite(file: File, offset: Long, count: Int) =
            RandomAccessFile(file, "rw").use {
                it.seek(offset)
                it.write(ByteArray(count) { 0xA5.toByte() })
            }
    }
}
