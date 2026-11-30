package enterprises.legitimate.rabbitears.kit

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.sqlite.SQLiteConnection
import enterprises.legitimate.rabbitears.api.models.ActiveOccasion
import enterprises.legitimate.rabbitears.api.models.Item
import enterprises.legitimate.rabbitears.api.models.OccasionWash
import java.security.MessageDigest
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Arrays
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** An occasion in season and the titles the profile may see in it. */
class OccasionShelf(val occasion: ActiveOccasion, val items: List<Item>) {
    /** What titles the row on Home: the server's playful phrase, else the occasion's name. */
    val title: String
        get() = occasion.headline?.takeIf { it.isNotBlank() } ?: occasion.name
}

/**
 * An occasion's wash: its three colors as radial glows behind its screen, drawn as OccasionWash in
 * the API spec says every client draws them.
 */
object Wash {
    /**
     * A glow centered at ([x], [y]); each stop pairs a fraction of [radius] with the opacity there.
     */
    class Glow(
        val argb: Int,
        val x: Float,
        val y: Float,
        val radius: Float,
        val stops: List<Pair<Float, Float>>,
    )

    private val hex = Regex("^#[0-9A-Fa-f]{6}$")

    /**
     * Where colors 1, 2 and 3 glow, as fractions of the width and height: a triangle pointing down.
     * Pointing up is (0, 1), (0.5, 0), (1, 1).
     */
    private val at = listOf(0f to 0f, 0.5f to 1f, 1f to 0f)

    /** Each color's peak opacity at a strength of 100. */
    private val base = listOf(0.24f, 0.30f, 0.24f)

    /** Painted first to last, so the middle glow lies over the corners'. */
    private val order = listOf(2, 0, 1)

    /**
     * The glows in paint order over a [width] by [height] area, or null unless exactly three colors
     * are `#RRGGBB`.
     */
    fun glows(colors: List<String>?, wash: OccasionWash, width: Float, height: Float): List<Glow>? {
        if (colors?.size != 3 || !colors.all(hex::matches)) return null
        val b = wash.brightness / 100.0
        val s = wash.sharpness / 100f
        val radius = max(0.8f * width, 0.5f * height) * wash.reach / 100f
        return order.map { i ->
            val (r, g, bl) =
                colors[i].drop(1).chunked(2).map { (it.toInt(16) * (1 - b) + 255 * b).roundToInt() }
            val a = min(1f, base[i] * wash.strength / 100f)
            Glow(
                0xFF shl 24 or (r shl 16) or (g shl 8) or bl,
                at[i].first * width,
                at[i].second * height,
                radius,
                listOf(0f to a, s to a, s + (1 - s) / 2 to 0.4f * a, 1f to 0f),
            )
        }
    }
}

/**
 * Home's occasion shelves, as the server would list them: the occasions in season on the device's
 * calendar day that hold a title the profile browses, nearest their anchor first.
 */
