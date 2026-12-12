package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.awaitCancellation

/*
 * Station rows of sync schema 1, instants as ISO 8601 text.
 */

/**
 * A station of [owner]'s on its own playlist, of the same id plus 100, of [kind]; [days] are
 * time.Weekday numbers, Sunday 0, and [times] minutes of the day, each range's id the station's
 * times ten plus its index. Its household is the owner's, as the server ships it, or [household]
 * for an owner the replica lacks. A null [owner] is one the household may not see: owner_id and
 * owner_household_id NULL, account_id and household_id the placeholder uid(0).
 */
fun SQLiteConnection.station(
    id: Int,
    name: String,
    owner: Int? = 1,
    kind: String = "movies",
    visibility: String = "household",
    timing: String = "hour",
    shuffled: Boolean = false,
    rating: String? = null,
    days: List<Int> = emptyList(),
    times: List<Pair<Int, Int>> = emptyList(),
    created: String = "2026-01-01T00:00:00Z",
    updated: String = "2026-01-02T00:00:00Z",
    household: Int? = null,
) {
    execute(
        "INSERT INTO playlist(id, account_id, owner_id, name, kind, created_at, modified_at, " +
            "station_owned) VALUES (?1, COALESCE(?2, ?5), ?2, ?3, ?4, 0, 0, 1)",
        idBytes(id + 100),
        owner?.let(::idBytes),
        name,
        kind,
        idBytes(0),
    )
    execute(
        "INSERT INTO station(id, account_id, owner_id, playlist_id, name, shuffled, visibility, " +
            "rating, loop, created_at, modified_at, timing, owner_household_id) VALUES (?1, " +
            "COALESCE(?2, ?12), ?2, ?3, ?4, ?5, ?6, ?7, 0, ?8, ?9, ?10, CASE WHEN ?2 IS NOT NULL " +
            "THEN COALESCE(?11, (SELECT household_id FROM account WHERE id = ?2)) END)",
        idBytes(id),
        owner?.let(::idBytes),
        idBytes(id + 100),
        name,
        shuffled,
        visibility,
        rating,
        ms(created),
        ms(updated),
        timing,
        household?.let(::idBytes),
        idBytes(0),
    )
    execute(
        "UPDATE station SET household_id = COALESCE(owner_household_id, ?) WHERE id = ?",
        idBytes(0),
        idBytes(id),
    )
    for (day in days) execute(
        "INSERT INTO station_day(station_id, weekday) VALUES (?, ?)",
        idBytes(id),
        day,
    )
    times.forEachIndexed { index, (from, to) ->
        execute(
            "INSERT INTO station_time(id, station_id, from_minute, to_minute) VALUES (?, ?, ?, ?)",
            idBytes(id * 10 + index),
            idBytes(id),
            from,
            to,
        )
    }
}

/** Its edition is the item's id times ten unless given. */
fun SQLiteConnection.program(
    id: Int,
    station: Int,
    item: Int,
    edition: Int? = null,
    starts: String,
    ends: String,
) =
    execute(
        "INSERT INTO station_program(id, station_id, item_id, edition_id, loop, position, " +
            "starts_at, ends_at) VALUES (?, ?, ?, ?, 0, 0, ?, ?)",
        idBytes(id),
        idBytes(station),
        idBytes(item),
        idBytes(edition ?: (item * 10)),
        ms(starts),
        ms(ends),
    )

/** An entry of the station's playlist, which its kid filter and cover read. */
fun SQLiteConnection.entry(id: Int, station: Int, item: Int) =
    execute(
        "INSERT INTO playlist_entry(id, playlist_id, item_id, rank, added_at) VALUES (?, ?, ?, ?, 0)",
        idBytes(id),
        idBytes(station + 100),
        idBytes(item),
        "a$id",
    )

/** An edition of [item] with one file, long [runtime] or, without it, as long as the file. */
fun SQLiteConnection.cut(
    id: Int,
    item: Int,
    tag: String? = null,
    runtime: Long? = null,
    fileMs: Long = 6_000_000,
) {
    execute(
        "INSERT INTO edition(id, item_id, tag, runtime_ms) VALUES (?, ?, ?, ?)",
        idBytes(id),
        idBytes(item),
        tag,
        runtime,
    )
    execute(
        "INSERT INTO media_file(id, size_bytes, container, duration_ms, bitrate) " +
            "VALUES (?, 1000, 'mkv', ?, 0)",
        idBytes(id + 5000),
        fileMs,
    )
    execute(
        "INSERT INTO edition_file(edition_id, media_file_id) VALUES (?, ?)",
        idBytes(id),
        idBytes(id + 5000),
    )
}

fun SQLiteConnection.stationCover(id: Int, station: Int, item: Int?) =
    execute(
        "INSERT INTO cover(id, station_id, item_id, backdrop, created_at) VALUES (?, ?, ?, 0, 0)",
        idBytes(id),
        idBytes(station),
        item?.let(::idBytes),
    )

