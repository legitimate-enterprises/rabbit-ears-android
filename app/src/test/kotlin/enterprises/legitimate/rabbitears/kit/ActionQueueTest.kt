package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.BuildConfig
import enterprises.legitimate.rabbitears.api.models.PlayInput
import enterprises.legitimate.rabbitears.api.models.PlaylistEntryInput
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ActionQueueTest : ActionQueueCase() {
    private val at = OffsetDateTime.ofInstant(NOW, ZoneOffset.UTC)

    private fun path(item: Int) = "/profiles/${uid(1)}/watch-state/${uid(item)}"

    // Atomicity

    @Test
    fun theLocalChangeAndItsActionCommitTogether() = runBlocking {
        val replica = replica()
        val queue = queue(replica)

        watch(queue, uid(40))

        val (rows, action, touched) =
            replica.read { db ->
                Triple(
                    db.rows("SELECT count(*) FROM watch_state WHERE item_id = ${sqlId(40)}") {
                        it.getLong(0)
                    },
                    db.rows("SELECT profile_id, at, uuid FROM queue.action") {
                        listOf(Uid.text(it.getBlob(0)), it.getLong(1), it.getText(2))
                    },
                    db.rows("SELECT table_name, key1, key2, key3 FROM queue.action_touch") { s ->
                        (0 until 4).map { s.value(it) }
                    },
                )
            }
        assertEquals(listOf(1L), rows)
        assertEquals(
            "the acting profile as a blob, and at in Unix milliseconds",
            listOf(uid(1), 1_800_000_000_123L),
            action.single().take(2),
        )
        val uuid = action.single()[2] as String
        assertEquals(uuid, UUID.fromString(uuid).toString())
        assertEquals(
            "id key parts are kept as their text",
            listOf(listOf("watch_state", uid(1), uid(40), null)),
            touched,
        )
    }

    @Test
    fun aLocalChangeThatFailsQueuesNothing() = runBlocking {
        class Refused : Exception()
        val replica = replica()
        val queue = queue(replica)

        try {
            queue.act(
                "recordPlay",
                uid(1),
                listOf(touchedRow("watch_state", uid(1), uid(40))),
                call = { at ->
                    profiles.recordPlay(
                        profileId = uid(1),
                        itemId = uid(40),
                        playInput = PlayInput(at),
                    )
                },
                apply = { db, _ ->
                    db.execute("INSERT INTO watch_state VALUES (${sqlId(1)}, ${sqlId(40)}, 0)")
                    throw Refused()
                },
            )
            fail("the failure is the caller's")
        } catch (e: Refused) {}

        val counts = replica.read { db ->
            listOf("watch_state", "queue.action", "queue.action_touch").map { table ->
                db.rows("SELECT count(*) FROM $table") { it.getLong(0) }.single()
            }
        }
        assertEquals(listOf(0L, 0L, 0L), counts)
        assertEquals(ActionQueue.Flush.Done, queue.flush())
        assertEquals(0, batches().size)
    }

    // Flushing

    @Test
    fun aBurstGoesAsOneBatchOnceTheDebounceEnds() = runBlocking {
        val replica = replica()
        val queue = queue(replica)

        for (item in 40..42) watch(queue, uid(item))
        delay(50)
        assertEquals("nothing goes before the debounce ends", 0, batches().size)
        gate.trySend(Unit)
        until { batches().size == 1 }
        until { queued(replica).isEmpty() }

        assertEquals(listOf((40..42).map(::path)), batches().map { b -> b.actions.map { it.path } })
        val batch = batches().first()
        assertEquals(BuildConfig.API_VERSION, batch.apiVersion)
        assertEquals(List(3) { uid(1) }, batch.actions.map { it.actingProfileId })
        assertEquals(List(3) { at }, batch.actions.map { it.at })
        assertEquals(
            (40..42).map { listOf(touchedRow("watch_state", uid(1), uid(it))) },
            batch.actions.map { it.touched },
        )
        assertEquals("true", firstBody()?.get("watched")?.jsonPrimitive?.content)
        assertEquals("2027-01-15T08:00:00.123Z", firstBody()?.get("at")?.jsonPrimitive?.content)
        until { kicks.get() == 1 }
        assertEquals(1, kicks.get())
    }

    @Test
    fun actionsGoInSeqOrderAtMostAHundredABatch() = runBlocking {
        val replica = replica()
        val queue = queue(replica)
        val uuids = (0..100).map { "a%03d".format(it) }
        replica.seed { db -> uuids.forEach { db.execute(ReplicaFixture.enqueue(it)) } }

        val flushed = queue.flush()

        assertEquals(ActionQueue.Flush.Done, flushed)
        assertEquals(listOf(100, 1), batches().map { it.actions.size })
        assertEquals(uuids, batches().flatMap { b -> b.actions.map { it.id } })
        val seqs = batches().flatMap { b -> b.actions.map { it.seq } }
        assertEquals(seqs.sorted(), seqs)
        assertEquals(0, firstBody()?.size)
        assertEquals(emptyList<String>(), queued(replica))
        assertEquals("one kick a flush", 1, kicks.get())
    }

    @Test
    fun onlyAnsweredActionsLeaveAndTheRestGoAgainWithTheirIds() = runBlocking {
        val replica = replica()
        val queue = queue(replica)
        for (item in 40..42) watch(queue, uid(item))
        val ids = queued(replica)
        // As when the server fails at the second action: it and those after it go unanswered.
        replay = { answer(it, answered = 1) }

        val first = queue.flush()

        assertEquals(ActionQueue.Flush.Offline, first)
        assertEquals(ids.drop(1), queued(replica))
        val touches = replica.read { db ->
            db.rows("SELECT count(*) FROM queue.action_touch") { it.getLong(0) }.single()
        }
        assertEquals("the answered action's touched keys go with it", 2L, touches)

        replay = { answer(it) }
        val second = queue.flush()

        assertEquals(ActionQueue.Flush.Done, second)
        assertEquals(listOf(ids, ids.drop(1)), batches().map { b -> b.actions.map { it.id } })
        assertEquals(emptyList<String>(), queued(replica))
    }

    @Test
    fun anActionTakenWhileABatchIsInFlightStaysForTheNext() = runBlocking {
        val replica = replica()
        val queue = queue(replica)
        watch(queue, uid(40))
        val arrived = CountDownLatch(1)
        val release = CountDownLatch(1)
        hold = {
            arrived.countDown()
            release.await()
        }

        val flushed = async(Dispatchers.Default) { queue.flush() }
        withContext(Dispatchers.IO) { arrived.await() }
        watch(queue, uid(41))
        hold = {}
        release.countDown()

        assertEquals(ActionQueue.Flush.Done, flushed.await())
        assertEquals(
            listOf(listOf(path(40)), listOf(path(41))),
            batches().map { b -> b.actions.map { it.path } },
        )
    }

    @Test
    fun flushesAskedWhileOneRunsShareIt() = runBlocking {
        val replica = replica()
        val queue = queue(replica)
        watch(queue, uid(40))
        val arrived = CountDownLatch(1)
        val release = CountDownLatch(1)
        hold = {
            arrived.countDown()
            release.await()
        }

        val first = async(Dispatchers.Default) { queue.flush() }
        withContext(Dispatchers.IO) { arrived.await() }
        val second = async(Dispatchers.Default) { queue.flush() }
        val third = async(Dispatchers.Default) { queue.flush() }
        delay(50)
        release.countDown()

        assertEquals(List(3) { ActionQueue.Flush.Done }, listOf(first, second, third).awaitAll())
        assertEquals(1, batches().size)
    }

    @Test
    fun anActionEmitsTheRowsItTouchesOnceCommittedAndItsRemovalNothing() = runBlocking {
        val replica = replica()
        val queue = queue(replica)
        val changes = Channel<Replica.Change>(Channel.UNLIMITED)
        val listening =
            launch(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) {
                replica.changes.collect { changes.send(it) }
            }

        queue.act(
            "deleteStation",
            uid(1),
            listOf(touchedRow("station", uid(5)), touchedRow("station_day", uid(5), 3)),
            call = { stations.deleteStation(uid(5)) },
            apply = { _, _ -> },
        )
        watch(queue, uid(40))
        queue.flush()

        assertEquals(
            listOf(
                Replica.Change(
                    Replica.Group.Stations,
                    mapOf(
                        "station" to setOf(listOf<Any>(uid(5))),
                        "station_day" to setOf(listOf<Any>(uid(5), 3L)),
                    ),
                ),
                Replica.Change(
                    Replica.Group.Watched,
                    mapOf("watch_state" to setOf(listOf<Any>(uid(1), uid(40)))),
                ),
            ),
            List(2) { withTimeout(5_000) { changes.receive() } },
        )
        assertEquals(emptyList<String>(), queued(replica))
        assertTrue("sending the queue changes no row", changes.isEmpty)
        listening.cancel()
    }

    @Test
    fun aRejectedActionIsDroppedAndToldByOperationAndCode() = runBlocking {
        val replica = replica()
        val queue = queue(replica)
        watch(queue, uid(40))
        queue.act(
            "addPlaylistEntry",
            uid(1),
            listOf(touchedRow("playlist_entry", uid(9))),
            call = {
                playlists.addPlaylistEntry(
                    profileId = uid(2),
                    playlistId = uid(3),
                    playlistEntryInput = PlaylistEntryInput(itemId = uid(40)),
                )
            },
            apply = { _, _ -> },
        )
        replay = { answer(it, rejecting = mapOf("addPlaylistEntry" to "forbidden")) }

        val flushed = queue.flush()

        assertEquals(ActionQueue.Flush.Done, flushed)
        assertEquals(listOf("addPlaylistEntry forbidden"), notices.toList())
        assertEquals(emptyList<String>(), queued(replica))
        val rows = replica.read { db ->
            db.rows("SELECT count(*) FROM watch_state") { it.getLong(0) }.single()
        }
        assertEquals("no local rollback; catch-up restores what the server holds", 1L, rows)
    }

    @Test
    fun aBatchRefusedWholeGoesOneAtATimeAndOnlyTheActionRefusedAloneIsDropped() = runBlocking {
        val replica = replica()
        val queue = queue(replica)
        for (item in 40..42) watch(queue, uid(item))
        val ids = queued(replica)
        replay = { batch ->
            if (batch.actions.none { it.path == path(41) }) answer(batch)
            else 400 to Json.refusal("actions[1].body" to "is invalid")
        }

        val flushed = queue.flush()

        assertEquals(ActionQueue.Flush.Done, flushed)
        assertEquals(
            listOf(ids, listOf(ids[0]), listOf(ids[1]), listOf(ids[2])),
            batches().map { b -> b.actions.map { it.id } },
        )
        assertEquals(listOf("putWatchState bad_request"), notices.toList())
        assertEquals(emptyList<String>(), queued(replica))
        assertEquals(1, kicks.get())
    }

    @Test
    fun aBatchRefusedAsTooLargeGoesOneAtATimeAndOnlyTheActionTooLargeAloneIsDropped() =
        runBlocking {
            val replica = replica()
            val queue = queue(replica)
            for (item in 40..42) watch(queue, uid(item))
            val ids = queued(replica)
            // A reverse proxy's body limit, answered with its own page rather than the server's
            // error.
            replay = { batch ->
                if (batch.actions.size == 1 && batch.actions.none { it.path == path(41) })
                    answer(batch)
                else 413 to "<html><body>413 Request Entity Too Large</body></html>"
            }

            val flushed = queue.flush()

            assertEquals(ActionQueue.Flush.Done, flushed)
            assertEquals(
                listOf(ids, listOf(ids[0]), listOf(ids[1]), listOf(ids[2])),
                batches().map { b -> b.actions.map { it.id } },
            )
            assertEquals(listOf("putWatchState internal"), notices.toList())
            assertEquals(emptyList<String>(), queued(replica))
        }

    @Test
    fun aFailedSendLosesNothing() = runBlocking {
        val replica = replica()
        val queue = queue(replica)
        watch(queue, uid(40))
        val ids = queued(replica)
        offline = true

        val failed = queue.flush()

        assertEquals(ActionQueue.Flush.Offline, failed)
        assertEquals(ids, queued(replica))
        assertEquals(0, kicks.get())
        assertEquals(emptyList<String>(), notices.toList())

        offline = false
        assertEquals(ActionQueue.Flush.Done, queue.flush())
        assertEquals(listOf(ids), batches().map { b -> b.actions.map { it.id } })
    }

    @Test
    fun aDeviceTheServerNoLongerKnowsKeepsTheQueueAndIsToldApart() = runBlocking {
        val replica = replica()
        val queue = queue(replica)
        watch(queue, uid(40))
        val ids = queued(replica)
        replay = { 401 to """{"code":"unauthorized","message":"Signed out."}""" }

        val flushed = queue.flush()

        assertEquals("unauthorized", (flushed as ActionQueue.Flush.Refused).error.code)
        assertEquals(ids, queued(replica))
        assertEquals(emptyList<String>(), notices.toList())
        assertEquals(0, kicks.get())
    }

    @Test
    fun anUnsupportedVersionKeepsTheQueueAndStopsFlushing() = runBlocking {
        val replica = replica()
        val queue = queue(replica)
        watch(queue, uid(40))
        val ids = queued(replica)
        replay = { answer(it, rejecting = mapOf("putWatchState" to "unsupported_version")) }

        val first = queue.flush()
        val second = queue.flush()

        assertEquals(List(2) { ActionQueue.Flush.Unsupported }, listOf(first, second))
        assertEquals("no batch after the server refused this build", 1, batches().size)
        assertEquals(ids, queued(replica))
        assertEquals(emptyList<String>(), notices.toList())
        assertEquals(0, kicks.get())
    }

    @Test
    fun unsentActionsOutliveASnapshotAndActionsGoOnAfterIt() = runBlocking {
        val replica = replica()
        val queue = queue(replica)
        watch(queue, uid(40))

        replica.adopt(fixture.snapshot(version = 9))
        watch(queue, uid(41))
        val flushed = queue.flush()

        assertEquals(ActionQueue.Flush.Done, flushed)
        assertEquals(
            listOf(listOf(path(40), path(41))),
            batches().map { b -> b.actions.map { it.path } },
        )
    }

    @Test
    fun aReplayedActionCarriesIdsAsLowercaseStringsAndIntegerKeyPartsAsIntegers() = runBlocking {
        val replica = replica()
        val queue = queue(replica)
        queue.act(
            "deleteStation",
            uid(1),
            listOf(touchedRow("station", uid(5)), touchedRow("station_day", uid(5), 3)),
            call = { stations.deleteStation(uid(5)) },
            apply = { _, _ -> },
        )

        queue.flush()

        val action = sent().first()
        assertEquals(uid(1), action["actingProfileId"]?.jsonPrimitive?.content)
        assertEquals("/stations/${uid(5)}", action["path"]?.jsonPrimitive?.content)
        val keys =
            action.getValue("touched").jsonArray.map { it.jsonObject.getValue("key").jsonArray }
        assertEquals(uid(5), keys.first().first().jsonPrimitive.content)
        assertTrue(keys.first().first().jsonPrimitive.isString)
        assertEquals(uid(5), keys.last().first().jsonPrimitive.content)
        assertEquals(
            "an integer key part stays an integer",
            3,
            keys.last().last().jsonPrimitive.int,
        )
        assertTrue(!keys.last().last().jsonPrimitive.isString)
        assertNull(action["body"]?.takeIf { it !is kotlinx.serialization.json.JsonNull })
    }
}
