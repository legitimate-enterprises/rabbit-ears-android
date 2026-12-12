package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Household 7 is Avery (1), an adult, and Sam (3), a kid. Fran (9), of household 8, is Avery's
 * friend, whom Sam may not see; Fran owns a playlist shared with Avery. Every read sees people only
 * as account_visible lets the active profile.
 */
class PeopleViewsTest {
    private val fixture = ReplicaFixture()

    @After fun tearDown() = runBlocking { fixture.remove() }

    private suspend fun household(): Replica = fixture.v1 { db ->
        db.account(1, "Avery")
        db.account(3, "Sam", kind = "kid")
        db.card(1, "Avery", household = 7)
        db.card(3, "Sam", household = 7)
        db.friend(9, "Fran")
        db.execute("INSERT INTO friend_card VALUES (?, 'fran@example.com')", idBytes(9))
        db.friendship(1, 9)
        db.visible(1, 3)
        db.visible(1, 9)
        db.visible(3, 1)
        db.execute(
            "INSERT INTO household VALUES (?, 'Fran''s', ?, 0, 0, ?, ?)",
            idBytes(8),
            idBytes(9),
            idBytes(9),
            idBytes(9),
        )
        db.execute(
            "INSERT INTO household_member VALUES (?, ?)",
            idBytes(8),
            idBytes(9),
        )
        db.playlist(40, "Fran's mix", owner = 9)
        db.share(40, 1, "read")
        db.requestIn(50, from = 9, to = 3, created = "2026-01-01T00:00:00Z")
    }

    private fun SQLiteConnection.visible(profile: Int, account: Int) =
        execute("INSERT INTO account_visible VALUES (?, ?)", idBytes(profile), idBytes(account))

    private suspend fun ids(replica: Replica, sql: String): List<String> = replica.read { db ->
        db.rows(sql) { if (it.isNull(0)) "-" else Uid.text(it.getBlob(0)) }
    }

    @Test
    fun switchingProfilesChangesWhomTheViewsShow() = runBlocking {
        val replica = household()
        replica.profile = uid(1)
        assertEquals(
            listOf(uid(1), uid(3), uid(9)),
            ids(replica, "SELECT id FROM account_card ORDER BY id"),
        )
        assertEquals(listOf(uid(9)), ids(replica, "SELECT b_id FROM friendship"))
        assertEquals(listOf(uid(9)), ids(replica, "SELECT id FROM friend_card"))
        assertEquals(
            listOf(uid(8)),
            ids(replica, "SELECT id FROM household WHERE id = ${sqlId(8)}"),
        )
        assertEquals(
            listOf(uid(3), uid(9)),
            ids(replica, "SELECT account_id FROM account_visible ORDER BY account_id"),
        )

        replica.profile = uid(3)
        assertEquals(
            listOf(uid(1), uid(3)),
            ids(replica, "SELECT id FROM account_card ORDER BY id"),
        )
        assertEquals(emptyList<String>(), ids(replica, "SELECT b_id FROM friendship"))
        assertEquals(emptyList<String>(), ids(replica, "SELECT id FROM friend_card"))
        assertEquals(emptyList<String>(), ids(replica, "SELECT account_id FROM household_member"))
        assertEquals(
            emptyList<String>(),
            ids(replica, "SELECT id FROM household WHERE id = ${sqlId(8)}"),
        )
        assertEquals(emptyList<String>(), ids(replica, "SELECT id FROM friend_request_in"))
        assertEquals(listOf(uid(1)), ids(replica, "SELECT account_id FROM account_visible"))
        assertEquals(listOf(uid(1)), ids(replica, "SELECT account_id FROM playlist_share"))
        assertEquals(
            emptyList<String>(),
            ids(replica, "SELECT account_id FROM membership WHERE household_id = ${sqlId(8)}"),
        )
    }

    @Test
    fun theIdsOfPeopleTheProfileMayNotSeeAreBlank() = runBlocking {
        val replica = household()
        replica.profile = uid(3)
        assertEquals(
            listOf("-", "-", "-", uid(0)),
            replica
                .read { db ->
                    db.rows("SELECT owner_id, created_by, modified_by, account_id FROM playlist") {
                        (0..3).map { i -> if (it.isNull(i)) "-" else Uid.text(it.getBlob(i)) }
                    }
                }
                .single(),
        )
        replica.profile = uid(1)
        assertEquals(
            listOf(uid(9), uid(9), uid(9), uid(9)),
            replica
                .read { db ->
                    db.rows("SELECT owner_id, created_by, modified_by, account_id FROM playlist") {
                        (0..3).map { i -> if (it.isNull(i)) "-" else Uid.text(it.getBlob(i)) }
                    }
                }
                .single(),
        )
        assertEquals(
            listOf(uid(9)),
            ids(replica, "SELECT adult_id FROM household WHERE id = ${sqlId(8)}"),
        )
    }

    @Test
    fun withNoProfileChosenOnlyTheHouseholdsOwnProfilesShow() = runBlocking {
        val replica = household()
        assertEquals(listOf(uid(1), uid(3)), ids(replica, "SELECT id FROM account ORDER BY id"))
        assertEquals(
            listOf(uid(1), uid(3)),
            ids(replica, "SELECT id FROM account_card ORDER BY id"),
        )
        assertEquals(emptyList<String>(), ids(replica, "SELECT account_id FROM account_visible"))
    }

    @Test
    fun theActiveProfilesOwnWritesReachTheRowsBehindTheViews() = runBlocking {
        val replica = household()
        replica.profile = uid(1)
        replica.write { db ->
            db.execute("UPDATE account_card SET color = 'teal' WHERE id = ?", idBytes(1))
            db.execute("DELETE FROM friendship WHERE a_id = ?", idBytes(1))
            db.execute(
                "INSERT OR IGNORE INTO friend_request_decline VALUES (?, ?, 5)",
                idBytes(1),
                idBytes(50),
            )
        }
        assertEquals(
            listOf("teal"),
            replica.read { db ->
                db.rows("SELECT color FROM account_card WHERE id = ?", idBytes(1)) { it.getText(0) }
            },
        )
        assertEquals(emptyList<String>(), ids(replica, "SELECT a_id FROM friendship"))
        assertEquals(
            listOf(uid(50)),
            ids(replica, "SELECT request_id FROM friend_request_decline"),
        )
        // A write that leaves a blanked id alone keeps the id behind it.
        replica.profile = uid(3)
        replica.write { db -> db.execute("UPDATE playlist SET name = 'Renamed'") }
        replica.profile = uid(1)
        assertEquals(listOf(uid(9)), ids(replica, "SELECT owner_id FROM playlist"))
    }

    @Test
    fun aReopenedReplicaShowsPeopleOnlyThroughTheViews() = runBlocking {
        household().close()
        val replica = fixture.open()
        replica.profile = uid(3)
        assertEquals(emptyList<String>(), ids(replica, "SELECT id FROM friend_card"))
        assertArrayEquals(
            idBytes(3),
            replica
                .read { db ->
                    db.rows("SELECT id FROM account WHERE id = ?", idBytes(3)) { it.getBlob(0) }
                }
                .single(),
        )
        assertNull(
            replica
                .read { db -> db.rows("SELECT owner_id FROM playlist") { it.value(0) } }
                .single(),
        )
    }
}
