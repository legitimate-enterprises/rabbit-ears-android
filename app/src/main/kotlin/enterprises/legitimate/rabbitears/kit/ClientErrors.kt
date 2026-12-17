package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.infrastructure.Serializer
import enterprises.legitimate.rabbitears.api.models.ClientError
import enterprises.legitimate.rabbitears.api.models.ClientErrorBatch
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

/**
 * Errors worth the server admin's attention, queued in [file] for the signed-in device and sent as
 * written, once, to the server's Logs, which scrubs, cuts and names them. A report reaches the file
 * off the caller's thread; an uncaught one, a batch about to go and a clear reach it before they
 * return, so a crash is on disk and nothing is sent twice or outlives the sign-in. [shared] is the
 * one the app reports to, set at launch.
 */
class ClientErrors(
    private val file: File,
    private val appVersion: String,
    private val osVersion: String,
    /** Whether a device is signed in; before sign-in nothing is taken. */
    private val signedIn: () -> Boolean,
    private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
) {
    @Serializable private data class Queue(val entries: List<ClientError> = emptyList())

    @Volatile private var queue = read()

    private var sending = false

    /**
     * Held while [file] is written, apart from the queue's own lock, so no caller waits on disk.
     */
    private val disk = Any()

    val entries: List<ClientError>
        get() = queue.entries

    /** The last [RECENT] errors taken since launch, newest last, kept in memory only. */
    @Volatile
    var recent: List<ClientError> = emptyList()
        private set

    /** Takes one error as written, the server's minimum length aside. */
    @Synchronized
    fun report(context: String, message: String, detail: String? = null) {
        if (!signedIn()) return
        val entry =
            ClientError(
                at = OffsetDateTime.ofInstant(Instant.ofEpochMilli(now()), ZoneOffset.UTC),
                message = message.ifEmpty { "Unknown error" },
                context = context.ifEmpty { "app" },
                detail = detail?.ifEmpty { null },
            )
        queue = Queue((queue.entries + entry).takeLast(LIMIT))
        recent = (recent + entry).takeLast(RECENT)
        scope.launch(Dispatchers.IO) { save() }
    }

    fun report(error: Throwable, context: String = where(error)) =
        report(context, describe(error), error.stackTraceToString())

    /**
     * Sends [text] as a Troubleshooting report at once, past the queue, so the caller learns what
     * the server answers, its rate limit's included.
     */
    suspend fun sendReport(api: Api, text: String) {
        val entry =
            ClientError(
                at = OffsetDateTime.ofInstant(Instant.ofEpochMilli(now()), ZoneOffset.UTC),
                message = Troubleshooting.MESSAGE,
                context = Troubleshooting.CONTEXT,
                detail = bounded(text, Troubleshooting.DETAIL_LIMIT),
                level = ClientError.Level.troubleshooting,
            )
        api.call {
            system.reportClientErrors(ClientErrorBatch(appVersion, osVersion, listOf(entry)))
        }
    }

    /** Sends what is queued on [scope], so the caller never waits on it. */
    fun send(api: Api) {
        if (api.token == null || queue.entries.isEmpty()) return
        synchronized(this) {
            if (sending) return
            sending = true
        }
        scope.launch {
            try {
                flush(api)
            } finally {
                synchronized(this@ClientErrors) { sending = false }
            }
        }
    }

    /**
     * Sends the queue oldest first, [BATCH] at a time. Each batch leaves the queue before it goes,
     * so none is sent twice, whatever the server answers or if the process dies meanwhile.
     */
    suspend fun flush(api: Api) {
        while (true) {
            val batch =
                take().ifEmpty {
                    return
                }
            try {
                withContext(Dispatchers.IO) {
                    save()
                    api.system.reportClientErrors(ClientErrorBatch(appVersion, osVersion, batch))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {}
        }
    }

    /** Forgets everything, as the signed-in device goes. */
    fun clear() {
        synchronized(this) {
            queue = Queue()
            recent = emptyList()
        }
        save()
    }

    /**
     * Queues what nothing caught, then hands it to the handler already set, so the crash proceeds;
     * it is sent once a later launch reaches the server.
     */
    fun install() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                report(error, "uncaught")
                save()
            }
            previous?.uncaughtException(thread, error)
        }
    }

    @Synchronized
    private fun take(): List<ClientError> =
        queue.entries.take(BATCH).also { queue = Queue(queue.entries.drop(it.size)) }

    private fun read(): Queue = runCatching {
        json.decodeFromString(Queue.serializer(), file.readText())
    }
        .getOrDefault(Queue())

    /** Writes the queue as it is now; one that fails leaves the last whole file. */
    private fun save() =
        synchronized(disk) {
            runCatching {
                file.parentFile?.mkdirs()
                val tmp = File(file.path + ".tmp")
                tmp.writeText(json.encodeToString(Queue.serializer(), queue))
                tmp.renameTo(file)
            }
        }

    companion object {
        @Volatile var shared: ClientErrors? = null

        /** The most entries the server takes in one batch. */
        const val BATCH = 25

        /** The most entries the server stores from one device in an hour; it refuses more. */
        const val LIMIT = 100

        /** How many of the errors this device took Troubleshooting lists. */
        const val RECENT = 10

        private val json = Serializer.kotlinxSerializationJson

        private const val GENERATED = "enterprises.legitimate.rabbitears.api.apis."
        private const val APP = "enterprises.legitimate.rabbitears."
        private const val API = "enterprises.legitimate.rabbitears.api."

        /** Codes the app answers with words or a flow of its own, so they are never reported. */
        private val EXPECTED =
            setOf(
                "unauthorized",
                "device_locked",
                "pin_required",
                "pin_locked",
                "too_many_requests",
            )

        /** A random UUIDv7 whose timestamp is [ms]. */
        fun uuid7(ms: Long, random: Random = Random.Default): String {
            val high = (ms shl 16) or 0x7000L or (random.nextLong() and 0xFFFL)
            val low = (random.nextLong() and 0x3FFFFFFFFFFFFFFFL) or Long.MIN_VALUE
            return UUID(high, low).toString()
        }

        /** The first [max] code points of [text], as the server counts lengths. */
        fun bounded(text: String, max: Int): String =
            if (text.codePointCount(0, text.length) <= max) text
            else text.substring(0, text.offsetByCodePoints(0, max))

        /**
         * Whether the shown [error] is worth reporting: an internal error, or a 4xx the app has no
         * flow for, other than a 400 naming its fields. Not a network failure, a cancellation, a
         * 5xx, which the server logs itself, or an error already put in the app's own words.
         */
        fun unexpected(error: Throwable): Boolean {
            if (error is AppError || error is IOException || error is CancellationException)
                return false
            val api = ApiError.from(error) ?: return true
            return api.status in 400..499 &&
                api.status != 401 &&
                api.code !in EXPECTED &&
                !(api.status == 400 && api.fields.isNotEmpty())
        }

        /**
         * Whether a failure inside [Api.call] is the response going unread: neither the server's
         * status, nor the network, nor a cancellation.
         */
        fun undecoded(error: Throwable): Boolean =
            error !is IOException && error !is CancellationException && ApiError.from(error) == null

        /**
         * Where [error] happened: the operation of the generated client that threw it, else the
         * app's class it was thrown in.
         */
        fun where(error: Throwable): String {
            val frames = error.stackTrace
            frames
                .firstOrNull { it.className.startsWith(GENERATED) }
                ?.let {
                    return it.methodName.removeSuffix("WithHttpInfo")
                }
            return frames
                .firstOrNull { it.className.startsWith(APP) && !it.className.startsWith(API) }
                ?.className
                ?.substringAfterLast('.')
                ?.substringBefore('$') ?: "app"
        }

        /** The server's status, code and words for an answer, else the error's own. */
        fun describe(error: Throwable): String =
            ApiError.from(error)?.let { "${it.status} ${it.code}: ${it.message}" }
                ?: listOfNotNull(error.javaClass.simpleName, error.message).joinToString(": ")
    }
}
