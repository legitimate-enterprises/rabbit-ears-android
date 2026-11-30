package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.Item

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
        val titles =
            store.titles(profileId).filter { it.state == TitleState.OnDevice }.map { it.itemId }
        if (titles.isEmpty()) return emptySet()
        val ids = "SELECT unhex(value, '-') FROM json_each(?1)"
        val above = replica.read { db ->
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
        }
        return titles.toSet() + above
    }
}
