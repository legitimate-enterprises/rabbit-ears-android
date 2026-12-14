package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import enterprises.legitimate.rabbitears.api.models.MusicSong
import enterprises.legitimate.rabbitears.api.models.PlaylistEntryKind
import enterprises.legitimate.rabbitears.api.models.PlaylistKind
import enterprises.legitimate.rabbitears.api.models.Station
import enterprises.legitimate.rabbitears.api.models.StationOnAir
import enterprises.legitimate.rabbitears.api.models.StationOrder
import enterprises.legitimate.rabbitears.api.models.StationProgram
import enterprises.legitimate.rabbitears.api.models.StationStatus
import enterprises.legitimate.rabbitears.api.models.StationTimeRange
import enterprises.legitimate.rabbitears.api.models.StationTiming
import enterprises.legitimate.rabbitears.api.models.StationVisibility
import enterprises.legitimate.rabbitears.api.models.Weekday
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.Locale

/**
 * Stations and their programs from the replica, as getStation, listStations and listStationSchedule
 * answer them for one profile. Days and time ranges are read in [ZoneId] zone, the server's, as it
 * reads them.
 */
object StationRows {
    /**
     * The stations [profile] may see, by name, of one [kind] or any, or the one [id], as the
     * server's profile_station lists them.
     */
    fun stations(
        db: SQLiteConnection,
        profile: String,
        kind: PlaylistKind? = null,
        id: String? = null,
        now: Instant,
        zone: ZoneId,
    ): List<Station> {
        val rows =
            db.rows(
                "SELECT s.id, s.owner_id = ?1 AS mine, s.owner_id, s.owner_household_id, s.playlist_id, p.kind, s.name, " +
                    "s.shuffled, s.visibility, s.timing, s.rating, s.created_at, s.modified_at, " +
                    "s.created_by, s.modified_by, " +
                    "EXISTS (SELECT 1 FROM smart_list l WHERE l.playlist_id = s.playlist_id) AS smart " +
                    "$SEEN AND (?3 IS NULL OR p.kind = ?3) ORDER BY s.name COLLATE NOCASE, s.id",
                ReplicaRows.id(profile),
                id?.let(ReplicaRows::id),
                kind?.value,
            ) {
                it.row()
            }
        return rows.mapNotNull { station(it, db, profile, now, zone) }
    }

    /**
     * The programs overlapping [day] in [zone] that [profile] may see, by start; null when it may
     * not see the station.
     */
    fun schedule(
        db: SQLiteConnection,
        station: String,
        profile: String,
        day: LocalDate,
        zone: ZoneId,
    ): List<StationProgram>? {
        val seen =
            db.rows(
                "SELECT EXISTS (SELECT 1 $SEEN)",
                ReplicaRows.id(profile),
                ReplicaRows.id(station),
            ) {
                it.getLong(0)
            }
        if (seen.single() != 1L) return null
        val from = day.atStartOfDay(zone).toInstant()
        val to = day.plusDays(1).atStartOfDay(zone).toInstant()
        return programs(
            db,
            station,
            profile,
            "sp.ends_at > ?3 AND sp.starts_at < ?4 ORDER BY sp.starts_at, sp.id",
            millis(from),
            millis(to),
        )
    }

    /** Binds ?1 the profile and ?2 the station's id (NULL for every station). */
    private const val SEEN =
        "FROM station s JOIN playlist p ON p.id = s.playlist_id WHERE (?2 IS NULL OR s.id = ?2) " +
            "AND s.id IN (SELECT station_id FROM profile_station WHERE account_id = ?1)"

    /** time.Weekday's order, as station_day numbers the days. */
    val weekdays =
        listOf(
            Weekday.sunday,
            Weekday.monday,
            Weekday.tuesday,
            Weekday.wednesday,
            Weekday.thursday,
            Weekday.friday,
            Weekday.saturday,
        )

