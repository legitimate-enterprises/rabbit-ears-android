package enterprises.legitimate.rabbitears.kit

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import enterprises.legitimate.rabbitears.api.models.Favorite
import enterprises.legitimate.rabbitears.api.models.FavoriteKind
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * The profile's favorites, most recently starred first as the server lists them, and the star's
 * writes. A write shows at once and is taken back when the server refuses it. shortcut: online
 * only, a write without the server fails; queue it as watch state is once favorites sync.
 */
class FavoritesModel(val api: Api, val profileId: String) {
    var favorites by mutableStateOf<List<Favorite>>(emptyList())
        private set

    var error by mutableStateOf<String?>(null)
        private set

    operator fun contains(id: String) = favorites.any { it.itemId == id }

    /** The ids of [kind]'s favorites, most recently starred first. */
    fun of(kind: FavoriteKind): List<String> =
        favorites.filter { it.kind == kind }.map { it.itemId }

    suspend fun load() {
        try {
            favorites = pages { offset ->
                api.call { profiles.listFavorites(profileId, limit = PAGE, offset = offset ?: 0) }
                    .let { it.items to it.nextOffset }
            }
            error = null
        } catch (e: Exception) {
            error = AppError.from(e, AppError.SignedOut).message
        }
    }

    /** Stars [id] when [on], else unstars it; a refused write leaves the star as it was. */
    suspend fun set(id: String, kind: FavoriteKind, on: Boolean) {
        val was = favorites.firstOrNull { it.itemId == id }
        if ((was != null) == on) return
        favorites =
            if (on) listOf(Favorite(id, kind, OffsetDateTime.now(ZoneOffset.UTC))) + favorites
            else favorites - was!!
        try {
            // A screen or menu that closes mid-write must not take back a star the server took.
            withContext(NonCancellable) {
                api.call {
                    if (on) profiles.putFavorite(profileId, id)
                    else profiles.deleteFavorite(profileId, id)
                }
            }
            error = null
        } catch (e: Exception) {
            // Only this id is put back, so another star written meanwhile stays.
            favorites =
                if (on) favorites.filter { it.itemId != id }
                else (favorites + was!!).sortedWith(newestFirst)
            error = AppError.from(e, AppError.SignedOut).message
        }
    }

    companion object {
        const val PAGE = 200
        private val newestFirst =
            compareByDescending<Favorite> { it.createdAt }.thenBy { it.itemId }
    }
}
