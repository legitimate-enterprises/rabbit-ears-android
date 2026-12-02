package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import enterprises.legitimate.rabbitears.api.models.Item
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What Shuffle may play of [titles]: those with a file that [plays]. */
fun OfflineLibrary?.playable(titles: List<Item>): List<Item> = titles.filter {
    it.unavailable != true && plays(it.id)
}

/** Whether the title may play: any while the server is in reach, else only one on the device. */
fun OfflineLibrary?.plays(itemId: String) = this == null || !isUnreachable || has(itemId)

/**
 * What one profile can play from this device. [unreachable] is whether the app already knows the
 * server is out of reach, so nothing waits on it.
 */
class OfflineLibrary(
    private val store: DownloadStore,
    private val replica: Replica,
    val profileId: String,
    private val unreachable: () -> Boolean = { false },
) {
    val isUnreachable: Boolean
        get() = unreachable()

    fun has(itemId: String) = store.onDevice(profileId, itemId) != null

    /** A title finished from the device leaves the containers whose library drops watched ones. */
    fun finished(itemId: String) = store.finished(profileId, itemId)

    /** Whether the profile has the title watched, as the replica holds it. */
    suspend fun watched(itemId: String): Boolean = replica.read { db ->
        db.rows(
                "SELECT watched FROM watch_state WHERE account_id = ? AND item_id = ?",
                Uid.bytes(profileId),
                Uid.bytes(itemId),
            ) {
                it.getLong(0) == 1L
            }
            .firstOrNull() == true
    }

    /**
     * Every id playable from this device: each downloaded title and what holds it in the replica,
     * so a show, season, album, artist or channel counts once any one of its titles is.
     */
    suspend fun playableIds(): Set<String> {
        val titles = onDevice(store, profileId)
        if (titles.isEmpty()) return emptySet()
        return try {
            replica.read { held(it, titles) }
        } catch (e: Replica.Failure.Empty) {
            emptySet()
        }
    }

    companion object {
        fun onDevice(store: DownloadStore, profileId: String) =
            store.titles(profileId).filter { it.state == TitleState.OnDevice }.map { it.itemId }

        /** [titles] and every item above them: season and show, album and artists, or channel. */
        fun held(db: SQLiteConnection, titles: List<String>): Set<String> {
            val ids = "SELECT unhex(value, '-') FROM json_each(?1)"
            val above =
                db.rows(
                    "WITH RECURSIVE up(id) AS ($ids UNION " +
                        "SELECT i.parent_id FROM item i JOIN up ON i.id = up.id " +
                        "WHERE i.parent_id IS NOT NULL) " +
                        "SELECT id FROM up UNION " +
                        "SELECT artist_id FROM item WHERE artist_id IS NOT NULL AND id IN ($ids)",
                    ReplicaRows.json(titles),
                ) {
                    Uid.text(it.getBlob(0))
                }
            return titles.toSet() + above
        }

        /** The addresses of the art [profileId] is shown for [titles] and what holds them. */
        fun art(db: SQLiteConnection, profileId: String, titles: List<String>): List<String> =
            db.rows(
                    "SELECT poster_url, backdrop_url FROM profile_art WHERE account_id = ? " +
                        "AND item_id IN (SELECT unhex(value, '-') FROM json_each(?))",
                    ReplicaRows.id(profileId),
                    ReplicaRows.json(held(db, titles)),
                ) {
                    listOf(it.value(0), it.value(1))
                }
                .flatten()
                .filterIsInstance<String>()
    }
}

/**
 * Keeps on the device the art of every title on it and of what holds it, as its profile is shown
 * it, so none shows a plain tile offline; art no download needs any more goes. What fails to arrive
 * is asked for on the next call.
 */
suspend fun DownloadStore.keepArt(api: Api, replica: Replica) {
    val wanted =
        try {
            state.requests
                .map { it.profileId }
                .distinct()
                .flatMap { profile ->
                    val titles = OfflineLibrary.onDevice(this, profile)
                    if (titles.isEmpty()) emptyList()
                    else replica.read { OfflineLibrary.art(it, profile, titles) }
                }
                .toSet()
        } catch (e: Replica.Failure.Empty) {
            // No replica says what is needed, so nothing is dropped.
            return
        }
    withContext(Dispatchers.IO) {
        for (path in wanted) {
            val file = art(path)
            if (file.exists()) continue
            val bytes = api.bytes(path).body ?: continue
            file.parentFile?.mkdirs()
            // Written whole before it is named, so a cut-off write is never read as the image.
            val part = File(file.path + ".part")
            part.writeBytes(bytes)
            part.renameTo(file)
        }
        val names = wanted.map { art(it).name }.toSet()
        File(dir, "art").listFiles()?.filter { it.name !in names }?.forEach { it.delete() }
    }
}
