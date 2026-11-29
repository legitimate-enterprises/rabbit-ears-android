package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.Platform
import enterprises.legitimate.rabbitears.api.models.SetupRequest
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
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
     * The pass a sign-in starts runs while the device is locked and is refused; a catch-up made
     * while it runs joins it, so the next one is the first to run unlocked.
     */
    private suspend fun waitOutTheLockedPass(session: SyncSession) {
        runCatching { session.engine.catchUp() }
    }
}
