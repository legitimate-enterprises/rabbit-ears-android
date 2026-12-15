package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import enterprises.legitimate.rabbitears.api.models.FavoriteKind
import enterprises.legitimate.rabbitears.api.models.PlayInput
import enterprises.legitimate.rabbitears.api.models.SyncTouched
import enterprises.legitimate.rabbitears.api.models.WatchStateBatchInput
import enterprises.legitimate.rabbitears.api.models.WatchStateInput
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

/*
 * Watch-state writes, each applied to the replica as the server's watch-state repository stores it
 * and queued for replay. A write over a state that changed later than it is dropped, as on the
 * server.
 */

sealed class WatchRefusal(message: String) : AppError(message) {
    /** An item the profile may not see, which the server answers as not found. */
    object NotFound : WatchRefusal("That title is no longer available.")

    /** A kind the server does not mark, which it answers as invalid. */
    object NotWatchable :
        WatchRefusal("Only movies, shows, seasons, episodes, channels and videos are watched.")
}

/**
 * The least position kept to resume from, as the server keeps it; one short of it is stored as 0.
 */
internal const val MIN_RESUME_MS = 5_000L

/**
 * putWatchState: marks the item, counting a play when it becomes watched, resumes at [positionMs]
 * in [edition], else the default one.
 */
suspend fun ActionQueue.putWatchState(
    watched: Boolean,
    positionMs: Long? = null,
    edition: String? = null,
    item: String,
    profileId: String,
    replacing: Boolean = false,
) =
    act(
        "putWatchState",
        profileId,
        listOf(ActionQueue.watchKey(profileId, item)),
        call = { at ->
            profiles.putWatchState(
                profileId = profileId,
                itemId = item,
                watchStateInput = WatchStateInput(watched, positionMs, edition, at),
            )
        },
        apply = { db, at ->
            db.execute(
                "INSERT INTO watch_state (account_id, item_id, position_ms, watched, play_count, " +
                    "last_played_at, changed_at, edition_id) " +
                    "VALUES (?1, ?2, ?3, ?4, ?4, ?5, ?5, COALESCE(?6, ${ActionQueue.defaultEdition("?2")})) " +
                    "ON CONFLICT (account_id, item_id) DO UPDATE SET position_ms = excluded.position_ms, " +
                    "watched = excluded.watched, " +
                    "play_count = play_count + (excluded.watched AND NOT watched), " +
                    "last_played_at = excluded.last_played_at, changed_at = excluded.changed_at, " +
                    "edition_id = excluded.edition_id " +
                    "WHERE watch_state.changed_at <= excluded.changed_at",
                id(profileId),
                id(item),
                (positionMs ?: 0L).takeIf { it >= MIN_RESUME_MS } ?: 0L,
                watched,
                at,
                edition?.let(::id),
            )
        },
        replacing = replacing,
    )

/**
 * putWatchStates: marks a selection with no position, a show or season as each episode of it the
 * profile may see and a channel as each of its videos. The episodes and videos are sent themselves,
 * in as many actions as the call's item limit needs. Nothing is queued when the profile may not see
 * an item or it is of a kind not watched. Returns the items marked.
 */
suspend fun ActionQueue.putWatchStates(
    watched: Boolean,
    items: List<String>,
    profileId: String,
    replica: Replica,
): List<String> {
    val targets = replica.read { ActionQueue.targets(items, profileId, it) }
    for (chunk in targets.chunked(ActionQueue.ITEMS_LIMIT)) {
        act(
            "putWatchStates",
            profileId,
            chunk.map { ActionQueue.watchKey(profileId, it) },
            call = { at ->
                profiles.putWatchStates(
                    profileId = profileId,
                    watchStateBatchInput = WatchStateBatchInput(chunk, watched, at),
                )
            },
            apply = { db, at -> ActionQueue.mark(db, profileId, chunk, watched, at) },
        )
    }
    return targets
}

/**
 * dismissWatchState: takes the item out of progress, keeping watched, plays and the cut, unless its
 * state changed later or is not in progress.
 */
suspend fun ActionQueue.dismissWatchState(item: String, profileId: String) =
    act(
        "dismissWatchState",
        profileId,
        listOf(ActionQueue.watchKey(profileId, item)),
        call = { at -> profiles.dismissWatchState(profileId = profileId, itemId = item, at = at) },
        apply = { db, at ->
            db.execute(
                "UPDATE watch_state SET position_ms = 0, changed_at = ?3 " +
                    "WHERE account_id = ?1 AND item_id = ?2 AND position_ms > 0 AND changed_at <= ?3",
                id(profileId),
                id(item),
                at,
            )
        },
    )

/**
 * recordPlay: counts one finished play of [edition], else the default one, that ended [at], for a
 * play the server did not stream. The count only adds and lastPlayedAt goes to the later play; over
 * a state that changed no later, the item is watched from the start of that edition.
 */
