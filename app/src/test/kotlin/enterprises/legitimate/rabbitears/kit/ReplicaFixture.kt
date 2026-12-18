package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.UUID
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.withContext

/** uid.N(n) as the server's tests write it, as its canonical string. */
fun uid(n: Int): String = "00000000-0000-7000-8000-%012x".format(n)

/** uid.N(n) as a SQL blob literal. */
fun sqlId(n: Int): String = "x'00000000000070008000%012x'".format(n)

/** uid.N(n) as its 16 bytes. */
fun idBytes(n: Int): ByteArray = Uid.bytes(uid(n))!!

/** A test's own write of rows, which reports nothing changed. */
suspend fun <T> Replica.seed(body: (SQLiteConnection) -> T): T = write {
    Replica.Written(body(it), Replica.Changed.NONE)
}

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
        replica.seed { it.execute(keep("a")) }
        replica.close()
        for (name in listOf(current(), "queue.sqlite")) {
            check(!File(directory, "$name-wal").exists()) { "$name is open" }
        }
    }

    /** [me] as the app keeps it for the server at [base], which a launch out of reach opens on. */
    /** On the models' own thread, so a Me a model kept earlier never lands over this one. */
    suspend fun keepMe(me: String, base: String = "https://192.168.1.20") =
        withContext(AppModel.keeping) {
            val replica = open()
            replica.keep(me.toByteArray(), AppModel.keptMe(base))
            replica.close()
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

    /** The keys of the queue's `meta`, in order, waiting out the app's write of its Me. */
    fun kept(): List<String> =
        driver.open(queue.path).use { db ->
            db.execute("PRAGMA busy_timeout = 2000")
            db.rows("SELECT key FROM meta ORDER BY key") { it.getText(0) }
        }

    /** The queued actions' ids, in order, waiting out the app's write of its Me. */
    fun queuedActions(): List<String> =
        driver.open(queue.path).use { db ->
            db.execute("PRAGMA busy_timeout = 2000")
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

        /**
         * The header and every table stand; the fifth page, the root of `item`'s primary key index,
         * is garbage. `quick_check` reports that in its result, where damage to a table makes it
         * throw. The driver makes files with auto-vacuum on, so the second page is the pointer map,
         * damage to which `quick_check` reports on macOS but not on Linux.
         */
        fun breakPage(file: File) = overwrite(file, 4 * 4096L, 4096)

        private fun overwrite(file: File, offset: Long, count: Int) =
            RandomAccessFile(file, "rw").use {
                it.seek(offset)
                it.write(ByteArray(count) { 0xA5.toByte() })
            }
    }
}

/** Instants are ISO 8601 text, stored as Unix milliseconds. */
fun ms(instant: String): Long = java.time.Instant.parse(instant).toEpochMilli()

/*
 * Rows of sync schema 1, written as [Json] writes the server's answers for them.
 */

/** Fills item [id]'s shown_audience as the server's triggers do, once its rating is in place. */
fun SQLiteConnection.shown(id: Int) =
    execute(
        "UPDATE item SET shown_audience = ${ReplicaRows.shownAudienceSql("audience")} WHERE id = ?",
        idBytes(id),
    )

/**
 * A catalog item as [Json.item] describes it, its metadata in a matched TMDB row. [audience] is who
 * the item is marked for; without it the rating decides, as on the server. [genres] are uid(n) to
 * name.
 */
fun SQLiteConnection.item(
    id: Int,
    kind: String,
    title: String,
    parent: Int? = null,
    season: Int? = null,
    episode: Int? = null,
    added: String = "2026-01-01T00:00:00Z",
    runtime: Int? = null,
    rating: String? = null,
    year: Int? = null,
    genres: List<Pair<Int, String>> = emptyList(),
    audience: String? = null,
    library: Int = 1,
) {
    execute(
        "INSERT INTO item(id, library_id, parent_id, kind, parsed_title, parsed_year, season_number, " +
            "episode_number, added_at, audience) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        idBytes(id),
        idBytes(library),
        parent?.let(::idBytes),
        kind,
        title,
        year,
        season,
        episode,
        ms(added),
        audience,
    )
    execute(
        "INSERT INTO item_metadata(item_id, source, provider, status, runtime_minutes, " +
            "content_rating) VALUES (?, 'remote', 'tmdb', 'matched', ?, ?)",
        idBytes(id),
        runtime,
        rating,
    )
    shown(id)
    for ((genre, name) in genres) {
        execute("INSERT OR IGNORE INTO genre(id, name) VALUES (?, ?)", idBytes(genre), name)
        execute(
            "INSERT INTO item_genre(item_id, genre_id, source) VALUES (?, ?, 'remote')",
            idBytes(id),
            idBytes(genre),
        )
    }
}

/** A watch state as [Json.watch] describes it, for [profile]. */
fun SQLiteConnection.watch(
    item: Int,
    profile: Int,
    position: Long = 0,
    watched: Boolean = false,
    played: String? = null,
    edition: Int? = null,
    plays: Int = 0,
) =
    execute(
        "INSERT INTO watch_state(account_id, item_id, position_ms, watched, play_count, " +
            "last_played_at, changed_at, edition_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
        idBytes(profile),
        idBytes(item),
        position,
        watched,
        plays,
        played?.let(::ms),
        ms("2026-01-01T00:00:00Z"),
        edition?.let(::idBytes),
    )