    private fun station(
        row: Map<String, Any?>,
        db: SQLiteConnection,
        profile: String,
        now: Instant,
        zone: ZoneId,
    ): Station? {
        val id = Uid.text(row["id"] as ByteArray)
        val kind = PlaylistKind.entries.firstOrNull { it.value == row["kind"] } ?: return null
        val visibility =
            StationVisibility.entries.firstOrNull { it.value == row["visibility"] } ?: return null
        val timing = StationTiming.entries.firstOrNull { it.value == row["timing"] } ?: return null
        val key = ReplicaRows.id(id)
        val days =
            db.rows("SELECT weekday FROM station_day WHERE station_id = ? ORDER BY weekday", key) {
                it.getLong(0).toInt()
            }
        val times =
            db.rows(
                "SELECT id, from_minute, to_minute FROM station_time WHERE station_id = ? " +
                    "ORDER BY from_minute, to_minute, id",
                key,
            ) {
                Triple(Uid.text(it.getBlob(0)), it.getLong(1).toInt(), it.getLong(2).toInt())
            }
        // A cover of a title shows while the title is in the station's playlist and the profile may
        // see it.
        val cover =
            db.rows(
                    "SELECT c.id FROM cover c WHERE c.station_id = ?1 AND (c.item_id IS NULL " +
                        "OR EXISTS (SELECT 1 FROM playlist_entry e WHERE e.playlist_id = ?2 " +
                        "AND e.item_id = c.item_id) " +
                        "AND EXISTS (SELECT 1 FROM profile_item v WHERE v.account_id = ?3 " +
                        "AND v.item_id = c.item_id))",
                    key,
                    row["playlist_id"],
                    ReplicaRows.id(profile),
                ) {
                    Uid.text(it.getBlob(0))
                }
                .firstOrNull()
        val rating = row["rating"] as String?
        val owner = row["owner_id"] as ByteArray?
        return Station(
            id = id,
            name = row["name"] as String,
            kind = kind,
            mine = row["mine"] == 1L,
            // Deprecated for `mine`; the people view blanks an owner the profile may not see.
            ownerId = owner?.let(Uid::text) ?: PlaylistRows.NOBODY,
            householdId =
                (row["owner_household_id"] as ByteArray?)?.takeIf { owner != null }?.let(Uid::text)
                    ?: PlaylistRows.NOBODY,
            playlistId = Uid.text(row["playlist_id"] as ByteArray),
            order = if (row["shuffled"] == 1L) StationOrder.random else StationOrder.playlist,
            visibility = visibility,
            timing = timing,
            days = days.mapNotNull { weekdays.getOrNull(it) },
            times =
                times.map { (range, from, to) -> StationTimeRange(clock(from), clock(to), range) },
            onAir =
                onAir(
                    db,
                    id,
                    profile,
                    open(days, times.map { (_, from, to) -> from to to }, now, zone),
                    now,
                ),
            createdAt = ReplicaRows.instant(row["created_at"] as Long),
            modifiedAt = ReplicaRows.instant(row["modified_at"] as Long),
            smart = row["smart"] == 1L,
            rating = rating?.takeIf { it.isNotEmpty() },
            imageUrl = cover?.let { "/api/v2/stations/$id/image?v=$it" },
            createdBy = (row["created_by"] as ByteArray?)?.let(Uid::text),
            modifiedBy = (row["modified_by"] as ByteArray?)?.let(Uid::text),
        )
    }

    /**
     * StationService.OnAir: what is on and the ten after it, of what the profile may see; with
     * nothing on, [open] tells a gap from off schedule.
     */
    private fun onAir(
        db: SQLiteConnection,
        station: String,
        profile: String,
        open: Boolean,
        now: Instant,
    ): StationOnAir {
        val at = millis(now)
        val on =
            programs(
                    db,
                    station,
                    profile,
                    "sp.starts_at <= ?3 AND sp.ends_at > ?3 ORDER BY sp.starts_at DESC LIMIT 1",
                    at,
                )
                .firstOrNull()
        val upNext =
            programs(db, station, profile, "sp.starts_at > ?3 ORDER BY sp.starts_at LIMIT 10", at)
        val status =
            when {
                on != null -> StationStatus.on_air
                open -> StationStatus.between_programs
                else -> StationStatus.off_schedule
            }
        return StationOnAir(
            status = status,
            upNext = upNext,
            now = on,
            positionMs = on?.let { at - it.startsAt.toInstant().toEpochMilli() },
            next = upNext.firstOrNull(),
        )
    }

    /**
     * station.Schedule.Open: inside a window of the days and ranges, where no days is every day, no
     * ranges all day, and a range ending at or before its start runs past midnight from the day it
     * starts on.
     */
    fun open(days: List<Int>, times: List<Pair<Int, Int>>, now: Instant, zone: ZoneId): Boolean {
        if (days.isEmpty() && times.isEmpty()) return true
        val ranges = times.ifEmpty { listOf(0 to 0) }
        val today = now.atZone(zone).toLocalDate()
        fun on(offset: Long, minute: Int) =
            today
                .plusDays(offset)
                .atStartOfDay()
                .plusMinutes(minute.toLong())
                .atZone(zone)
                .toInstant()
        // Yesterday's ranges may run into today; later days open after now.
        for (offset in -1L..0L) {
            val weekday = today.plusDays(offset).dayOfWeek.value % 7
            if (days.isNotEmpty() && weekday !in days) continue
            for ((from, to) in ranges) {
                val start = on(offset, from)
                val end = on(if (to <= from) offset + 1 else offset, to)
                if (start <= now && now < end) return true
            }
        }
        return false
    }