suspend fun ActionQueue.recordPlay(item: String, edition: String?, profileId: String, at: Instant) =
    act(
        "recordPlay",
        profileId,
        listOf(ActionQueue.watchKey(profileId, item)),
        call = {
            profiles.recordPlay(
                profileId = profileId,
                itemId = item,
                playInput = PlayInput(OffsetDateTime.ofInstant(at, ZoneOffset.UTC), edition),
            )
        },
        apply = { db, now ->
            db.execute(
                "INSERT INTO watch_state (account_id, item_id, position_ms, watched, play_count, " +
                    "last_played_at, changed_at, edition_id) " +
                    "VALUES (?1, ?2, 0, 1, 1, ?3, ?3, COALESCE(?4, ${ActionQueue.defaultEdition("?2")})) " +
                    "ON CONFLICT (account_id, item_id) DO UPDATE SET " +
                    "play_count = play_count + 1, " +
                    "last_played_at = MAX(COALESCE(last_played_at, 0), excluded.last_played_at), " +
                    "watched = CASE WHEN changed_at <= excluded.changed_at THEN 1 ELSE watched END, " +
                    "position_ms = CASE WHEN changed_at <= excluded.changed_at THEN 0 " +
                    "ELSE position_ms END, " +
                    "edition_id = CASE WHEN changed_at <= excluded.changed_at " +
                    "THEN excluded.edition_id ELSE edition_id END, " +
                    "changed_at = MAX(changed_at, excluded.changed_at)",
                id(profileId),
                id(item),
                // The server takes a time ahead of its own as now.
                minOf(at.toEpochMilli(), now),
                edition?.let(::id),
            )
        },
    )

/**
 * watchstate.Mark(watched, 0) of each of [items], as the server saves it: the cut kept, a play
 * counted when it becomes watched, and a state that changed later left alone.
 */
internal fun ActionQueue.Companion.mark(
    db: SQLiteConnection,
    profileId: String,
    items: List<String>,
    watched: Boolean,
    at: Long,
) {
    for (item in items) {
        db.execute(
            "INSERT INTO watch_state (account_id, item_id, position_ms, watched, play_count, " +
                "last_played_at, changed_at, edition_id) VALUES (?1, ?2, 0, ?3, ?3, ?4, ?4, NULL) " +
                "ON CONFLICT (account_id, item_id) DO UPDATE SET position_ms = 0, " +
                "watched = excluded.watched, " +
                "play_count = play_count + (excluded.watched AND NOT watched), " +
                "last_played_at = excluded.last_played_at, changed_at = excluded.changed_at " +
                "WHERE watch_state.changed_at <= excluded.changed_at",
            id(profileId),
            id(item),
            watched,
            at,
        )
    }
}

/** The leaf items a putWatchStates selection marks, each once, in order. */
internal fun ActionQueue.Companion.targets(
    ids: List<String>,
    profile: String,
    db: SQLiteConnection,
): List<String> {
    val seen = "IN (SELECT item_id FROM profile_item_open WHERE account_id = ?2)"
    val targets = mutableListOf<String>()
    fun all(sql: String, vararg args: Any?) = db.rows(sql, *args) { Uid.text(it.getBlob(0)) }
    for (item in ids) {
        val kind =
            db.rows("SELECT kind FROM item WHERE id = ?1 AND id $seen", id(item), id(profile)) {
                    it.getText(0)
                }
                .firstOrNull() ?: throw WatchRefusal.NotFound
        targets +=
            when (replicaKind(kind)) {
                FavoriteKind.movie,
                FavoriteKind.episode,
                FavoriteKind.video -> listOf(item)
                FavoriteKind.show ->
                    all(
                        "SELECT e.id FROM item e JOIN item s ON s.id = e.parent_id " +
                            "WHERE s.parent_id = ?1 AND e.kind = ${FavoriteKind.episode.sql} AND e.id $seen " +
                            "ORDER BY s.season_number, e.episode_number",
                        id(item),
                        id(profile),
                    )
                FavoriteKind.season ->
                    all(
                        "SELECT i.id FROM item i WHERE i.parent_id = ?1 AND i.kind = ${FavoriteKind.episode.sql} " +
                            "AND i.id $seen ORDER BY ${ReplicaSearch.TITLE_ORDER}",
                        id(item),
                        id(profile),
                    )
                // Every video of it, as the server marks them whoever sees them.
                FavoriteKind.channel ->
                    all(
                        "SELECT id FROM item WHERE parent_id = ? AND kind = ${FavoriteKind.video.sql} ORDER BY id",
                        id(item),
                    )
                else -> throw WatchRefusal.NotWatchable
            }
    }
    return targets.distinct()
}

internal fun ActionQueue.Companion.watchKey(profile: String, item: String): SyncTouched =
    touchedRow("watch_state", profile, item)

/**
 * edition.DefaultOf: the item's first untagged edition with a file on disk, else the first with
 * one, else the same among those with files; NULL when none has a file.
 */
internal fun ActionQueue.Companion.defaultEdition(item: String): String =
    "(SELECT de.id FROM edition de WHERE de.item_id = $item " +
        "AND EXISTS (SELECT 1 FROM edition_file def WHERE def.edition_id = de.id) " +
        "ORDER BY NOT EXISTS (SELECT 1 FROM edition_file dp JOIN media_file dpf ON dpf.id = dp.media_file_id " +
        "WHERE dp.edition_id = de.id AND dpf.missing_at IS NULL), de.tag IS NOT NULL, de.id LIMIT 1)"

/** An id as the replica stores it. */
private fun id(text: String): ByteArray =
    Uid.bytes(text) ?: throw ActionQueue.Failure.Unsendable("an id $text")
