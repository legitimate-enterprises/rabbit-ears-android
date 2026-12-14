package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.PlaylistEntriesInput
import enterprises.legitimate.rabbitears.api.models.PlaylistEntryInput
import enterprises.legitimate.rabbitears.api.models.PlaylistInput
import enterprises.legitimate.rabbitears.api.models.PlaylistKind
import enterprises.legitimate.rabbitears.api.models.StationInput
import java.io.File
import java.nio.file.Files
import java.time.OffsetDateTime
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The replica and the queue are two files that commit apart. */
class ActionQueueCrashTest : ActionQueueCase() {
    /** Runs [body] on an open replica and queue, then closes the replica so its files close. */
    private suspend fun session(body: suspend (Replica, ActionQueue) -> Unit) {
        val replica = replica()
        body(replica, queue(replica))
        replica.close()
    }

    /** Copies [name] aside while every file is closed; the result puts it back as it was. */
    private fun keep(name: String): () -> Unit {
        val file = File(fixture.directory, name)
        assertFalse("$name is closed", File("${file.path}-wal").exists())
        val copy = File(fixture.directory.parentFile, UUID.randomUUID().toString())
        file.copyTo(copy)
        return {
            for (suffix in listOf("", "-wal", "-shm")) File("${file.path}$suffix").delete()
            Files.move(copy.toPath(), file.toPath())
        }
    }

    @Test
    fun aQueueOfIntegerProfileIdsLosesItsActionsAndKeepsItsValues() = runBlocking {
        fixture.directory.mkdirs()
        ReplicaFixture.driver.open(fixture.queue.path).use { db ->
            db.script(
                """
                CREATE TABLE action (seq INTEGER PRIMARY KEY AUTOINCREMENT, uuid TEXT NOT NULL UNIQUE,
                    operation_id TEXT NOT NULL, method TEXT NOT NULL, path TEXT NOT NULL, body BLOB,
                    profile_id INTEGER NOT NULL, at INTEGER NOT NULL);
                CREATE TABLE action_touch (action INTEGER NOT NULL, table_name TEXT NOT NULL, key1 NOT NULL,
                    key2, key3);
                CREATE TABLE meta (key TEXT PRIMARY KEY, value);
                INSERT INTO action(uuid, operation_id, method, path, profile_id, at)
                    VALUES ('old', 'putWatchState', 'PUT', '/profiles/1/watch-state/5', 1, 0);
                INSERT INTO action_touch VALUES (1, 'watch_state', 1, 5, NULL);
                INSERT INTO meta VALUES ('kept', x'01');
                """
                    .trimIndent() + "\n",
            )
        }

        val replica = replica()

        assertEquals(emptyList<String>(), fixture.queuedActions())
        assertArrayEquals(byteArrayOf(1), replica.kept("kept"))
        watch(queue(replica), uid(40))
        val (profile, touches) =
            replica.read { db ->
                db.rows(
                        "SELECT type FROM pragma_table_info('action', 'queue') WHERE name = 'profile_id'",
                    ) {
                        it.getText(0)
                    }
                    .single() to
                    db.rows("SELECT count(*) FROM queue.action_touch") { it.getLong(0) }.single()
            }
        assertEquals("BLOB", profile)
        assertEquals("the old action's touched keys went with it", 1L, touches)
    }

    @Test
    fun aReplicaOfIntegerIdsIsDroppedForASnapshot() = runBlocking {
        session { replica, _ ->
            replica.write { it.execute("UPDATE replica_meta SET household_id = 7") }
        }

        assertTrue("a v1 replica fails its check", fixture.open().isEmpty)
    }

    @Test
    fun aChangeWhoseActionWasLostDropsTheReplicaForASnapshot() = runBlocking {
        session { _, _ -> }
        val restoreQueue = keep("queue.sqlite")
        session { _, queue -> watch(queue, uid(40)) }
        session { replica, _ ->
            assertFalse("a replica whose actions are queued stays", replica.isEmpty)
        }

        restoreQueue()
        val reopened = fixture.open()

        assertTrue(
            "a fresh snapshot replaces a change the server will never hear of",
            reopened.isEmpty,
        )
        assertEquals(emptyList<String>(), fixture.queuedActions())
    }