/** A profile of household uid(7); a kid's ceilings are the server's ratings, as PG or TV-Y7. */
fun SQLiteConnection.account(
    id: Int,
    name: String,
    kind: String = "adult",
    hidingKids: Boolean = false,
    filter: String = "ratings",
    movies: String? = null,
    tv: String? = null,
) =
    execute(
        "INSERT INTO account(id, kind, name, is_admin, household_id, filter_mode, movie_ceiling, " +
            "tv_ceiling, created_at, modified_at, hide_kids_content, no_autoplay, has_pin, pending) " +
            "VALUES (?, ?, ?, 0, ${sqlId(7)}, ?, ?, ?, 0, 0, ?, 0, 0, 0)",
        idBytes(id),
        kind,
        name,
        filter,
        movies,
        tv,
        hidingKids,
    )

/** Ships the account_visible pair of [profile] and each of [accounts]. */
fun SQLiteConnection.visible(profile: Int, vararg accounts: Int) {
    for (account in accounts) execute(
        "INSERT INTO account_visible(profile_id, account_id) VALUES (?, ?)",
        idBytes(profile),
        idBytes(account),
    )
}

/**
 * TMDB's `/<poster>.jpg` and `/<backdrop>.jpg` as an item's art, which `profile_art` names as
 * [address] of each, the backdrop in the w1280 store.
 */
fun SQLiteConnection.art(item: Int, poster: String?, backdrop: String? = null) =
    execute(
        "INSERT INTO item_metadata(item_id, source, provider, status, poster_path, backdrop_path) " +
            "VALUES (?, 'remote', 'tmdb', 'matched', ?, ?) ON CONFLICT (item_id, source) DO UPDATE " +
            "SET provider = 'tmdb', poster_path = excluded.poster_path, " +
            "backdrop_path = excluded.backdrop_path",
        idBytes(item),
        poster?.let { "/$it.jpg" },
        backdrop?.let { "/$it.jpg" },
    )

/** Where the server serves TMDB's image [name] from its [store]. */
fun address(name: String, store: String = "w500") = "/api/v2/artwork/$store/$name.jpg"

fun SQLiteConnection.person(
    id: Int,
    name: String,
    tmdb: Long? = null,
    profile: String? = null,
    headshot: String? = null,
) =
    execute(
        "INSERT INTO person(id, tmdb_id, name, profile_path, headshot_url) VALUES (?, ?, ?, ?, ?)",
        idBytes(id),
        tmdb,
        name,
        profile,
        headshot,
    )

fun SQLiteConnection.credit(
    id: Int,
    item: Int,
    person: Int,
    kind: String,
    position: Int = 0,
    character: String? = null,
    job: String? = null,
) =
    execute(
        "INSERT INTO credit(id, item_id, person_id, kind, character, job, position) " +
            "VALUES (?, ?, ?, ?, ?, ?, ?)",
        idBytes(id),
        idBytes(item),
        idBytes(person),
        kind,
        character,
        job,
        position,
    )

fun SQLiteConnection.allow(item: Int, profile: Int) =
    execute(
        "INSERT INTO account_allow(account_id, item_id) VALUES (?, ?)",
        idBytes(profile),
        idBytes(item),
    )

/** Local metadata first, then TMDB's. */
fun SQLiteConnection.preferLocal() =
    execute("UPDATE server_info SET metadata_source = 'local', metadata_mode = 'preferred'")

fun SQLiteConnection.edition(id: Int, of: Int, tag: String? = null) =
    execute("INSERT INTO edition(id, item_id, tag) VALUES (?, ?, ?)", idBytes(id), idBytes(of), tag)

fun SQLiteConnection.file(id: Int, edition: Int, missing: Boolean = false) {
    execute(
        "INSERT INTO media_file(id, size_bytes, missing_at) VALUES (?, 1000, ?)",
        idBytes(id),
        if (missing) 1 else null,
    )
    execute(
        "INSERT INTO edition_file(edition_id, media_file_id) VALUES (?, ?)",
        idBytes(edition),
        idBytes(id),
    )
}

fun SQLiteConnection.library(id: Int, kind: String) =
    execute(
        "INSERT INTO library(id, name, kind) VALUES (?, ?, ?)",
        idBytes(id),
        kind.replaceFirstChar { it.uppercase() },
        kind,
    )

/** An occasion washed with the server's defaults, holding [members] by hand. */
fun SQLiteConnection.occasion(
    id: ByteArray,
    name: String,
    holiday: String? = null,
    month: Int? = null,
    day: Int? = null,
    before: Int,
    after: Int,
    members: List<ByteArray> = emptyList(),
    phrases: List<String> = emptyList(),
    colors: List<String>? = null,
) {
    execute(
        "INSERT INTO occasion(id, name, holiday, month, day, days_before, days_after, color1, color2, " +
            "color3, created_at, modified_at, wash_strength, wash_brightness, wash_sharpness, wash_reach) " +
            "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, 0, 200, 15, 0, 100)",
        id,
        name,
        holiday,
        month,
        day,
        before,
        after,
        colors?.get(0),
        colors?.get(1),
        colors?.get(2),
    )
    for (member in members) execute(
        "INSERT INTO occasion_item(occasion_id, item_id) VALUES (?, ?)",
        id,
        member,
    )
    for (phrase in phrases) execute(
        "INSERT INTO occasion_phrase(occasion_id, phrase) VALUES (?, ?)",
        id,
        phrase,
    )
}

fun SQLiteConnection.holiday(key: String, vararg days: String) {
    for (day in days) execute("INSERT INTO holiday_date(key, day) VALUES (?, ?)", key, day)
}
