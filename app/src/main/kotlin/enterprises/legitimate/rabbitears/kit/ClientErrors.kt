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
 * Errors worth the server admin's attention, queued in [file] for the signed-in device and sent to
 * the server's Logs once it answers. Writes are synchronous, so an entry taken just before the
 * process dies is on disk. [shared] is the one the app reports to, set at launch.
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
    enum class Outcome {
        Sent,
        Dropped,
        Kept,
        Delayed,
    }

    /** [taken] is when each entry of the last hour was taken, so the cap outlasts a relaunch. */
    @Serializable
    private data class Queue(
        val entries: List<ClientError> = emptyList(),
        val taken: List<Long> = emptyList(),
    )

    @Volatile private var queue = read()

    /** Each context and message taken this launch. */
    private val seen = mutableSetOf<String>()

    private var sending = false

    @Volatile private var notBefore = 0L

    val entries: List<ClientError>
        get() = queue.entries

    /** Whether a send may go now, past any wait a refusal or a failure set. */
    val due: Boolean
        get() = now() >= notBefore

    /** Takes one error, bounded and scrubbed, unless taken already this launch or past the cap. */
    @Synchronized
    fun report(context: String, message: String, detail: String? = null) {
        val at = now()
        val entry =
            ClientError(
                id = uuid7(at),
                at = OffsetDateTime.ofInstant(Instant.ofEpochMilli(at), ZoneOffset.UTC),
                message = bounded(scrub(message), MESSAGE).ifEmpty { "Unknown error" },
                context = bounded(scrub(context), CONTEXT).ifEmpty { "app" },
                detail = detail?.let { bounded(scrub(it), DETAIL) }?.ifEmpty { null },
            )
        val key = entry.context + "\n" + entry.message
        if (key in seen || !signedIn()) return
        val taken = queue.taken.filter { at - it < HOUR_MS }
        if (taken.size >= PER_HOUR) return
        seen += key
        write(Queue((queue.entries + entry).takeLast(KEPT), taken + at))
    }

    fun report(error: Throwable, context: String = where(error)) =
        report(context, describe(error), error.stackTraceToString())

    /** Sends what is queued on [scope] when due, so the caller never waits on it. */
    fun send(api: Api) {
        if (api.token == null || queue.entries.isEmpty() || !due) return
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
     * Sends the queue oldest first, [BATCH] at a time, until it is empty or the server declines.
     */
    suspend fun flush(api: Api) {
        while (true) {
            val batch =
                queue.entries.take(BATCH).ifEmpty {
                    return
                }
            var retryAfter: Int? = null
            val status =
                try {
                    withContext(Dispatchers.IO) {
                        api.system.reportClientErrors(
                            ClientErrorBatch(appVersion, osVersion, batch),
                        )
                    }
                    204
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    ApiError.from(e)?.also { retryAfter = it.retryAfter }?.status
                }
            when (outcome(status)) {
                Outcome.Sent,
                Outcome.Dropped -> remove(batch.mapNotNull { it.id }.toSet())
                Outcome.Kept -> {
                    notBefore = now() + RETRY_MS
                    return
                }
                Outcome.Delayed -> {
                    notBefore = now() + (retryAfter ?: 60) * 1000L
                    return
                }
            }
        }
    }

    /** Forgets everything, as the signed-in device goes. */
    @Synchronized
    fun clear() {
        seen.clear()
        notBefore = 0
        write(Queue())
    }

    /**
     * Queues what nothing caught, then hands it to the handler already set, so the crash proceeds;
     * it is sent once a later launch reaches the server.
     */
    fun install() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { report(error, "uncaught") }
            previous?.uncaughtException(thread, error)
        }
    }

    @Synchronized
    private fun remove(ids: Set<String>) =
        write(queue.copy(entries = queue.entries.filter { it.id !in ids }))

    private fun read(): Queue = runCatching {
        json.decodeFromString(Queue.serializer(), file.readText())
    }
        .getOrDefault(Queue())

    /** A write that fails leaves the last whole file. */
    private fun write(next: Queue) {
        queue = next
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.writeText(json.encodeToString(Queue.serializer(), next))
            tmp.renameTo(file)
        }
    }

    companion object {
        @Volatile var shared: ClientErrors? = null

        const val BATCH = 25
        /** Well under the server's 100 an hour from one device, which counts resends. */
        const val PER_HOUR = 50
        const val KEPT = 100
        const val MESSAGE = 1000
        const val CONTEXT = 100
        const val DETAIL = 4000
        const val HOUR_MS = 60 * 60 * 1000L
        const val RETRY_MS = 30_000L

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

        private val url =
            Regex("""\b([a-zA-Z][a-zA-Z0-9+.-]*://)(?:[^\s/?#@"'<>]*@)?([^\s?#"'<>]*)[^\s"'<>]*""")
        /** Sentence punctuation after a URL, which belongs to the sentence. */
        private val TRAILING = charArrayOf('.', ',', ';', ':', ')', '!')
        private val bearer = Regex("""(?i)\bbearer\s+\S+""")
        private val email =
            Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)*\.[A-Za-z]{2,}""")
        private val opaque = Regex("""[A-Za-z0-9_-]{32,}""")
        private val uuid =
            Regex("""[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}""")

        /**
         * [text] with each URL's user info, query and fragment gone, and bearer tokens, email
         * addresses and token-like runs (32 or more URL-safe characters with a digit, other than a
         * UUID) redacted. A URL ends at whitespace or a quote.
         */
        fun scrub(text: String): String =
            text
                .replace(url) {
                    val tail = it.value.takeLastWhile { c -> c in TRAILING }
                    (it.groupValues[1] + it.groupValues[2]).trimEnd(*TRAILING) + tail
                }
                .replace(bearer, "Bearer [redacted]")
                .replace(email, "[email]")
                .replace(opaque) {
                    val run = it.value
                    if (run.none(Char::isDigit) || uuid.matches(run)) run else "[redacted]"
                }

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

        /** What an answer to a batch does with it; null is no answer, as with no network. */
        fun outcome(status: Int?): Outcome =
            when {
                status == null || status >= 500 -> Outcome.Kept
                status in 200..299 -> Outcome.Sent
                status == 429 -> Outcome.Delayed
                // Any other refusal, 400 and 413 among them, would be refused again.
                else -> Outcome.Dropped
            }
    }
}