    /**
     * A create the server made but whose answer it lost meets its own id when sent again; its rows
     * come by sync, so nothing is told.
     */
    @Test
    fun aCreateAnsweredConflictOnItsOwnIdIsNotTold() = runBlocking {
        val replica = replica()
        val queue = queue(replica)
        for ((operation, create) in creates) queue.act(
            operation,
            uid(1),
            emptyList(),
            create,
            apply = { _, _ -> },
        )
        replay = {
            answer(it, rejecting = creates.associate { (operation, _) -> operation to "conflict" })
        }

        val flushed = queue.flush()

        assertEquals(ActionQueue.Flush.Done, flushed)
        assertEquals(
            listOf(creates.map { it.first }),
            batches().map { b -> b.actions.map { it.operationId } },
        )
        assertEquals(emptyList<String>(), notices.toList())
        assertEquals(emptyList<String>(), queued(replica))
    }

    @Test
    fun anotherRefusalOfACreateAndAConflictOnAnythingElseAreTold() = runBlocking {
        val replica = replica()
        val queue = queue(replica)
        queue.act("createPlaylist", uid(1), emptyList(), creates[0].second, apply = { _, _ -> })
        queue.act(
            "replacePlaylist",
            uid(1),
            emptyList(),
            {
                playlists.replacePlaylist(
                    profileId = uid(1),
                    playlistId = uid(9),
                    playlistInput = PlaylistInput("Late", PlaylistKind.movies),
                )
            },
            apply = { _, _ -> },
        )
        val codes = mapOf("createPlaylist" to "forbidden", "replacePlaylist" to "conflict")
        replay = { answer(it, rejecting = codes) }

        queue.flush()

        assertEquals(
            listOf("createPlaylist forbidden", "replacePlaylist conflict"),
            notices.toList(),
        )
    }

    /** One call of each create that takes a client id. */
    private val creates: List<Pair<String, Api.(OffsetDateTime) -> Unit>> =
        listOf(
            "createPlaylist" to
                {
                    playlists.createPlaylist(
                        profileId = uid(1),
                        playlistInput = PlaylistInput("Late", PlaylistKind.movies, uid(9)),
                    )
                },
            "addPlaylistEntry" to
                {
                    playlists.addPlaylistEntry(
                        profileId = uid(1),
                        playlistId = uid(9),
                        playlistEntryInput = PlaylistEntryInput(id = uid(10), itemId = uid(40)),
                    )
                },
            "addPlaylistEntries" to
                {
                    playlists.addPlaylistEntries(
                        profileId = uid(1),
                        playlistId = uid(9),
                        playlistEntriesInput =
                            PlaylistEntriesInput(
                                listOf(PlaylistEntryInput(id = uid(11), itemId = uid(40))),
                            ),
                    )
                },
            "createStation" to
                {
                    stations.createStation(
                        StationInput("Late", uid(13), kind = PlaylistKind.movies),
                    )
                },
        )

    @Test
    fun anActionWhoseChangeWasLostIsStillSent() = runBlocking {
        session { _, _ -> }
        val restoreReplica = keep(fixture.current())
        session { _, queue -> watch(queue, uid(40)) }

        restoreReplica()
        val replica = fixture.open()

        assertFalse(replica.isEmpty)
        val rows = replica.read { db ->
            db.rows("SELECT count(*) FROM watch_state") { it.getLong(0) }.single()
        }
        assertEquals(0L, rows)
        assertEquals(ActionQueue.Flush.Done, queue(replica).flush())
        assertEquals(
            listOf(listOf("/profiles/${uid(1)}/watch-state/${uid(40)}")),
            batches().map { b -> b.actions.map { it.path } },
        )
    }
}
