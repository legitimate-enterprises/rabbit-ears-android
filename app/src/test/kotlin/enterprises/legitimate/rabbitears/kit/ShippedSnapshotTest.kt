package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The server builds snapshots with an SQLite newer than this app bundles, under other compile
 * options; a launch reads no replica that lacks a table, view or column this build reads.
 */
class ShippedSnapshotTest {
    private val fixture = ReplicaFixture()

    @After fun tearDown() = runBlocking { fixture.remove() }

    private fun SQLiteConnection.declared(): Map<String, Set<String>> =
        rows(
                "SELECT m.name, p.name FROM sqlite_master m, pragma_table_info(m.name) p " +
                    "WHERE m.type IN ('table', 'view')",
            ) {
                it.getText(0) to it.getText(1)
            }
            .groupBy({ it.first }, { it.second })
            .mapValues { it.value.toSet() }

    @Test
    fun everyViewOfARealSnapshotAnswersHereAsOnTheServer() {
        val file = fixture.served()
        val answered =
            ReplicaFixture.driver.open(file.path).use { db ->
                val views =
                    db.rows("SELECT name FROM sqlite_schema WHERE type = 'view' ORDER BY name") {
                        it.getText(0)
                    }
                assertEquals(Replica.shipped.keys.filter { it in views }.sorted(), views)
                views.flatMap { view ->
                    val columns =
                        db.rows("SELECT name FROM pragma_table_info(?) ORDER BY cid", view) {
                            it.getText(0)
                        }
                    val quoted = columns.joinToString(" || '|' || ") { "quote(\"$it\")" }
                    db.rows("SELECT $quoted FROM \"$view\"") { "$view\t${it.getText(0)}" }.sorted()
                }
            }
        assertEquals(resource("views.txt").lines().filter { it.isNotEmpty() }, answered)
    }

    @Test
    fun theKitExpectsWhatARealSnapshotDeclares() {
        val file = fixture.served()
        assertEquals(Replica.shipped, ReplicaFixture.driver.open(file.path).use { it.declared() })
    }

    @Test
    fun theKitExpectsWhatTheSchemaFixtureDeclares() {
        val declared =
            ReplicaFixture.driver.open(":memory:").use {
                it.script(resource("v1.sql"))
                it.declared()
            }
        assertEquals(Replica.shipped, declared)
    }

    @Test
    fun aRealSnapshotIsAdoptedWithItsSearchIndex() = runBlocking {
        val replica = fixture.open()
        replica.adopt(fixture.served(), ReplicaSearch::build)
        val version = replica.read { db ->
            db.rows("SELECT version FROM sync_state") { it.getLong(0) }.single()
        }
        val meta = replica.read { db ->
            db.rows("SELECT version FROM replica_meta") { it.getLong(0) }.single()
        }
        assertEquals(meta, version)
        val people = replica.read { db ->
            db.rows("SELECT count(*) FROM fts_person") { it.getLong(0) }
        }
        assertTrue(people.single() > 0)
    }

    @Test
    fun onlyAReplicaLackingATableViewOrColumnIsDropped() = runBlocking {
        val sound = fixture.v1()
        assertFalse(sound.dropOutdated())
        assertFalse(sound.isEmpty)
        val other = ReplicaFixture()
        try {
            val shorter = other.v1 { db ->
                db.execute("DROP TABLE smart_list")
                db.execute("CREATE TABLE smart_list (id BLOB, playlist_id BLOB, PRIMARY KEY (id))")
            }
            assertTrue("a column missing", shorter.dropOutdated())
            assertTrue(shorter.isEmpty)
            assertEquals(other.kept(), emptyList<String>())
            assertFalse(other.pointer.exists())
            assertEquals(emptyList<String>(), other.strays())
        } finally {
            other.remove()
        }
    }

    @Test
    fun aReplicaFromBeforeFriendCardsIsDropped() = runBlocking {
        val replica = fixture.v1 { it.execute("DROP TABLE friend_card") }
        assertTrue(replica.dropOutdated())
        assertTrue(replica.isEmpty)
    }

    @Test
    fun aReplicaLackingAViewIsDroppedAndTheQueueKept() = runBlocking {
        val replica = fixture.v1 { it.execute("DROP VIEW profile_art") }
        replica.write { it.execute(ReplicaFixture.keep("a")) }
        assertTrue(replica.dropOutdated())
        assertTrue(replica.isEmpty)
        assertEquals(listOf("a"), fixture.kept())
    }

    @Test
    fun aReplicaWithAViewThatNoLongerPreparesIsDropped() = runBlocking {
        fixture.v1().close()
        // Every column stands, but the view reads a table that has gone, as under a later SQLite.
        ReplicaFixture.driver.open(java.io.File(fixture.directory, fixture.current()).path).use { db
            ->
            db.script(
                """
                CREATE TABLE gone (item_id BLOB);
                DROP VIEW kids_item;
                CREATE VIEW kids_item AS SELECT item_id FROM gone;
                DROP TABLE gone;
                """
                    .trimIndent() + "\n",
            )
        }
        val replica = fixture.open()
        assertTrue(replica.dropOutdated())
        assertTrue(replica.isEmpty)
    }
}