class OccasionsModel(
    private val replica: Replica,
    private val profileId: String,
    private val today: () -> LocalDate = LocalDate::now,
) {
    var shelves by mutableStateOf<List<OccasionShelf>>(emptyList())
        private set

    /** Why an occasion's own screen could not read its members. */
    var error by mutableStateOf<String?>(null)
        private set

    /** A replica that cannot be read keeps what shows. */
    suspend fun load() {
        val day = today()
        shelves =
            runCatching {
                replica.read { db -> shelves(active(day, profileId, db), day, profileId, db) }
            }
                .getOrNull() ?: return
    }

    /**
     * Every title the profile browses in an occasion, by title, for its own screen; null if
     * unreadable, with [error] saying why.
     */
    suspend fun members(occasionId: String): List<Item>? = runCatching {
        replica.read { members(occasionId, profileId, it, limit = -1, offset = 0) }
    }
        .onSuccess { error = null }
        .onFailure { error = AppError.from(it, AppError.SignedOut).message }
        .getOrNull()

    /** A details page's rows: each occasion in season [itemId] is in, with its other titles. */
    suspend fun containing(itemId: String): List<OccasionShelf> {
        val day = today()
        return runCatching {
            replica.read { db ->
                shelves(
                    active(day, profileId, db, holding = itemId),
                    day,
                    profileId,
                    db,
                    excluding = itemId,
                )
            }
        }
            .getOrNull()
            .orEmpty()
    }

    internal class Window(
        val anchor: LocalDate,
        val first: LocalDate,
        val last: LocalDate,
        val distance: Long,
    )

    companion object {
        /** As many as Home's Recently added. */
        private const val SHELF = 20

        /**
         * A row of each occasion's titles the profile browses, in the order given; one left with no
         * title but [excluding] is left out. A row's titles, and which of them it holds, are
         * shuffled by [day], so they stay put through a day and turn over with the next.
         */
        internal fun shelves(
            active: List<ActiveOccasion>,
            day: LocalDate,
            profile: String,
            db: SQLiteConnection,
            excluding: String? = null,
        ): List<OccasionShelf> =
            active
                .map { occasion ->
                    val browsed =
                        db.rows(
                            "SELECT item_id FROM occasion_member WHERE occasion_id = ? AND item_id $BROWSED_BY",
                            ReplicaRows.id(occasion.id),
                            ReplicaRows.id(profile),
                        ) {
                            Uid.text(it.getBlob(0))
                        }
                    val ids =
                        browsed
                            .filter { it != excluding }
                            .map { hash("$day ${occasion.id} $it") to it }
                            .sortedWith { a, b -> Arrays.compareUnsigned(a.first, b.first) }
                            .map { it.second }
                    OccasionShelf(occasion, ReplicaRows.items(db, ids.take(SHELF), profile))
                }
                .filter { it.items.isNotEmpty() }

        /** An occasion's titles the profile browses, as listItems pages them by title. */
        internal fun members(
            occasion: String,
            profile: String,
            db: SQLiteConnection,
            limit: Int,
            offset: Int,
        ): List<Item> =
            ReplicaRows.items(
                db,
                "i.id IN (SELECT item_id FROM occasion_member WHERE occasion_id = ?) AND i.id $BROWSED_BY " +
                    "ORDER BY ${ReplicaSearch.TITLE_ORDER} LIMIT ? OFFSET ?",
                listOf(ReplicaRows.id(occasion), ReplicaRows.id(profile), limit, offset),
                profile,
            )

        /**
         * listActiveOccasions: the occasions in season on [day] holding a title the profile
         * browses, [holding] among them when given, nearest their anchor first, then by name, each
         * titled by a random phrase.
         */
        internal fun active(
            day: LocalDate,
            profile: String,
            db: SQLiteConnection,
            holding: String? = null,
        ): List<ActiveOccasion> {
            val holidays = mutableMapOf<String, MutableList<LocalDate>>()
            db.rows("SELECT key, day FROM holiday_date") { it.getText(0) to it.getText(1) }
                .forEach { (key, text) ->
                    calendarDay(text)?.let { holidays.getOrPut(key) { mutableListOf() } += it }
                }
            val phrases = mutableMapOf<String, MutableList<String>>()
            db.rows("SELECT occasion_id, phrase FROM occasion_phrase") {
                    Uid.text(it.getBlob(0)) to it.getText(1)
                }
                .forEach { (id, phrase) -> phrases.getOrPut(id) { mutableListOf() } += phrase }
            val found = mutableListOf<Pair<ActiveOccasion, Long>>()
            for (row in db.rows("SELECT * FROM occasion ORDER BY name, id") { it.row() }) {
                val id = Uid.text(row["id"] as ByteArray)
                val holiday =
                    (row["holiday"] as String?)
                        ?.takeIf { it.isNotEmpty() }
                        ?.let { holidays[it].orEmpty() }
                val month = (row["month"] as Long?)?.toInt() ?: 0
                val monthDay = (row["day"] as Long?)?.toInt() ?: 0
                val window =
                    window(
                        day,
                        (row["days_before"] as Long).toInt(),
                        (row["days_after"] as Long).toInt(),
                    ) {
                        anchor(it, holiday, month, monthDay)
                    } ?: continue
                val held =
                    db.rows(
                        "SELECT 1 FROM occasion_member WHERE occasion_id = ?1 AND (?2 IS NULL OR item_id = ?2) " +
                            "AND item_id $BROWSED_BY LIMIT 1",
                        ReplicaRows.id(id),
                        holding?.let(ReplicaRows::id),
                        ReplicaRows.id(profile),
                    ) {}
                if (held.isEmpty()) continue
                val colors =
                    (row["color1"] as String?)?.let {
                        listOf(it, row["color2"] as String? ?: "", row["color3"] as String? ?: "")
                    }
                found +=
                    ActiveOccasion(
                        id = id,
                        name = row["name"] as String,
                        wash =
                            OccasionWash(
                                (row["wash_strength"] as Long).toInt(),
                                (row["wash_brightness"] as Long).toInt(),
                                (row["wash_sharpness"] as Long).toInt(),
                                (row["wash_reach"] as Long).toInt(),
                            ),
                        anchorDate = window.anchor,
                        firstDate = window.first,
                        lastDate = window.last,
                        headline = phrases[id]?.random(),
                        colors = colors,
                    ) to window.distance
            }
            return found.sortedBy { it.second }.map { it.first }
        }

        /**
         * occasion.On: the window of the occasion containing [date], if any, with [anchor] giving
         * its anchor in a year. A window may start or end in the year next to its anchor's.
         */
        internal fun window(
            date: LocalDate,
            before: Int,
            after: Int,
            anchor: (Int) -> LocalDate?,
        ): Window? {
            for (year in date.year - 1..date.year + 1) {
                val at = anchor(year) ?: continue
                val first = at.minusDays(before.toLong())
                val last = at.plusDays(after.toLong())
                if (first <= date && date <= last)
                    return Window(at, first, last, abs(ChronoUnit.DAYS.between(date, at)))
            }
            return null
        }

        /**
         * A holiday's anchor in [year] is its date that year, as [holiday] lists them; else month
         * and day, none in a year without that day.
         */
        internal fun anchor(
            year: Int,
            holiday: List<LocalDate>?,
            month: Int,
            day: Int,
        ): LocalDate? {
            if (holiday != null) return holiday.firstOrNull { it.year == year }
            return runCatching { LocalDate.of(year, month, day) }.getOrNull()
        }

        private fun calendarDay(text: String): LocalDate? {
            val parts = text.split("-").mapNotNull { it.toIntOrNull() }
            if (parts.size != 3) return null
            return runCatching { LocalDate.of(parts[0], parts[1], parts[2]) }.getOrNull()
        }

        private fun hash(text: String): ByteArray =
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
    }
}
