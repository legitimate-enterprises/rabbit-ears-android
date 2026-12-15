package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import enterprises.legitimate.rabbitears.BuildConfig
import enterprises.legitimate.rabbitears.api.infrastructure.Serializer
import enterprises.legitimate.rabbitears.api.models.SyncAction
import enterprises.legitimate.rabbitears.api.models.SyncActionBatch
import enterprises.legitimate.rabbitears.api.models.SyncActionResult
import enterprises.legitimate.rabbitears.api.models.SyncTouched
import java.io.IOException
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import okio.Buffer

/**
 * Writes this device makes while it may be offline: each changes the replica at once and is queued
 * as the generated call that makes it on the server, sent later through replaySyncActions. A
 * rejected action is not undone here; the server marks the rows it touched, and catch-up brings
 * them back.
 *
 * [notice] hears each rejection; [afterFlush] runs after a flush that removed actions, to start a
 * catch-up. [debounce] is the wait between an action and the flush it schedules.
 */
class ActionQueue(
    private val replica: Replica,
    private val api: Api,
    private val notice: (operationId: String, code: String?) -> Unit = { _, _ -> },
    private val afterFlush: () -> Unit = {},
    private val debounce: suspend () -> Unit = { delay(1_000) },
    private val now: () -> Instant = Instant::now,
) {
    sealed interface Flush {
        /**
         * Every action sent was answered and no change is queued; an error report may wait for the
         * next flush.
         */
        data object Done : Flush

        /** Changes remain, to send again on reconnect. */
        data object Offline : Flush

        /** The server replays no batch from this build; the queue is kept for a newer one. */
        data object Unsupported : Flush

        /** The server refused the device itself; the queue is kept. */
        data class Refused(val error: ApiError) : Flush
    }

    sealed class Failure(message: String) : Exception(message) {
        /** A call or touched keys replaySyncActions would refuse. */
        class Unsendable(what: String) : Failure("Cannot replay $what.")
    }

    /** Drains and debounced flushes outlive the call that started them. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pending: Job? = null
    private var draining: Deferred<Flush>? = null

    /** Counts flushes asked, so one asked while a drain runs gets a pass that starts after it. */
    private var asked = 0

    /** Whether the drain running removed an action; only one drain runs at a time. */
    private var removed = false
    @Volatile private var unsupported = false

    /**
     * Records the one call [call] makes on the client it is given, then in one write runs [apply]
     * and queues the call as [operationId], acting as [profileId], with [touched], the replica rows
     * [apply] writes or deletes, by primary key. Both get the action's instant, to the millisecond,
     * which an operation ordering writes by time also takes in its body or query. When [apply]
     * throws nothing is queued. An action touching more than [TOUCHED_LIMIT] rows cannot be queued:
     * it is made on the server at once, after what is queued, and [apply] is not run; a catch-up
     * brings the rows it wrote. While the queue cannot be sent it throws [AppError.Unreachable] and
     * nothing is made. [replacing] first drops the queued actions of the same operation and path,
     * which this one supersedes; one already in flight is answered as before.
     */
    suspend fun act(
        operationId: String,
        profileId: String,
        touched: List<SyncTouched>,
        call: Api.(at: OffsetDateTime) -> Unit,
        apply: (db: SQLiteConnection, atMs: Long) -> Unit,
        replacing: Boolean = false,
    ) {
        val ms = now().toEpochMilli()
        val at = OffsetDateTime.ofInstant(Instant.ofEpochMilli(ms), ZoneOffset.UTC)
        val recorded = record { call(this, at) }
        if (touched.any { it.key.size !in 1..3 }) throw Failure.Unsendable("touched keys")
        if (touched.size > TOUCHED_LIMIT) {
            if (flush() != Flush.Done) throw AppError.Unreachable
            api.call { call(this, at) }
            afterFlush()
            return
        }
        val profile = Uid.bytes(profileId) ?: throw Failure.Unsendable("profile $profileId")
        val keys = touched.map { row ->
            listOf(row.table) + row.key.map(::part) + listOf(null, null)
        }
        val rows =
            touched.groupBy({ it.table }, { row -> row.key.map(::part) }).mapValues {
                it.value.toSet()
            }
        val uuid = UUID.randomUUID().toString()
        replica.write { db ->
            apply(db, ms)
            if (replacing) {
                val same = "operation_id = ? AND path = ?"
                db.execute(
                    "DELETE FROM queue.action_touch WHERE action IN " +
                        "(SELECT seq FROM queue.action WHERE $same)",
                    operationId,
                    recorded.path,
                )
                db.execute("DELETE FROM queue.action WHERE $same", operationId, recorded.path)
            }
            db.execute(
                "INSERT INTO queue.action(uuid, operation_id, method, path, body, profile_id, at) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?)",
                uuid,
                operationId,
                recorded.method,
                recorded.path,
                recorded.body,
                profile,
                ms,
            )
            val seq = db.rows("SELECT last_insert_rowid()") { it.getLong(0) }.single()
            db.prepare(
                    "INSERT INTO queue.action_touch(action, table_name, key1, key2, key3) " +
                        "VALUES (?, ?, ?, ?, ?)",
                )
                .use { statement ->
                    for (key in keys) {
                        statement.reset()
                        statement.clearBindings()
                        statement.bindAll(listOf(seq) + key.take(4))
                        while (statement.step()) {}
                    }
                }
            db.execute(
                "CREATE TABLE IF NOT EXISTS main.${Replica.APPLIED_TABLE} (seq INTEGER NOT NULL)",
            )
            db.execute("DELETE FROM main.${Replica.APPLIED_TABLE}")
            db.execute("INSERT INTO main.${Replica.APPLIED_TABLE} VALUES (?)", seq)
            Replica.Written(Unit, Replica.Changed.Rows(rows))
        }
        schedule()
    }

    /**
     * Sends the queue in order until it is empty or a batch goes unanswered. A flush asked while
     * one runs joins it, and that one goes on to send what was queued before the second was asked.
     */
    suspend fun flush(): Flush {
        val task =
            synchronized(this) {
                asked++
                draining ?: scope.async { drain() }.also { draining = it }
            }
        return task.await()
    }

    /**
     * Ends every drain and scheduled flush for good, at once; the job ends once a request in flight
     * is answered, its answer unrecorded.
     */
    fun stop(): Job = scope.coroutineContext.job.also { it.cancel() }

    /** The first action of a burst starts the wait; the rest ride on it. */
    private fun schedule() =
        synchronized(this) {
            if (pending != null) return
            pending = scope.launch {
                debounce()
                synchronized(this@ActionQueue) { pending = null }
                flush()
            }
        }

    private suspend fun drain(): Flush {
        var served = 0
        var outcome: Flush = Flush.Done
        removed = false
        while (true) {
            while (outcome == Flush.Done) {
                val target = synchronized(this) { asked }
                if (served == target) break
                served = target
                outcome = sendAll()
            }
            if (
                (outcome == Flush.Offline || outcome == Flush.Unsupported) &&
                    runCatching { replica.read { it.rows(CHANGES_QUEUED) { s -> s.getLong(0) } } }
                        .getOrNull() == listOf(0L)
            )
                outcome = Flush.Done
            // A flush asked during the check above is served before this drain ends.
            val more =
                synchronized(this) {
                    (outcome == Flush.Done && served != asked).also { if (!it) draining = null }
                }
            if (!more) break
        }
        if (removed) afterFlush()
        return outcome
    }

    /**
     * A batch refused whole, as invalid or as too large, is sent again one action at a time, so
     * only an action refused alone is dropped and none blocks the queue for ever.
     */
    private suspend fun sendAll(): Flush {
        var limit = BATCH_LIMIT
        while (!unsupported) {
            try {
                var batch = replica.read { batch(it, limit) }
                while (batch.size > 1 && oversized(batch)) batch = batch.dropLast(batch.size / 2)
                val first = batch.firstOrNull() ?: return Flush.Done
                val results =
                    try {
                        api.call {
                                sync.replaySyncActions(
                                    SyncActionBatch(BuildConfig.API_VERSION, batch),
                                )
                            }
                            .results
                    } catch (e: Exception) {
                        val error = ApiError.from(e)
                        if (error == null || error.status !in setOf(400, 413)) throw e
                        if (batch.size > 1) {
                            limit = 1
                            continue
                        }
                        remove(listOf(first.seq))
                        removed = true
                        tell(first.operationId, error.code)
                        continue
                    }
                if (results.any { it.code == "unsupported_version" }) {
                    unsupported = true
                    break
                }
                // Ids are UUIDs, which the server answers in their canonical lowercase form.
                val sent = batch.associateBy { it.id.lowercase() }
                val answered = results.mapNotNull { result ->
                    sent[result.id.lowercase()]?.let { it to result }
                }
                remove(answered.map { it.first.seq })
                removed = removed || answered.isNotEmpty()
                for ((action, result) in answered) {
                    if (result.result == SyncActionResult.Result.rejected)
                        tell(action.operationId, result.code)
                }
                if (stopped(batch, answered.size)) return Flush.Offline
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val refusal = ApiError.from(e)
                if (refusal?.code == "unauthorized") return Flush.Refused(refusal)
                return Flush.Offline
            }
        }
        return Flush.Unsupported
    }

    /** Whether the batch's request body, as the client encodes it, is over [BODY_LIMIT]. */
    private fun oversized(batch: List<SyncAction>): Boolean =
        Serializer.kotlinxSerializationJson
            .encodeToString(
                SyncActionBatch.serializer(),
                SyncActionBatch(BuildConfig.API_VERSION, batch),
            )
            .toByteArray()
            .size > BODY_LIMIT

    /**
     * Whether the server stopped the batch, at its first failure, short of an action of it: the
     * rest go again later. A report it stopped at is dropped instead, so no change waits behind it.
     */
    private suspend fun stopped(batch: List<SyncAction>, answered: Int): Boolean {
        if (answered >= batch.size) return false
        if (batch[answered].operationId != REPORT_OPERATION) return true
        remove(listOf(batch[answered].seq))
        return false
    }

    /**
     * A rejection goes to [notice] unless it is an error report's, which is dropped unheard, or a
     * create's the server had made already.
     */
    private fun tell(operationId: String, code: String?) {
        if (operationId == REPORT_OPERATION || madeBefore(operationId, code)) return
        notice(operationId, code)
    }

    private suspend fun remove(seqs: List<Long>) {
        if (seqs.isEmpty()) return
        val list = seqs.joinToString(", ") { "?" }
        replica.write { db ->
            db.execute(
                "DELETE FROM queue.action_touch WHERE action IN ($list)",
                *seqs.toTypedArray(),
            )
            db.execute("DELETE FROM queue.action WHERE seq IN ($list)", *seqs.toTypedArray())
            Replica.Written(Unit, Replica.Changed.NONE)
        }
    }

    private fun record(call: Api.() -> Unit): ActionRecorder.Recorded {
        try {
            call(recorder)
        } catch (recorded: ActionRecorder.Recorded) {
            if (SyncAction.Method.entries.none { it.value == recorded.method })
                throw Failure.Unsendable(recorded.method)
            return recorded
        }
        throw Failure.Unsendable("no call made")
    }

    companion object {
        /** SyncActionBatch's maxItems. */
        const val BATCH_LIMIT = 100

        /** SyncAction's touched maxItems; ActionRecorderTest holds it to openapi.yaml. */
        const val TOUCHED_LIMIT = 5000

        /**
         * The maxItems of WatchStateBatchInput.itemIds, AudienceBatchInput.itemIds and
         * PlaylistEntriesInput.entries; ActionRecorderTest holds it to openapi.yaml.
         */
        const val ITEMS_LIMIT = 2000

        /** The largest request body replaySyncActions takes, an `x-upload` operation's. */
        const val BODY_LIMIT = 16 shl 20

        /**
         * Counts the queued changes, which every action but an error report is: a report writes no
         * row.
         */
        const val CHANGES_QUEUED =
            "SELECT count(*) FROM queue.action WHERE operation_id <> 'reportClientErrors'"

        private const val REPORT_OPERATION = "reportClientErrors"

        /** The real client's encoding with a transport that sends nothing. */
        private val recorder =
            Api(
                ServerEndpoint("http://localhost"),
                null,
                OkHttpClient.Builder().addInterceptor(ActionRecorder).build(),
            )

        /**
         * A create under a client id answered `conflict` met its own row: the server made it, lost
         * the answer and was sent it again. Its rows come by sync.
         */
        private fun madeBefore(operationId: String, code: String?): Boolean =
            code == "conflict" &&
                operationId in
                    setOf(
                        "createPlaylist",
                        "addPlaylistEntry",
                        "addPlaylistEntries",
                        "createCollection",
                        "createStation",
                    )

        /** A touched key part as the queue keeps it: an id or text as text, an integer as one. */
        private fun part(value: JsonElement): Any {
            val scalar = value as? JsonPrimitive ?: throw Failure.Unsendable("a key part $value")
            if (scalar.isString) return scalar.content
            return scalar.longOrNull ?: throw Failure.Unsendable("a key part $value")
        }

        private fun batch(db: SQLiteConnection, limit: Int): List<SyncAction> {
            class Row(
                val seq: Long,
                val uuid: String,
                val operation: String,
                val method: String,
                val path: String,
                val body: ByteArray?,
                val profile: ByteArray,
                val at: Long,
            )
            val rows =
                db.rows(
                    "SELECT seq, uuid, operation_id, method, path, body, profile_id, at " +
                        "FROM queue.action ORDER BY seq LIMIT ?",
                    limit,
                ) {
                    Row(
                        it.getLong(0),
                        it.getText(1),
                        it.getText(2),
                        it.getText(3),
                        it.getText(4),
                        if (it.isNull(5)) null else it.getBlob(5),
                        it.getBlob(6),
                        it.getLong(7),
                    )
                }
            if (rows.isEmpty()) return emptyList()
            val touched = mutableMapOf<Long, MutableList<SyncTouched>>()
            db.rows(
                "SELECT action, table_name, key1, key2, key3 FROM queue.action_touch " +
                    "WHERE action IN (${rows.joinToString(", ") { "?" }}) ORDER BY rowid",
                *rows.map { it.seq }.toTypedArray(),
            ) { s ->
                val table = s.getText(1)
                val key =
                    (2..4).mapNotNull { i ->
                        when (val part = s.value(i)) {
                            null -> null
                            is String -> JsonPrimitive(part)
                            is Long -> JsonPrimitive(part)
                            else -> throw Failure.Unsendable("a key part of $table")
                        }
                    }
                touched.getOrPut(s.getLong(0)) { mutableListOf() } += SyncTouched(table, key)
            }
            return rows.map { row ->
                val method =
                    SyncAction.Method.entries.firstOrNull { it.value == row.method }
                        ?: throw Failure.Unsendable(row.method)
                SyncAction(
                    id = row.uuid,
                    seq = row.seq,
                    operationId = row.operation,
                    method = method,
                    path = row.path,
                    actingProfileId = Uid.text(row.profile),
                    at = OffsetDateTime.ofInstant(Instant.ofEpochMilli(row.at), ZoneOffset.UTC),
                    touched = touched[row.seq].orEmpty(),
                    body = row.body?.let(::body),
                )
            }
        }

        /** The stored JSON as recorded, parsed once into the batch it is sent in. */
        fun body(data: ByteArray): JsonElement =
            Serializer.kotlinxSerializationJson.parseToJsonElement(data.decodeToString())
    }
}

