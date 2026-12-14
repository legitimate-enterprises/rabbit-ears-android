package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.infrastructure.Serializer
import enterprises.legitimate.rabbitears.api.models.SyncActionBatch
import enterprises.legitimate.rabbitears.api.models.WatchStateInput
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Before

/**
 * A queue on a temp replica whose server answers /sync/actions as [replay] does, a debounce that
 * ends only when [gate] opens, and a fixed clock.
 */
abstract class ActionQueueCase {
    val fixture = ReplicaFixture()

    /** A request sent while set fails before the server sees it, as offline. */
    @Volatile var offline = false
    val server =
        FakeServer(
            OkHttpClient.Builder()
                .addInterceptor { chain ->
                    if (offline) throw IOException("offline")
                    chain.proceed(chain.request())
                }
                .build(),
        )

    /** Each element ends one debounce. */
    val gate = Channel<Unit>(Channel.UNLIMITED)
    val notices: MutableList<String> = Collections.synchronizedList(mutableListOf())
    val kicks = AtomicInteger()

    /** Answers each batch sent to /sync/actions. */
    @Volatile var replay: (SyncActionBatch) -> Pair<Int, String> = { answer(it) }

    /** Runs on the sender's thread once a batch is seen and before it is answered. */
    @Volatile var hold: () -> Unit = {}

    @Before
    fun answerReplays() {
        server.respond = { request ->
            if (request.url.encodedPath.endsWith("/sync/actions")) {
                hold()
                replay(decode(Buffer().also { request.body!!.writeTo(it) }.readUtf8()))
            } else null
        }
    }

    @After
    fun removeFixture() = runBlocking {
        gate.close()
        fixture.remove()
    }

    suspend fun replica(): Replica {
        val replica = fixture.open()
        if (replica.isEmpty) replica.adopt(fixture.snapshot(version = 5))
        return replica
    }

    fun queue(replica: Replica) =
        ActionQueue(
            replica,
            server.api("tok-1"),
            notice = { operation, code -> notices += "$operation ${code ?: "-"}" },
            afterFlush = { kicks.incrementAndGet() },
            debounce = { gate.receiveCatching() },
            now = { NOW },
        )

    fun batches(): List<SyncActionBatch> =
        server.called("POST /sync/actions").map { decode(it.body) }

    /** The path of each request sent, in order. */
    fun paths(): List<String> = synchronized(server.calls) { server.calls.map { it.route } }

    suspend fun queued(replica: Replica): List<String> = replica.read { db ->
        db.rows("SELECT uuid FROM queue.action ORDER BY seq") { it.getText(0) }
    }

    /** A watched mark for profile uid(1) on [item], with its row in the replica. */
    suspend fun watch(queue: ActionQueue, item: String) =
        queue.act(
            "putWatchState",
            uid(1),
            listOf(touchedRow("watch_state", uid(1), item)),
            call = { at ->
                profiles.putWatchState(
                    profileId = uid(1),
                    itemId = item,
                    watchStateInput = WatchStateInput(true, at = at),
                )
            },
            apply = { db, _ ->
                db.execute("INSERT INTO watch_state VALUES (?, ?, 0)", idBytes(1), Uid.bytes(item))
            },
        )

    suspend fun until(condition: suspend () -> Boolean) {
        repeat(200) {
            if (condition()) return
            delay(10)
        }
    }

    /** The actions of the last batch sent, as JSON. */
    fun sent(): List<JsonObject> =
        server
            .called("POST /sync/actions")
            .lastOrNull()
            ?.let {
                kotlinx.serialization.json.Json.parseToJsonElement(it.body)
                    .jsonObject
                    .getValue("actions")
                    .jsonArray
            }
            .orEmpty()
            .map { it.jsonObject }

    /** The first action's body in the last batch sent. */
    fun firstBody(): JsonObject? = sent().firstOrNull()?.get("body")?.jsonObject

    companion object {
        /** A time with milliseconds. */
        val NOW: Instant = Instant.ofEpochMilli(1_800_000_000_123)

        fun decode(text: String): SyncActionBatch =
            Serializer.kotlinxSerializationJson.decodeFromString(SyncActionBatch.serializer(), text)

        /**
         * Accepts every action of the batch, but rejects those [rejecting] names with its code and
         * answers only the first [answered]. As the server's request validation does, it rejects a
         * body whose itemIds or entries are over the spec's maxItems for them.
         */
        fun answer(
            batch: SyncActionBatch,
            answered: Int = Int.MAX_VALUE,
            rejecting: Map<String, String> = emptyMap(),
        ): Pair<Int, String> {
            val results =
                batch.actions.take(answered).map { action ->
                    // The server answers each id in a UUID's canonical, lowercase form.
                    val id = action.id.lowercase()
                    val fields = action.body as? JsonObject
                    val oversized =
                        listOf("itemIds", "entries").any {
                            (fields?.get(it)?.jsonArray?.size ?: 0) > ActionQueue.ITEMS_LIMIT
                        }
                    (if (oversized) "bad_request" else rejecting[action.operationId])?.let {
                        """{"id":"$id","result":"rejected","code":"$it"}"""
                    } ?: """{"id":"$id","result":"accepted"}"""
                }
            return 200 to """{"results":[${results.joinToString(",")}]}"""
        }
    }
}

/** The server's spec at the version this build is generated from. */
object Spec {
    /** The repository's root, which holds the spec. */
    val root: File by lazy {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null && !File(dir, "openapi.yaml").exists()) dir = dir.parentFile
        dir!!
    }

    val text: String by lazy { File(root, "openapi.yaml").readText() }

    data class Route(val method: String, val path: String, val replayable: Boolean)

    /** Each operation's route, by its operationId. */
    val routes: Map<String, Route> by lazy {
        val found = mutableMapOf<String, Route>()
        var path = ""
        var method = ""
        var operation: String? = null
        var replayable = false
        fun end() {
            operation?.let { found[it] = Route(method, path, replayable) }
            operation = null
            replayable = false
        }
        for (line in text.lines()) {
            if (line.startsWith("components:")) break
            Regex("^  (/\\S*):$").find(line)?.let {
                end()
                path = it.groupValues[1]
            }
            Regex("^    (get|put|post|delete|patch):$").find(line)?.let {
                end()
                method = it.groupValues[1].uppercase()
            }
            Regex("^      operationId: (\\w+)$").find(line)?.let { operation = it.groupValues[1] }
            if (line == "      x-replayable: true") replayable = true
        }
        end()
        found
    }

    /** The maxItems of [field] of the schema [name]. */
    fun maxItems(name: String, field: String): Int {
        val schema = text.indexOf("\n    $name:\n")
        val array = text.indexOf("\n        $field:\n", schema)
        check(schema >= 0 && array >= 0) { "$name.$field" }
        return Regex("\n          maxItems: (\\d+)\n").find(text, array)!!.groupValues[1].toInt()
    }
}