/** A model over [replica], as [profile] sees it at [now] in UTC, its queue never flushed here. */
fun stationsModel(
    replica: Replica,
    profile: Int = 1,
    server: FakeServer = FakeServer(),
    now: String = "2026-11-15T15:12:00Z",
    zone: ZoneId = ZoneOffset.UTC,
    sleep: suspend (Instant) -> Unit = { awaitCancellation() },
): StationsModel {
    replica.profile = uid(profile)
    val queue = ActionQueue(replica, server.api(), debounce = { awaitCancellation() })
    return StationsModel(
        server.api(),
        replica,
        queue,
        uid(profile),
        now = { Instant.parse(now) },
        zone = { zone },
        sleep = sleep,
    )
}

/**
 * At 15:12 UTC on Sunday 15 November 2026. Avery (1) and Robin (2) are adults of household 7, Kit
 * (3) a kid to PG and TV-Y7, Jo (4) hides kids' content, Remy (5) an adult of household 9 whom only
 * Robin sees, as a friend. The Big Screen (5) is Avery's, shuffled, on Mondays and Fridays, with
 * The Lantern Keeper on; Robin's Creature Double (7) is private and Attic Tunes (8) plays a song;
 * Remy's Neighbors (9) is his household's, Zebra (10) the server's, off schedule; Avery's Yard (11)
 * is continuous and empty.
 */
suspend fun ReplicaFixture.stationHousehold(rows: (SQLiteConnection) -> Unit = {}): Replica =
    v1 { db ->
        db.account(1, "Avery")
        db.account(2, "Robin")
        db.account(3, "Kit", kind = "kid", movies = "PG", tv = "TV-Y7")
        db.account(4, "Jo", hidingKids = true)
        db.account(5, "Remy")
        db.execute("UPDATE account SET household_id = ? WHERE id = ?", idBytes(9), idBytes(5))
        for ((n, name) in listOf(1 to "Avery", 2 to "Robin", 3 to "Kit", 4 to "Jo")) {
            db.card(n, name, household = 7)
            for (other in 1..4) if (other != n) db.visible(n, other)
        }
        db.card(5, "Remy", household = 9)
        db.visible(2, 5)
        db.item(20, "movie", "The Lantern Keeper", rating = "PG-13")
        db.item(21, "movie", "Salt and Ember", rating = "PG")
        db.item(22, "movie", "Moon Pie", rating = "G")
        db.item(90, "show", "Pocket Dragons", rating = "TV-Y7")
        db.item(91, "season", "Season 2", parent = 90, season = 2)
        db.item(23, "episode", "Hatchlings", parent = 91, season = 2, episode = 5)
        db.library(3, "music")
        db.item(40, "artist", "Radiohead", library = 3)
        db.item(50, "album", "In Rainbows", parent = 40, year = 2007, library = 3)
        db.item(30, "song", "Paper Lanterns", parent = 50, library = 3)
        db.execute(
            "UPDATE item SET disc_number = 1, track_number = 4, explicit = 0 WHERE id = ?",
            idBytes(30),
        )
        db.cut(300, item = 30, fileMs = 240_000)
        db.execute(
            "INSERT INTO track(id, media_file_id, stream_index, kind, codec) VALUES (?, ?, 0, 'audio', ?)",
            idBytes(1),
            idBytes(5300),
            "flac",
        )
        db.station(
            5,
            "The Big Screen",
            shuffled = true,
            rating = "PG-13",
            days = listOf(5, 1),
            times = listOf(1320 to 120, 600 to 660),
        )
        db.entry(1, station = 5, item = 20)
        db.entry(2, station = 5, item = 21)
        db.stationCover(77, station = 5, item = null)
        db.program(19, 5, 21, starts = "2026-11-15T12:00:00Z", ends = "2026-11-15T13:52:00Z")
        db.program(20, 5, 20, starts = "2026-11-15T14:00:00Z", ends = "2026-11-15T15:52:00Z")
        db.program(21, 5, 21, starts = "2026-11-15T16:00:00Z", ends = "2026-11-15T18:18:00Z")
        db.program(23, 5, 23, starts = "2026-11-15T18:30:00Z", ends = "2026-11-15T19:00:00Z")
        db.program(22, 5, 22, starts = "2026-11-15T19:00:00Z", ends = "2026-11-15T20:30:00Z")
        db.station(7, "creature Double", owner = 2, visibility = "private")
        db.station(8, "attic Tunes", owner = 2, kind = "music", timing = "continuous")
        db.program(30, 8, 30, starts = "2026-11-15T15:10:00Z", ends = "2026-11-15T15:14:00Z")
        db.station(9, "Neighbors", owner = 5)
        db.station(
            10,
            "Zebra",
            owner = 5,
            kind = "tv",
            visibility = "server",
            times = listOf(1200 to 1260),
        )
        db.station(11, "Yard", visibility = "private")
        rows(db)
    }