    /**
     * The station's programs the profile may see that [condition] keeps, in its order, each filled
     * as a play-order row is. Binds ?1 the station, ?2 the profile and ?3 on [arguments].
     */
    private fun programs(
        db: SQLiteConnection,
        station: String,
        profile: String,
        condition: String,
        vararg arguments: Any?,
    ): List<StationProgram> {
        val rows =
            db.rows(
                "SELECT sp.item_id, sp.edition_id, sp.starts_at, sp.ends_at, i.kind, " +
                    "CASE WHEN i.kind IN ('season', 'episode') THEN (SELECT CASE WHEN up.kind = 'season' " +
                    "THEN up.parent_id ELSE up.id END FROM item up WHERE up.id = i.parent_id) END AS show_id " +
                    "FROM station_program sp JOIN item i ON i.id = sp.item_id " +
                    "WHERE sp.station_id = ?1 " +
                    "AND sp.item_id IN (SELECT item_id FROM profile_item WHERE account_id = ?2) AND $condition",
                ReplicaRows.id(station),
                ReplicaRows.id(profile),
                *arguments,
            ) {
                it.row()
            }
        fun text(value: Any?) = (value as ByteArray?)?.let(Uid::text)
        val films = rows.filter { it["kind"] != "song" && it["kind"] != "video" }
        val ids = films.map { text(it["item_id"])!! } + films.mapNotNull { text(it["show_id"]) }
        val items = ReplicaRows.items(db, ids, profile).associateBy { it.id }
        val songs =
            songs(db, profile, rows.filter { it["kind"] == "song" }.map { text(it["item_id"])!! })
        val videos =
            YouTubeRows.videos(
                db,
                profile,
                rows.filter { it["kind"] == "video" }.map { text(it["item_id"])!! },
            )
        return rows.mapNotNull { row ->
            val kind =
                PlaylistEntryKind.entries.firstOrNull { it.value == row["kind"] }
                    ?: return@mapNotNull null
            val item = text(row["item_id"])!!
            val edition = text(row["edition_id"])!!
            val starts = row["starts_at"] as Long
            val ends = row["ends_at"] as Long
            val program =
                StationProgram(
                    itemId = item,
                    editionId = edition,
                    kind = kind,
                    startsAt = ReplicaRows.instant(starts),
                    endsAt = ReplicaRows.instant(ends),
                    durationMs = ends - starts,
                    editionName =
                        Editions.name(
                            row["edition_id"] as ByteArray,
                            row["item_id"] as ByteArray,
                            db,
                        ),
                )
            if (kind == PlaylistEntryKind.song)
                program.copy(song = songs[item] ?: return@mapNotNull null)
            else if (kind == PlaylistEntryKind.video)
                program.copy(video = videos[item] ?: return@mapNotNull null)
            else
                program.copy(
                    item = items[item] ?: return@mapNotNull null,
                    show = text(row["show_id"])?.let { items[it] },
                )
        }
    }

    /** Songs by id as the server's music views answer them. */
    private fun songs(
        db: SQLiteConnection,
        profile: String,
        ids: List<String>,
    ): Map<String, MusicSong> {
        if (ids.isEmpty()) return emptyMap()
        return db.rows(
                "SELECT ${MusicRows.songColumns("?")} FROM item s JOIN music_song m ON m.item_id = s.id " +
                    "WHERE s.id IN (SELECT unhex(value, '-') FROM json_each(?))",
                ReplicaRows.id(profile),
                ReplicaRows.json(ids),
            ) {
                MusicRows.song(it.row())
            }
            .associateBy { it.id }
    }

    fun clock(minutes: Int) = "%02d:%02d".format(Locale.ROOT, minutes / 60, minutes % 60)

    /** An `HH:mm` as a time of day: midnight for `24:00` or anything unreadable. */
    fun timeOfDay(clock: String): LocalTime =
        LocalTime.ofSecondOfDay(Math.floorMod(minutes(clock), 24 * 60) * 60L)

    /** An `HH:mm` as minutes of the day, read as leniently as the server reads it. */
    fun minutes(clock: String): Int {
        val parts = clock.split(":").map { it.toIntOrNull() ?: 0 }
        return parts[0] * 60 + (parts.getOrNull(1) ?: 0)
    }

    /** Unix milliseconds, as the replica stores instants. */
    private fun millis(instant: Instant) = instant.toEpochMilli()
}
