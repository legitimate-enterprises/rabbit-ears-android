package enterprises.legitimate.rabbitears.kit

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import enterprises.legitimate.rabbitears.api.models.FavoriteKind
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * The active profile's stars, read from the replica once and held, so a star or a menu shows its
 * state without a read per title. Loaded again on each change to the replica's favorites.
 */
class FavoritesModel(val replica: Replica, val queue: ActionQueue, val profileId: String) {
    /** Each starred title the profile may open, by id, most recently starred first. */
    private var starred by mutableStateOf<Map<String, FavoriteKind>>(emptyMap())

    var error by mutableStateOf<String?>(null)
        private set

    private val me by lazy { ReplicaRows.id(profileId) }

    operator fun contains(id: String) = id in starred

    /** The ids of [kind]'s favorites, most recently starred first. */
    fun of(kind: FavoriteKind): List<String> = starred.filterValues { it == kind }.keys.toList()

    /**
     * Replaces what is known with the profile's stars on what it may open, as a kids' title reached
     * under Hide kids' content; a replica that cannot be read holds none.
     */
    suspend fun load() {
        starred =
            runCatching {
                replica.read { db ->
                    db.rows(
                        "SELECT f.item_id, i.kind FROM favorite f JOIN item i ON i.id = f.item_id " +
                            "WHERE f.account_id = ?1 AND f.item_id IN " +
                            "(SELECT item_id FROM profile_item_open WHERE account_id = ?1) " +
                            "ORDER BY f.created_at DESC, f.item_id",
                        me,
                    ) {
                        val kind = it.getText(1)
                        FavoriteKind.entries
                            .firstOrNull { k -> k.value == kind }
                            ?.let { k -> Uid.text(it.getBlob(0)) to k }
                    }
                }
            }
                .getOrNull()
                .orEmpty()
                .filterNotNull()
                .toMap()
    }

    /** Stars [id] when [on], else unstars it, here at once and on the server when it is reached. */
    suspend fun set(id: String, on: Boolean) {
        try {
            // A screen or menu that closes mid-write must still read the star back.
            withContext(NonCancellable) {
                if (on) queue.putFavorite(id, profileId) else queue.deleteFavorite(id, profileId)
            }
            error = null
        } catch (e: Exception) {
            error = AppError.from(e, AppError.SignedOut).message
        }
        load()
    }

    /** Stars [id] unless it is starred, else unstars it. */
    suspend fun toggle(id: String) = set(id, id !in this)
}
