package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.Platform
import enterprises.legitimate.rabbitears.api.models.SetupRequest
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * A real server at openapi.yaml's version: scripts/downloads-e2e.sh starts one and sets
 * RABBIT_EARS_E2E to its address. A fresh sign-in fills the replica, and what the server ships is
 * what this build reads.
 */
class SyncEndToEndTest {
    private val base = System.getenv("RABBIT_EARS_E2E")

    @Test
    fun aFreshSignInFillsTheReplicaWithWhatThisBuildReads() = runBlocking {
        assumeTrue("needs scripts/downloads-e2e.sh", base != null)
        val endpoint = ServerEndpoint.parse(base!!)!!
        val open = Api(endpoint, null)
        if (open.call { system.getHealth() }.setupRequired)
            open.call {
                auth.setup(
                    SetupRequest(
                        "Den",
                        "Ada",
                        DownloadsEndToEndTest.EMAIL,
                        DownloadsEndToEndTest.PASSWORD,
                        "e2e",
                        Platform.android,
                    ),
                )
            }
        val directory = Files.createTempDirectory("e2e-replica").toFile()
        try {
            val app = AppModel(MemoryCredentialStore(), "e2e replica", replicaDirectory = directory)
            app.connectUnencrypted(app.check(base))
            app.signIn(base, DownloadsEndToEndTest.EMAIL, DownloadsEndToEndTest.PASSWORD)
            val session = app.sync!!
            // A device at Who's watching is locked, and the server syncs none.
            app.choose(app.profiles.first { it.id == app.me!!.account.id })
            waitOutTheLockedPass(session)
            session.engine.catchUp()

            assertFalse("the snapshot is in", session.replica.isEmpty)
            assertFalse(session.engine.unsupported)
            val me = app.me!!
            val held =
                session.replica.read { db ->
                    db.rows("SELECT id FROM account WHERE id = ?", Uid.bytes(me.account.id)) {
                        Uid.text(it.getBlob(0))
                    }
                }
            assertEquals("the household's adult is in it", listOf(me.account.id), held)
            val synced =
                session.replica.read { db ->
                    db.rows("SELECT s.version = m.version FROM sync_state s, replica_meta m") {
                        it.getLong(0)
                    }
                }
            assertEquals("caught up from the snapshot's version", listOf(1L), synced)
            assertFalse("it holds every table, view and column", session.replica.dropOutdated())

            val served = app.api!!.call { sync.getSyncSnapshot(1) }
            val declared =
                ReplicaFixture.driver.open(served.path).use { db ->
                    db.rows(
                        "SELECT m.name, p.name FROM sqlite_master m, pragma_table_info(m.name) p " +
                            "WHERE m.type IN ('table', 'view')",
                    ) {
                        it.getText(0) to it.getText(1)
                    }
                }
            served.delete()
            assertEquals(
                "the server ships what ReplicaShipped says; run scripts/replica-schema.sh",
                Replica.shipped,
                declared.groupBy({ it.first }, { it.second }).mapValues { it.value.toSet() },
            )
            app.signOut()
        } finally {
            directory.deleteRecursively()
        }
    }

    /**
     * A mark made with the server out of reach waits in the queue, goes once it is back, and the
     * replica ends with the server's row, not the guess it applied.
     */
    @Test
    fun anActionQueuedOfflineReplaysOnReconnectAndTheReplicaTakesTheServersRow() = runBlocking {
        assumeTrue("needs scripts/downloads-e2e.sh", base != null)
        var offline = false
        val http =
            OkHttpClient.Builder()
                .addInterceptor { chain ->
                    if (offline) throw IOException("offline")
                    chain.proceed(chain.request())
                }
                .build()
        val directory = Files.createTempDirectory("e2e-queue").toFile()
        try {
            val app =
                AppModel(MemoryCredentialStore(), "e2e queue", http, replicaDirectory = directory)
            app.connectUnencrypted(app.check(base!!))
            app.signIn(base, DownloadsEndToEndTest.EMAIL, DownloadsEndToEndTest.PASSWORD)
            val session = app.sync!!
            val profile = app.me!!.account.id
            app.choose(app.profiles.first { it.id == profile })
            val movie = DownloadsEndToEndTest().scannedMovie(app.api!!)
            // A play by another test may have left a state; none is found otherwise.
            runCatching { app.api!!.call { profiles.deleteWatchState(profile, movie) } }
            waitOutTheLockedPass(session)
            session.engine.catchUp()

            offline = true
            session.queue.putWatchState(
                false,
                positionMs = 61_000,
                item = movie,
                profileId = profile,
            )
            assertEquals(ActionQueue.Flush.Offline, session.queue.flush())
            assertEquals("it waits", listOf(1L), count(session, "queue.action"))
            // Only the server's row can put this right.
            session.replica.write { it.execute("UPDATE watch_state SET position_ms = 1") }

            offline = false
            session.engine.catchUp()

            assertEquals("it went", listOf(0L), count(session, "queue.action"))
            val served = app.api!!.call { profiles.getWatchState(profile, movie) }
            val held =
                session.replica.read { db ->
                    db.rows(
                        "SELECT position_ms, watched, play_count, changed_at, edition_id " +
                            "FROM watch_state WHERE account_id = ? AND item_id = ?",
                        Uid.bytes(profile),
                        Uid.bytes(movie),
                    ) {
                        listOf(
                            it.getLong(0),
                            it.getLong(1) == 1L,
                            it.getLong(2).toInt(),
                            it.getLong(3),
                            if (it.isNull(4)) null else Uid.text(it.getBlob(4)),
                        )
                    }
                }
            assertEquals(61_000L, served.positionMs)
            assertEquals(
                listOf(
                    listOf(
                        served.positionMs,
                        served.watched,
                        served.playCount,
                        served.changedAt.toInstant().toEpochMilli(),
                        served.editionId,
                    ),
                ),
                held,
            )
            app.signOut()
        } finally {
            directory.deleteRecursively()
        }
    }

    /**
     * The pass a sign-in starts runs while the device is locked and is refused; a catch-up made
     * while it runs joins it, so the next one is the first to run unlocked.
     */
    private suspend fun waitOutTheLockedPass(session: SyncSession) {
        runCatching { session.engine.catchUp() }
    }

    private suspend fun count(session: SyncSession, table: String) =
        session.replica.read { db -> db.rows("SELECT count(*) FROM $table") { it.getLong(0) } }
}