/**
 * Keeps the request a generated call makes and fails the call with it, so nothing is sent. The path
 * is relative to the API's base, query included.
 */
internal object ActionRecorder : Interceptor {
    class Recorded(val method: String, val path: String, val body: ByteArray?) :
        IOException("A recorded call is not sent.")

    /** A longer body fails the call. */
    const val LIMIT = 1L shl 20

    private val base = ServerEndpoint("http://localhost").api.toHttpUrl().encodedPath

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (OpenEnums.carries(request)) throw OpenEnums.Unsent()
        val body =
            request.body
                ?.let {
                    if (it.contentLength() > LIMIT) throw IOException("A body over $LIMIT bytes.")
                    Buffer().also(it::writeTo).readByteArray()
                }
                ?.takeIf { it.isNotEmpty() }
        val url = request.url
        val path = url.encodedPath.removePrefix(base) + (url.encodedQuery?.let { "?$it" } ?: "")
        throw Recorded(request.method, path, body)
    }
}

/** A replica row by its id key parts, in primary-key order. */
internal fun touchedRow(table: String, vararg key: String) =
    SyncTouched(table, key.map { JsonPrimitive(it) })

/** A row keyed by an id and an integer, as station_day's (station_id, weekday). */
internal fun touchedRow(table: String, id: String, part: Long) =
    SyncTouched(table, listOf(JsonPrimitive(id), JsonPrimitive(part)))
