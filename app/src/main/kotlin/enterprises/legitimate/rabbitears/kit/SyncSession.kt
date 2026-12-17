package enterprises.legitimate.rabbitears.kit

import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient

/**
 * The replica of the signed-in server, the queue of this device's actions on it and the engine that
 * keeps it in step, from sign-in to sign-out. Each commit to the replica moves [live]'s count for
 * it.
 */
class SyncSession
private constructor(
    val replica: Replica,
    val queue: ActionQueue,
    val engine: SyncEngine,
    private val live: LiveFeed,
    /**
     * The replica was dropped, because this build could not read it or on purpose, so the next
     * snapshot updates it.
     */
    val outdated: Boolean,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var following: Job? = null
    private var followers = 0
    private var toldUnsupported = false

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) { replica.changes.collect(live::changed) }
        if (replica.lostActions) live.notice = "Some changes made offline were lost."
        scope.launch {
            runCatching { engine.catchUp() }
            check()
        }
    }

    /**
     * Starts the one sync loop for the first view following; [unfollow] ends it with the last. Both
     * hold this session's lock, which the loop takes to clear itself from a thread of its own.
     */
    @Synchronized
    fun follow() {
        followers++
        if (following != null) return
        following = scope.launch {
            engine.follow()
            check()
            // Refused or unsupported: the next view to follow tries again.
            synchronized(this@SyncSession) {
                if (following === coroutineContext.job) following = null
            }
        }
    }

    @Synchronized
    fun unfollow() {
        followers--
        if (followers != 0) return
        following?.cancel()
        following = null
    }

    /** The device moved to another household: a new snapshot replaces the replica. */
    fun reset() {
        scope.launch { runCatching { engine.reset() } }
    }

    /**
     * Stops syncing and closes the replica, keeping its files for the next session. [wipe], for a
     * replica no longer this device's, first gives the queue [LAST_FLUSH] to reach the server,
     * unless [flush] is false and what is unsent is dropped unsent, then deletes the replica and
     * whatever is still unsent. The queue's work ends before it returns, waited for [LAST_FLUSH] at
     * most.
     */
    suspend fun end(wipe: Boolean, flush: Boolean = true) {
        scope.cancel()
        // A snapshot adopted after the wipe would write the replica back.
        engine.stop()
        // The last flush and the request still in flight share the one wait; one unanswered by
        // then meets the closed replica, which takes no write.
        val stopped =
            withTimeoutOrNull(LAST_FLUSH) {
                if (wipe && flush && !replica.isEmpty) queue.flush()
                queue.stop().join()
            }
        if (stopped == null) queue.stop()
        if (!wipe) return replica.close()
        runCatching { replica.wipe() }
    }

    private fun check() {
        if (!engine.unsupported || toldUnsupported) return
        toldUnsupported = true
        live.notice =
            if (engine.serverOlder) "Update the Rabbit Ears server to keep this device in sync."
            else "Update Rabbit Ears to keep this device in sync."
    }

    private class Unsent : Exception("Actions wait unsent.")

    companion object {
        /** The longest a sign-out waits for the queue to reach the server, in milliseconds. */
        const val LAST_FLUSH = 3_000L

        /** Replay rejection codes that mean this build sent what the server never takes. */
        private val CLIENT_BUGS = setOf("not_replayable", "bad_request")

        /** The line a user reads when the server refused one of their changes. */
        fun rejected(operation: String): String {
            val named =
                listOf(
                    "Share" to "a playlist share",
                    "Playlist" to "a playlist",
                    "Collection" to "a collection",
                    "Station" to "a station",
                    "WatchState" to "watch progress",
                    "Kids" to "a kids’ content setting",
                    "recordPlay" to "a play",
                    "Preferences" to "profile settings",
                    "Favorite" to "a favorite",
                )
            return "Couldn’t save ${named.firstOrNull { it.first in operation }?.second ?: "a change"}."
        }

        /** Opens what [directory] keeps, and catches up off the way in. */
        suspend fun open(
            directory: File,
            endpoint: ServerEndpoint,
            token: String,
            http: OkHttpClient,
            live: LiveFeed,
            signOut: suspend () -> Unit,
            /** Whether the replica was just removed on purpose, which counts as [outdated]. */
            refreshed: Boolean = false,
            /** The [Replica.profile] it opens for, set before anything hears its changes. */
            profile: String? = null,
        ): SyncSession {
            val replica = Replica(directory).also { it.profile = profile }
            // One that does not open stays empty, and every read finds nothing until a snapshot.
            val unopened =
                runCatching { replica.open() }.exceptionOrNull()?.toString() ?: replica.unopened
            if (unopened != null)
                ClientErrors.shared?.report(
                    "launch.replica",
                    "The replica failed to open.",
                    unopened,
                )
            val outdated = replica.dropOutdated() || refreshed
            val api = Api(endpoint, token, http)
            // The engine the queue wakes after a flush, set once both exist.
            var woken: SyncEngine? = null
            var refused = false
            val queue =
                ActionQueue(
                    replica,
                    api,
                    notice = { operation, code ->
                        if (code in CLIENT_BUGS)
                            ClientErrors.shared?.report(
                                "sync.replay",
                                "$operation was rejected as $code",
                            )
                        live.notice = rejected(operation)
                    },
                    afterFlush = { woken?.wake() },
                )
            val engine =
                SyncEngine(
                    replica,
                    api,
                    flush = {
                        // No replica yet to send against: the snapshot comes first.
                        if (!replica.isEmpty)
                            when (val flushed = queue.flush()) {
                                ActionQueue.Flush.Done -> {}
                                // The engine signs out on it, as on a refused read.
                                is ActionQueue.Flush.Refused -> throw flushed.error
                                ActionQueue.Flush.Offline -> throw Unsent()
                                // Once, so the pull reads the ranges that say why; ranges that
                                // still take this build would only meet the same actions again.
                                ActionQueue.Flush.Unsupported ->
                                    if (refused) throw Unsent() else refused = true
                            }
                    },
                    // Signing out ends the loop it runs in, which must not cut it short. A loop its
                    // session's end already cancelled would sign out the next session instead.
                    signOut = {
                        if (currentCoroutineContext().isActive)
                            withContext(NonCancellable) { signOut() }
                    },
                )
            woken = engine
            return SyncSession(replica, queue, engine, live, outdated)
        }
    }
}
