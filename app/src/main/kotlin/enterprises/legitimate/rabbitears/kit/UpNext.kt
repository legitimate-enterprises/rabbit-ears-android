package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import enterprises.legitimate.rabbitears.api.models.FavoriteKind
import enterprises.legitimate.rabbitears.api.models.ItemKind

/** The seconds Autoplay waits at a title's end before playing what is up next. */
const val UP_NEXT_SECONDS = 10

/** What Up next plays, as the player opens it: [run] is the playlist row, from a playlist. */
data class UpNextPlay(
    val title: String,
    val itemId: String,
    val run: PlaylistRun?,
    val editionId: String?,
)

/**
 * What follows [itemId] for [profile], as getUpNext answers: from [run] its next row that [plays],
 * otherwise the episode, film or video after it while it [plays]; null for nothing, a title the
 * profile may not see, or an unread replica.
 */
suspend fun upNext(
    replica: Replica,
    profile: String,
    itemId: String,
    run: PlaylistRun?,
    plays: (String) -> Boolean = { true },
): UpNextPlay? = runCatching {
    replica.read { UpNext.next(itemId, run, profile, it, plays) }
}
    .getOrNull()

internal object UpNext {
    private class Next(val id: String, var title: String) {
        var editionId: String? = null
        var index: Int? = null
    }

    /** Only what has a file on disk counts. */
    fun next(
        id: String,
        run: PlaylistRun?,
        profile: String,
        db: SQLiteConnection,
        plays: (String) -> Boolean = { true },
    ): UpNextPlay? {
        val seen =
            db.rows(
                "SELECT 1 FROM item WHERE id = ? AND id $SEEN_BY",
                ReplicaRows.id(id),
                ReplicaRows.id(profile),
            ) {
                true
            }
        if (seen.isEmpty()) return null
        val next =
            if (run == null) {
                val (from, order) =
                    when (
                        replicaKind(
                            db.rows("SELECT kind FROM item WHERE id = ?", ReplicaRows.id(id)) {
                                    it.getText(0)
                                }
                                .firstOrNull(),
                        )
                    ) {
                        FavoriteKind.episode -> SHOW_EPISODES to EPISODE_ORDER
                        FavoriteKind.movie -> FRANCHISE to CollectionRows.ORDER
                        FavoriteKind.video -> CHANNEL_VIDEOS to VIDEO_ORDER
                        else -> return null
                    }
                val after = ReplicaRows.next(db, from, order, id, profile)?.takeIf(plays)
                titled(after ?: return null, profile, db)
            } else if (run.playlistId == null) nextShuffled(run, profile, db, plays)
            else nextRow(id, run, run.playlistId, profile, db, plays)
        next ?: return null
        val row = next.index?.let { run?.rows?.getOrNull(it) }
        return if (row != null)
            UpNextPlay(next.title, row.itemId, run!!.copy(index = next.index!!), row.editionId)
        else UpNextPlay(next.title, next.id, null, next.editionId)
    }

    /** A Shuffle's next row the profile may see with a file on disk; nothing follows its last. */
    private fun nextShuffled(
        run: PlaylistRun,
        profile: String,
        db: SQLiteConnection,
        plays: (String) -> Boolean,
    ): Next? {
        for (index in run.index + 1 until run.rows.size) {
            val id = run.rows[index].itemId
            if (!plays(id)) continue
            val playable =
                db.rows(
                        "SELECT NOT ${ReplicaRows.unavailable("i.id")} FROM item i WHERE i.id = ? AND i.id $SEEN_BY",
                        ReplicaRows.id(id),
                        ReplicaRows.id(profile),
                    ) {
                        it.getLong(0) == 1L
                    }
                    .firstOrNull() == true
            if (!playable) continue
            val next = titled(id, profile, db) ?: continue
            next.index = index
            return next
        }
        return null
    }

    /**
     * NextRow: the row after [run]'s index of its play order the profile may see, else after the
     * item's first row, skipping rows with no file on disk.
     */
    private fun nextRow(
        id: String,
        run: PlaylistRun,
        playlist: String,
        profile: String,
        db: SQLiteConnection,
        plays: (String) -> Boolean,
    ): Next? {
        val reached =
            db.rows(
                "SELECT 1 FROM playlist p WHERE p.id = ?1 AND ${PlaylistRows.opens("?2")}",
                ReplicaRows.id(playlist),
                ReplicaRows.id(profile),
            ) {
                true
            }
        if (reached.isEmpty()) return null
        class Row(val item: String, val edition: ByteArray?, val gone: Boolean)
        val rows =
            db.rows(
                "SELECT r.item_id, r.edition_id, ${ReplicaRows.unavailable("r.item_id")} AS gone FROM playlist_row r " +
                    "WHERE r.playlist_id = ? AND r.item_id $SEEN_BY ORDER BY r.seq",
                ReplicaRows.id(playlist),
                ReplicaRows.id(profile),
            ) {
                Row(
                    Uid.text(it.getBlob(0)),
                    if (it.isNull(1)) null else it.getBlob(1),
                    it.getLong(2) == 1L,
                )
            }
        val at =
            if (run.index in rows.indices && rows[run.index].item == id) run.index
            else rows.indexOfFirst { it.item == id }.takeIf { it >= 0 } ?: return null
        val index =
            (at + 1 until rows.size).firstOrNull { !rows[it].gone && plays(rows[it].item) }
                ?: return null
        val next = titled(rows[index].item, profile, db) ?: return null
        rows[index].edition?.let { edition ->
            next.editionId = Uid.text(edition)
            val cuts = Editions.cuts(ReplicaRows.id(rows[index].item), db)
            val name = cuts.firstOrNull { it.id.contentEquals(edition) }?.name
            if (cuts.count { it.files > 0 } > 1 && name != null) next.title += " · $name"
        }
        next.index = index
        return next
    }

    /**
     * The item with the card's title: a movie's or video's own, an episode's as `Show · S1 E2 ·
     * Title`.
     */
    private fun titled(id: String, profile: String, db: SQLiteConnection): Next? {
        db.rows(
                "SELECT v.parsed_title FROM item v JOIN item c ON c.id = v.parent_id WHERE v.id = ? AND v.kind = ${FavoriteKind.video.sql}",
                ReplicaRows.id(id),
            ) {
                it.getText(0)
            }
            .firstOrNull()
            ?.let {
                return Next(id, it)
            }
        val item = ReplicaRows.items(db, listOf(id), profile).firstOrNull() ?: return null
        val season =
            item.parentId
                ?.takeIf { item.kind == ItemKind.episode }
                ?.let { ReplicaRows.items(db, listOf(it), profile).firstOrNull() }
        val show =
            season?.parentId?.let { ReplicaRows.items(db, listOf(it), profile).firstOrNull() }
        if (show == null) return Next(id, Catalog.title(item))
        return Next(
            id,
            "${Catalog.title(show)} · S${season.seasonNumber ?: 0} E${item.episodeNumber ?: 0} · " +
                Catalog.title(item),
        )
    }
}
