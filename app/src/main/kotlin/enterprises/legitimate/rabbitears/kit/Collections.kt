package enterprises.legitimate.rabbitears.kit

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import enterprises.legitimate.rabbitears.api.models.Collection
import enterprises.legitimate.rabbitears.api.models.Item

/** What the caller may see of it, which is all the server counts. */
val Collection.caption: String
    get() = Format.plural(movieCount, "movie")

/** The movie collections the active profile may see, TMDB's and read-only. */
class CollectionsModel(
    val replica: Replica,
    val profileId: String,
) {
    var collections by mutableStateOf<List<Collection>>(emptyList())
        private set

    /** Each collection's status, by id. */
    var statuses by mutableStateOf<Map<String, WatchStatus>>(emptyMap())
        private set

    var loaded by mutableStateOf(false)
        private set

    var error by mutableStateOf<String?>(null)
        private set

    /** Before the replica's first snapshot nothing is loaded. */
    suspend fun load() {
        try {
            val (found, status) =
                replica.read {
                    CollectionRows.list(it, profileId) to CollectionRows.statuses(it, profileId)
                }
            collections = found
            statuses = status
            error = null
        } catch (e: Replica.Failure.Empty) {
            return
        } catch (e: Exception) {
            error = AppError.from(e, AppError.SignedOut).message
        }
        loaded = true
    }

    /** One collection, replacing its copy in the list; null when unseen. */
    suspend fun get(id: String): Collection? {
        var read: Collection? = null
        read {
            read =
                found(replica.read { CollectionRows.list(it, profileId, only = id) })
                    .also(::replace)
        }
        return read
    }

    /**
     * Its movies in collection order; null when they could not be read. A collection reached by a
     * link is read too, as the list may not be loaded.
     */
    suspend fun movies(id: String): List<Item>? {
        var movies: List<Item>? = null
        read {
            val (collection, read) =
                replica.read {
                    CollectionRows.list(it, profileId, only = id).firstOrNull() to
                        CollectionRows.movies(it, profileId, id)
                }
            if (collection == null) throw AppError("not found")
            if (collections.none { it.id == id }) collections = collections + collection
            movies = read
        }
        return movies
    }

    /** The collections holding the movie that the profile may see. */
    suspend fun ofMovie(itemId: String): List<Collection> = runCatching {
        replica.read { CollectionRows.list(it, profileId, holding = itemId) }
    }
        .getOrNull()
        .orEmpty()

    /** A collection opened from a movie may not be in the list yet. */
    private fun replace(fresh: Collection) {
        collections =
            if (collections.any { it.id == fresh.id })
                collections.map { if (it.id == fresh.id) fresh else it }
            else collections + fresh
    }

    private suspend fun read(block: suspend () -> Unit) {
        try {
            block()
            error = null
        } catch (e: Exception) {
            error = AppError.from(e, AppError.SignedOut).message
        }
    }
}
