package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import enterprises.legitimate.rabbitears.api.models.PlaylistKind
import enterprises.legitimate.rabbitears.api.models.Station
import enterprises.legitimate.rabbitears.api.models.StationInput
import enterprises.legitimate.rabbitears.api.models.StationOrder
import enterprises.legitimate.rabbitears.api.models.StationTiming
import enterprises.legitimate.rabbitears.api.models.StationVisibility
import enterprises.legitimate.rabbitears.api.models.SyncTouched

/*
 * Station writes, each applied to the replica as the server's station repository stores it and
 * queued for replay.
 */

/**
 * createStation of a station on a playlist of its own, [ownPlaylist]: the playlist, the station,
 * its days and ranges, as the server writes them. [input] names the kind, and each range its id.
 * The programs, loop and rating the server makes as it schedules arrive by sync.
 */
suspend fun ActionQueue.createStation(
    id: String,
    ownPlaylist: String,
    input: StationInput,
    profileId: String,
) {
    val sent = input.copy(id = id, ownPlaylistId = ownPlaylist, playlistId = null)
    val kind =
        sent.kind?.takeIf { it != PlaylistKind.unknown_default_open_api }
            ?: throw AppError("A station needs a kind.")
    val timing =
        sent.timing?.takeIf { it != StationTiming.unknown_default_open_api }
            ?: Stations.timing(kind)
            ?: throw AppError("A station needs a timing.")
    val (days, times) = schedule(sent)
    act(
        "createStation",
        profileId,
        listOf(touchedRow("playlist", ownPlaylist), touchedRow("station", id)) +
            touching(id, days, times.map { it.id }),
        call = { stations.createStation(sent) },
        apply = { db, ms ->
            db.execute(
                "INSERT INTO playlist(id, account_id, owner_id, name, kind, created_at, modified_at, " +
                    "created_by, modified_by, station_owned) VALUES (?1, ?2, ?2, ?3, ?4, ?5, ?5, ?2, ?2, 1)",
                bytes(ownPlaylist),
                bytes(profileId),
                sent.name,
                kind.value,
                ms,
            )
            db.execute(
                "INSERT INTO station(id, account_id, owner_id, playlist_id, name, shuffled, " +
                    "visibility, created_at, modified_at, created_by, modified_by, timing, " +
                    "household_id, owner_household_id) " +
                    "VALUES (?1, ?2, ?2, ?3, ?4, ?5, ?6, ?7, ?7, ?2, ?2, ?8, " +
                    "(SELECT household_id FROM account WHERE id = ?2), " +
                    "(SELECT household_id FROM account WHERE id = ?2))",
                bytes(id),
                bytes(profileId),
                bytes(ownPlaylist),
                sent.name,
                sent.order == StationOrder.random,
                sent.visibility?.value ?: StationVisibility.`private`.value,
                ms,
                timing.value,
            )
            write(db, id, days, times)
        },
    )
}

/**
 * replaceStation: the station and its days and ranges as the server rewrites them, [stored] being
 * the station as it stood, whose days and ranges go. A visibility or timing the input leaves out
 * stays.
 */
suspend fun ActionQueue.replaceStation(
    id: String,
    input: StationInput,
    stored: Station?,
    profileId: String,
) {
    val sent = input.copy(id = null, ownPlaylistId = null)
    val (days, times) = schedule(sent)
    val oldDays = stored?.days.orEmpty().map { StationRows.weekdays.indexOf(it) }.filter { it >= 0 }
    val newTimes = times.map { it.id }
    val oldTimes = stored?.times.orEmpty().mapNotNull { it.id }.filter { it !in newTimes }
    act(
        "replaceStation",
        profileId,
        listOf(touchedRow("station", id)) +
            touching(id, (days + oldDays).toSortedSet().toList(), newTimes + oldTimes),
        call = { stations.replaceStation(stationId = id, stationInput = sent) },
        apply = { db, ms ->
            db.execute(
                "UPDATE station SET name = ?, shuffled = ?, visibility = COALESCE(?, visibility), " +
                    "timing = COALESCE(?, timing), modified_at = ?, modified_by = ? WHERE id = ?",
                sent.name,
                sent.order == StationOrder.random,
                sent.visibility?.value,
                sent.timing?.value,
                ms,
                bytes(profileId),
                bytes(id),
            )
            db.execute("DELETE FROM station_day WHERE station_id = ?", bytes(id))
            db.execute("DELETE FROM station_time WHERE station_id = ?", bytes(id))
            write(db, id, days, times)
        },
    )
}

/**
 * deleteStation. Only the station row goes at once: no read reaches its days, times, programs or
 * own playlist without it, and catch-up tombstones them once the server has deleted them.
 */
suspend fun ActionQueue.deleteStation(id: String, profileId: String) =
    act(
        "deleteStation",
        profileId,
        listOf(touchedRow("station", id)),
        call = { stations.deleteStation(id) },
        apply = { db, _ -> db.execute("DELETE FROM station WHERE id = ?", bytes(id)) },
    )

/**
 * rescheduleStation. Only the server builds a schedule, so nothing changes here; the new programs
 * arrive by sync.
 */
suspend fun ActionQueue.rescheduleStation(id: String, profileId: String) =
    act(
        "rescheduleStation",
        profileId,
        listOf(touchedRow("station", id)),
        call = { stations.rescheduleStation(id) },
        apply = { _, _ -> },
    )

private class StationTime(val id: String, val from: Int, val to: Int)

/**
 * The input's days as time.Weekday numbers, once each, and its ranges in minutes; a range without
 * an id is a caller's bug and is left out.
 */
private fun schedule(input: StationInput): Pair<List<Int>, List<StationTime>> {
    val days =
        input.days
            .orEmpty()
            .map { StationRows.weekdays.indexOf(it) }
            .filter { it >= 0 }
            .distinct()
            .sorted()
    val times =
        input.times.orEmpty().mapNotNull { range ->
            range.id?.let {
                StationTime(it, StationRows.minutes(range.from), StationRows.minutes(range.to))
            }
        }
    return days to times
}

private fun touching(station: String, days: List<Int>, times: List<String>): List<SyncTouched> =
    days.map { touchedRow("station_day", station, it.toLong()) } +
        times.map { touchedRow("station_time", it) }

private fun write(
    db: SQLiteConnection,
    station: String,
    days: List<Int>,
    times: List<StationTime>,
) {
    for (day in days) {
        db.execute(
            "INSERT INTO station_day(station_id, weekday) VALUES (?, ?)",
            bytes(station),
            day,
        )
    }
    for (range in times) {
        db.execute(
            "INSERT INTO station_time(id, station_id, from_minute, to_minute) VALUES (?, ?, ?, ?)",
            bytes(range.id),
            bytes(station),
            range.from,
            range.to,
        )
    }
}

/** An id as the replica stores it. */
private fun bytes(text: String): ByteArray =
    Uid.bytes(text) ?: throw ActionQueue.Failure.Unsendable("an id $text")
