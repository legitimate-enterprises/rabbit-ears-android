package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import kotlinx.coroutines.awaitCancellation
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** A replica of sync schema 1 with a queue that never flushes on its own, and a fake server. */
class SyncedReplica private constructor(val fixture: ReplicaFixture, val replica: Replica) {
    val server = FakeServer()
    val queue = ActionQueue(replica, server.api(), debounce = { awaitCancellation() })

    fun playlists(profile: Int = 1, adult: Boolean = true) =
        PlaylistsModel(server.api(), replica, queue, uid(profile), adult)

    /** Each queued action as `operationId METHOD path`, oldest first. */
    suspend fun queued(): List<String> = replica.read { db ->
        db.rows(
            "SELECT operation_id || ' ' || method || ' ' || path FROM queue.action ORDER BY seq",
        ) {
            it.getText(0)
        }
    }

    /** The last queued action's body as JSON. */
    suspend fun lastBody(): JsonObject? =
        replica
            .read { db ->
                db.rows("SELECT body FROM queue.action ORDER BY seq DESC LIMIT 1") {
                    if (it.isNull(0)) null else it.getBlob(0)
                }
            }
            .firstOrNull()
            ?.let { ActionQueue.body(it).jsonObject }

    /** The last queued action's touched rows as `table k1 k2`, each key part as stored. */
    suspend fun lastTouched(): List<String> = replica.read { db ->
        db.rows(
            "SELECT table_name, key1, key2 FROM queue.action_touch " +
                "WHERE action = (SELECT MAX(seq) FROM queue.action) ORDER BY rowid",
        ) {
            listOfNotNull(it.getText(0), it.value(1)?.toString(), it.value(2)?.toString())
                .joinToString(" ")
        }
    }

    suspend fun <T> read(sql: String, row: (androidx.sqlite.SQLiteStatement) -> T): List<T> =
        replica.read {
            it.rows(sql, row = row)
        }

    suspend fun remove() = fixture.remove()

    companion object {
        /** With [sample], over the server's seeded test fixture. */
        suspend fun open(sample: Boolean = false, rows: (SQLiteConnection) -> Unit = {}) =
            ReplicaFixture().let { SyncedReplica(it, it.v1(sample, rows)) }
    }
}

/*
 * Playlist and collection rows of sync schema 1. Instants are Unix ms; a row the owner made carries
 * the owner in created_by and modified_by.
 */

fun SQLiteConnection.playlist(
    id: Int,
    name: String,
    owner: Int = 1,
    kind: String = "movies",
    played: Long? = null,
    station: Boolean = false,
) =
    execute(
        "INSERT INTO playlist(id, account_id, name, kind, last_played_at, created_at, modified_at, " +
            "created_by, modified_by, station_owned) VALUES (?1, ?2, ?3, ?4, ?5, 1000, 2000, ?2, ?2, ?6)",
        idBytes(id),
        idBytes(owner),
        name,
        kind,
        played,
        station,
    )

fun SQLiteConnection.entry(
    id: Int,
    playlist: Int,
    item: Int? = null,
    collection: Int? = null,
    rank: String,
    edition: Int? = null,
) =
    execute(
        "INSERT INTO playlist_entry(id, playlist_id, item_id, collection_id, rank, added_at, " +
            "edition_id, created_at, modified_at) VALUES (?, ?, ?, ?, ?, 3000, ?, 3000, 4000)",
        idBytes(id),
        idBytes(playlist),
        item?.let(::idBytes),
        collection?.let(::idBytes),
        rank,
        edition?.let(::idBytes),
    )

fun SQLiteConnection.share(playlist: Int, account: Int, access: String) =
    execute(
        "INSERT INTO playlist_share(playlist_id, account_id, access, created_at) VALUES (?, ?, ?, 0)",
        idBytes(playlist),
        idBytes(account),
        access,
    )

fun SQLiteConnection.householdShare(playlist: Int, household: Int, access: String) =
    execute(
        "INSERT INTO playlist_household_share(playlist_id, household_id, access, created_at) " +
            "VALUES (?, ?, ?, 0)",
        idBytes(playlist),
        idBytes(household),
        access,
    )

/** How another profile shows to those it shares with. */
fun SQLiteConnection.card(id: Int, name: String, household: Int = 8) =
    execute(
        "INSERT INTO account_card(id, name, kind, household_id) VALUES (?, ?, 'adult', ?)",
        idBytes(id),
        name,
        idBytes(household),
    )

/** A TMDB collection's tmdb_id is 100 times the n of its uid(n) id. */
fun SQLiteConnection.collection(
    id: Int,
    name: String,
    source: String = "custom",
    household: Int? = 7,
) =
    execute(
        "INSERT INTO collection(id, source, household_id, tmdb_id, name, overview, created_at, " +
            "modified_at) VALUES (?, ?, ?, ?, ?, ?, 1000, 2000)",
        idBytes(id),
        source,
        household?.takeIf { source == "custom" }?.let(::idBytes),
        if (source == "tmdb") id * 100L else null,
        name,
        if (source == "tmdb") "Three of them." else null,
    )

fun SQLiteConnection.collect(item: Int, collection: Int, position: Int? = null) =
    execute(
        "INSERT INTO collection_movie(collection_id, item_id, position) VALUES (?, ?, ?)",
        idBytes(collection),
        idBytes(item),
        position,
    )

/**
 * An edition of the item with one file of [ms], tagged when [tag] is given; the file has its id.
 */
fun SQLiteConnection.edition(id: Int, of: Int, ms: Long, tag: String? = null) {
    execute("INSERT INTO edition(id, item_id, tag) VALUES (?, ?, ?)", idBytes(id), idBytes(of), tag)
    execute(
        "INSERT INTO media_file(id, size_bytes, container, duration_ms, bitrate) " +
            "VALUES (?, 1000, 'mkv', ?, 0)",
        idBytes(id),
        ms,
    )
    execute(
        "INSERT INTO edition_file(edition_id, media_file_id) VALUES (?, ?)",
        idBytes(id),
        idBytes(id),
    )
}

fun SQLiteConnection.library(id: Int, kind: String) =
    execute("INSERT INTO library(id, name, kind) VALUES (?, ?, ?)", idBytes(id), kind, kind)

fun SQLiteConnection.music(
    id: Int,
    kind: String,
    title: String,
    parent: Int? = null,
    library: Int = 2,
) =
    execute(
        "INSERT INTO item(id, library_id, parent_id, kind, parsed_title, added_at, explicit) " +
            "VALUES (?, ?, ?, ?, ?, 0, 0)",
        idBytes(id),
        idBytes(library),
        parent?.let(::idBytes),
        kind,
        title,
    )

fun SQLiteConnection.station(id: Int, owner: Int, playlist: Int) =
    execute(
        "INSERT INTO station(id, account_id, playlist_id, name) VALUES (?, ?, ?, 'Channel')",
        idBytes(id),
        idBytes(owner),
        idBytes(playlist),
    )

fun SQLiteConnection.cover(id: Int, playlist: Int, item: Int? = null) =
    execute(
        "INSERT INTO cover(id, playlist_id, item_id, backdrop, created_at) VALUES (?, ?, ?, 0, 0)",
        idBytes(id),
        idBytes(playlist),
        item?.let(::idBytes),
    )
