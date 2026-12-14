package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.WatchStateBatchInput
import java.io.IOException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Actions over what one queued action may touch, and batches over the request body limit. */
class ActionQueueLimitsTest : ActionQueueCase() {
    private val batchRoute = "PUT /profiles/${uid(1)}/watch-state/batch"

    @Test
    fun anActionTouchingMoreRowsThanTheSpecAllowsIsSentAtOnceAfterTheQueue() = runBlocking {
        val replica = replica()
        val queue = queue(replica)
        watch(queue, uid(40))
        mark(queue, ActionQueue.TOUCHED_LIMIT)
        server.on(batchRoute, 204)

        mark(queue, ActionQueue.TOUCHED_LIMIT + 1)

        assertEquals(listOf("POST /sync/actions", batchRoute), paths())
        assertEquals(
            listOf(listOf(1, ActionQueue.TOUCHED_LIMIT)),
            batches().map { b -> b.actions.map { it.touched.size } },
        )
        val ids =
            Json.parseToJsonElement(server.called(batchRoute).single().body)
                .jsonObject
                .getValue("itemIds")
                .jsonArray
        assertEquals(ActionQueue.TOUCHED_LIMIT + 1, ids.size)
        assertEquals(emptyList<String>(), queued(replica))
        val applied = replica.read { db ->
            db.rows("SELECT item_id FROM watch_state ORDER BY item_id") { Uid.text(it.getBlob(0)) }
        }
        assertEquals(
            "the server's rows come back by sync",
            listOf(uid(40), uid(ActionQueue.TOUCHED_LIMIT)),
            applied,
        )
        assertEquals("a catch-up after each", 2, kicks.get())
    }

    @Test
    fun anActionTooLargeToQueueIsNotSentWhileTheQueueBeforeItIsUnsent() = runBlocking {
        val replica = replica()
        val queue = queue(replica)
        watch(queue, uid(40))
        val ids = queued(replica)
        hold = { throw IOException("offline") }
        server.on(batchRoute, 204)

        try {
            mark(queue, ActionQueue.TOUCHED_LIMIT + 1)
            fail("sent ahead of the queue")
        } catch (e: AppError) {
            assertEquals(AppError.Unreachable, e)
        }

        assertEquals(listOf("POST /sync/actions"), paths())
        assertEquals(ids, queued(replica))
    }

    @Test
    fun anActionTooLargeToQueueGoesWhileOnlyAnErrorReportIsUnsent() = runBlocking {
        val replica = replica()
        val queue = queue(replica)
        replica.write { it.execute(ReplicaFixture.enqueueReport("r")) }
        hold = { throw IOException("offline") }
        server.on(batchRoute, 204)

        mark(queue, ActionQueue.TOUCHED_LIMIT + 1)

        assertEquals(listOf("POST /sync/actions", batchRoute), paths())
        assertEquals("the report waits for the next flush", listOf("r"), queued(replica))
    }

    @Test
    fun largeActionsGoInBatchesThatFitTheRequestBodyLimit() = runBlocking {
        val replica = replica()
        val queue = queue(replica)
        repeat(30) { mark(queue, ActionQueue.TOUCHED_LIMIT) }
        val ids = queued(replica)

        val flushed = queue.flush()

        assertEquals(ActionQueue.Flush.Done, flushed)
        val sizes = server.called("POST /sync/actions").map { it.body.toByteArray().size }
        assertTrue("the queue holds more than one body", sizes.sum() > ActionQueue.BODY_LIMIT)
        assertTrue("$sizes", sizes.all { it <= ActionQueue.BODY_LIMIT })
        assertEquals(ids, batches().flatMap { b -> b.actions.map { it.id } })
    }

    /** putWatchStates of [count] items, each touched; its local write is a row for item [count]. */
    private suspend fun mark(queue: ActionQueue, count: Int) {
        val items = (0 until count).map { uid(it + 1000) }
        queue.act(
            "putWatchStates",
            uid(1),
            items.map { touchedRow("watch_state", uid(1), it) },
            call = { at ->
                profiles.putWatchStates(
                    profileId = uid(1),
                    watchStateBatchInput = WatchStateBatchInput(items, true, at),
                )
            },
            apply = { db, _ ->
                db.execute(
                    "INSERT OR IGNORE INTO watch_state VALUES (?, ?, 0)",
                    idBytes(1),
                    idBytes(count),
                )
            },
        )
    }
}
