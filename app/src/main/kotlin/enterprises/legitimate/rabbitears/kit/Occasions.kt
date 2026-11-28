package enterprises.legitimate.rabbitears.kit

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import enterprises.legitimate.rabbitears.api.models.ActiveOccasion
import enterprises.legitimate.rabbitears.api.models.Item
import enterprises.legitimate.rabbitears.api.models.ItemSort
import enterprises.legitimate.rabbitears.api.models.OccasionWash
import java.time.LocalDate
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
 * Home's occasion shelves: what the server says is in season on the device's calendar date, nearest
 * first. The server decides which titles each holds; nothing here filters them.
 */
class OccasionsModel(
    private val api: Api,
    private val profileId: String,
    private val today: () -> LocalDate = LocalDate::now,
) {
    var shelves by mutableStateOf<List<OccasionShelf>>(emptyList())
        private set

    /** Why an occasion's own screen could not read its members. */
    var error by mutableStateOf<String?>(null)
        private set

    /**
     * Reads the shelves again. Home never breaks over this: a failed read keeps the shelves shown
     * and says nothing, and a title list that fails drops only its own occasion.
     */
    suspend fun load() {
        val active =
            runCatching { api.call { profiles.listActiveOccasions(profileId, today()) }.items }
                .getOrNull() ?: return
        shelves = active.mapNotNull { shelf(it) }
    }

    /**
     * Every title the profile may see in an occasion, for its own screen; null if unreadable, with
     * [error] saying why.
     */
    suspend fun members(occasionId: String): List<Item>? = runCatching {
        pages { offset ->
            api.call {
                    items.listItems(
                        occasionId = occasionId,
                        limit = PAGE,
                        offset = offset ?: 0,
                    )
                }
                .let { it.items to it.nextOffset }
        }
    }
        .onSuccess { error = null }
        .onFailure { error = AppError.from(it, AppError.SignedOut).message }
        .getOrNull()

    /** A details page's rows: each occasion in season [itemId] is in, with its other titles. */
    suspend fun containing(itemId: String): List<OccasionShelf> {
        val active =
            runCatching {
                api.call { profiles.listActiveOccasions(profileId, today(), itemId) }.items
            }
                .getOrNull() ?: return emptyList()
        return active.mapNotNull { shelf(it, excluding = itemId) }
    }

    private suspend fun shelf(occasion: ActiveOccasion, excluding: String? = null): OccasionShelf? =
        runCatching {
            // One more than a row shows, so leaving the title out still fills it.
            api.call {
                    items.listItems(
                        occasionId = occasion.id,
                        sort = ItemSort.daily,
                        limit = SHELF + if (excluding == null) 0 else 1,
                    )
                }
                .items
        }
        .getOrNull()
        ?.filter { it.id != excluding }
        ?.take(SHELF)
        ?.takeIf { it.isNotEmpty() }
        ?.let { OccasionShelf(occasion, it) }

    private companion object {
        /** As many as Home's Recently added. */
        const val SHELF = 20
        const val PAGE = 200
    }
}
