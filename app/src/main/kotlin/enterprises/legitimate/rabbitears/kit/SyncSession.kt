package enterprises.legitimate.rabbitears.kit

import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/**
 * The replica of the signed-in server and the engine that keeps it in step, from sign-in to
 * sign-out. Each commit to the replica moves [live]'s count for it.
 */
class SyncSession
private constructor(
    val replica: Replica,
    val engine: SyncEngine,
    private val live: LiveFeed,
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
     * Stops syncing and closes the replica, keeping its files for the next session; [wipe], for a
     * replica no longer this device's, deletes it and whatever is still unsent.
     */
    suspend fun end(wipe: Boolean) {
        scope.cancel()
        if (wipe) runCatching { replica.wipe() } else replica.close()
    }

    private fun check() {
        if (!engine.unsupported || toldUnsupported) return
        toldUnsupported = true
        live.notice = "Update Rabbit Ears to keep this device in sync."
    }

    companion object {
        /** Opens what [directory] keeps, and catches up off the way in. */
        suspend fun open(
            directory: File,
            endpoint: ServerEndpoint,
            token: String,
            http: OkHttpClient,
            live: LiveFeed,
            signOut: suspend () -> Unit,
        ): SyncSession {
            val replica = Replica(directory)
            // One that does not open stays empty, and every read finds nothing until a snapshot.
            val unopened =
                runCatching { replica.open() }.exceptionOrNull()?.toString() ?: replica.unopened
            if (unopened != null)
                ClientErrors.shared?.report(
                    "launch.replica",
                    "The replica failed to open.",
                    unopened,
                )
            replica.dropOutdated()
            val engine =
                SyncEngine(
                    replica,
                    Api(endpoint, token, http),
                    // No action is queued in this build, so none is sent.
                    flush = {},
                    // Signing out ends the loop it runs in, which must not cut it short.
                    signOut = { withContext(NonCancellable) { signOut() } },
                )
            return SyncSession(replica, engine, live)
        }
    }
}
