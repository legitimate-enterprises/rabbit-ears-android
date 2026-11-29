package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class ReplicaSearchTest {
    private val db: SQLiteConnection =
        ReplicaFixture.driver.open(":memory:").also { it.script(SyncFixture.schema) }

    @After fun tearDown() = db.close()

    private fun item(
        n: Int,
        kind: String,
        parsed: String,
        shown: String? = null,
        season: Int? = null,
        episode: Int? = null,
    ) {
        db.execute(
            "INSERT INTO item(id, kind, parsed_title, season_number, episode_number) VALUES (?, ?, ?, ?, ?)",
            idBytes(n),
            kind,
            parsed,
            season,
            episode,
        )
        if (shown != null)
            db.execute(
                "INSERT INTO item_metadata(item_id, source, title) VALUES (?, 'remote', ?)",
                idBytes(n),
                shown,
            )
    }

    private fun items(query: String) = ReplicaSearch.items(query, db)

    private fun ids(vararg n: Int) = n.map(::uid)

    @Test
    fun anyPartOfATitleMatchesAndTitlesStartingWithTheQueryComeFirst() {
        item(1, "movie", "The Antenna")
        item(2, "movie", "antenna two")
        item(3, "show", "Bunny")
        item(4, "movie", "Zebra", shown = "Antenna Rising")
        item(5, "movie", "Ant Farm")
        item(6, "movie", "Plantation")
        ReplicaSearch.build(db)

        assertEquals(
            "prefixes by title shown, then the rest by title shown",
            ids(5, 4, 2, 6, 1),
            items("ant"),
        )
        assertEquals(ids(4, 2, 1), items("tenn"))
        assertEquals(ids(3), items("unn"))
    }

    @Test
    fun matchingIgnoresCase() {
        item(1, "movie", "Antenna")
        item(2, "show", "Bunny", shown = "WAVELENGTH")
        ReplicaSearch.build(db)

        assertEquals(ids(1), items("ANTENNA"))
        assertEquals(ids(2), items("wavel"))
    }

    @Test
    fun aQueryShorterThanThreeCharactersStillFindsSubstrings() {
        item(1, "movie", "Antenna")
        item(2, "movie", "Xen")
        item(3, "movie", "Bunny")
        ReplicaSearch.build(db)

        assertEquals(ids(1, 2), items("en"))
        assertEquals(ids(2), items("X"))
    }

    @Test
    fun episodesMatchByShownTitleOnlyAndOtherKindsNever() {
        item(1, "episode", "Antenna", shown = "Pilot", season = 1, episode = 2)
        item(2, "episode", "Antenna", shown = "Pilot Light", season = 1, episode = 1)
        item(3, "season", "Pilot Season")
        item(4, "song", "Pilot Song")
        ReplicaSearch.build(db)

        assertEquals(emptyList<String>(), items("Antenna"))
        assertEquals("by title, then season and episode", ids(2, 1), items("pilot"))
    }

    @Test
    fun peopleMatchByNameWithPrefixesFirst() {
        db.execute(
            "INSERT INTO person(id, name) VALUES (?, 'Sam Antonio'), (?, 'antonia'), (?, 'Bo')",
            idBytes(1),
            idBytes(2),
            idBytes(3),
        )
        ReplicaSearch.build(db)

        assertEquals(ids(2, 1), ReplicaSearch.people("anto", db))
    }

    @Test
    fun aQuoteInTheQueryIsMatchedAsText() {
        item(1, "movie", "Say \"Antenna\" Twice")
        ReplicaSearch.build(db)

        assertEquals(ids(1), items("\"Antenna\""))
    }

    @Test
    fun updateReindexesChangedAndDeletedRows() {
        item(1, "movie", "Antenna")
        item(2, "movie", "Bunny")
        db.execute("INSERT INTO person(id, name) VALUES (${sqlId(7)}, 'Sam')")
        ReplicaSearch.build(db)
        db.execute("UPDATE item SET parsed_title = 'Cable' WHERE id = ${sqlId(1)}")
        db.execute(
            "INSERT INTO item_metadata(item_id, source, title) VALUES (?, 'remote', 'Cabled')",
            idBytes(2),
        )
        db.execute(
            "INSERT INTO item(id, kind, parsed_title) VALUES (${sqlId(3)}, 'movie', 'Cables')",
        )
        db.execute("UPDATE person SET name = 'Robin' WHERE id = ${sqlId(7)}")
        assertEquals(
            "the index, not the tables, finds candidates",
            emptyList<String>(),
            items("cab"),
        )

        db.execute("DELETE FROM item WHERE id = ${sqlId(3)}")
        ReplicaSearch.update(
            db,
            mapOf(
                "item" to listOf(idBytes(1), idBytes(3)),
                "item_metadata" to listOf(idBytes(2)),
                "person" to listOf(idBytes(7)),
            ),
        )

        assertEquals(ids(1, 2), items("cab"))
        assertEquals(emptyList<String>(), items("ant"))
        assertEquals(ids(7), ReplicaSearch.people("rob", db))
    }

    @Test
    fun oneApplyReindexesMoreChangedRowsThanOneStatementTakes() {
        val n = (1..1_200).toList()
        for (i in n) db.execute(
            "INSERT INTO item(id, kind, parsed_title) VALUES (?, 'movie', 'Antenna')",
            idBytes(i),
        )
        ReplicaSearch.build(db)
        db.execute("UPDATE item SET parsed_title = 'Cable'")
        ReplicaSearch.update(db, mapOf("item" to n.map(::idBytes)))

        assertEquals(1_200, items("cable").size)
        assertEquals(emptyList<String>(), items("antenna"))
    }

    @Test
    fun aChangedServerSettingReindexesEveryTitle() {
        item(1, "movie", "Antenna", shown = "Cable")
        ReplicaSearch.build(db)
        db.execute("UPDATE server_info SET metadata_mode = 'local'")

        ReplicaSearch.update(db, mapOf("server_info" to listOf(1L)))

        assertEquals(
            "item_shown no longer shows the remote title",
            emptyList<String>(),
            items("cable"),
        )
        assertEquals(ids(1), items("antenna"))
    }
}
