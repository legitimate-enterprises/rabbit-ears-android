package enterprises.legitimate.rabbitears.kit

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import enterprises.legitimate.rabbitears.api.models.Home
import enterprises.legitimate.rabbitears.api.models.HomeRow
import enterprises.legitimate.rabbitears.api.models.HomeRowKind
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Home's rows as the server decides them for the profile: its last answer, kept in the replica's
 * queue, at once, and then its next answer, which is kept in its place. The replica's watch states
 * stand over either where newer, and its Home rows arrange either, so a change made offline shows
 * at once.
 */
class HomeModel(
    private val api: Api,
    private val replica: Replica,
    private val profileId: String,
    private val today: () -> LocalDate = LocalDate::now,
) {
    var rows by mutableStateOf<List<HomeRow>>(emptyList())
        private set

    /** The kept answer was drawn or the server was asked; with no rows, Home is empty. */
    var loaded by mutableStateOf(false)
        private set

    private val key = AppModel.keptHome(api.endpoint.base, profileId)

    /** Counts loads, so only the latest one's rows land. */
    private var loads = 0

    /** The cause of the last load whose answer landed. */
    private var landedFor: HomeCause? = null

    /**
     * Loads again for [cause]: a change of watch states alone since the last answer that landed
     * asks for the watch rows alone, any other change for Home whole.
     */
    suspend fun refresh(cause: HomeCause) {
        val last = landedFor
        val watchedAlone =
            last != null &&
                last.watched != cause.watched &&
                last.copy(watched = cause.watched) == cause
        if (if (watchedAlone) reloadWatchRows() else load()) landedFor = cause
    }

    /**
     * A server that fails or refuses leaves the kept rows, and is no error to the viewer. True once
     * the server's answer shows.
     */
    suspend fun load(): Boolean {
        val mine = ++loads
        val kept = kept()
        if (kept != null) show(mine, kept)
        val fresh =
            try {
                api.call { profiles.getHome(profileId = profileId, date = today()) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (mine == loads) loaded = true
                return false
            }
        keep(fresh)
        return show(mine, fresh)
    }

    /**
     * Asks the server again for [WATCH_ROWS] alone and puts them in place of those kept: replaced,
     * added in the server's order of kinds, or gone when the answer has none. With nothing kept, a
     * whole [load].
     */
    private suspend fun reloadWatchRows(): Boolean {
        val kept = kept() ?: return load()
        val mine = ++loads
        val fresh =
            try {
                api.call {
                    profiles.getHome(profileId = profileId, date = today(), rows = WATCH_ROWS)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return false
            }
        val place = { kind: HomeRowKind -> HomeRowKind.entries.indexOf(kind) }
        val patched = kept.rows.filter { it.kind !in WATCH_ROWS }.toMutableList()
        for (row in fresh.rows.filter { it.kind in WATCH_ROWS }) {
            val at = patched.indexOfFirst { place(it.kind) > place(row.kind) }
            patched.add(if (at == -1) patched.size else at, row)
        }
        val home = kept.copy(rows = patched)
        keep(home)
        return show(mine, home)
    }

    private suspend fun kept(): Home? =
        withContext(Dispatchers.IO) {
            replica.kept(key)?.let {
                runCatching { json.decodeFromString(Home.serializer(), it.decodeToString()) }
                    .getOrNull()
            }
        }

    private suspend fun keep(home: Home) =
        withContext(Dispatchers.IO) {
            replica.keep(json.encodeToString(Home.serializer(), home).toByteArray(), key)
        }

    private suspend fun show(mine: Int, home: Home): Boolean {
        val shown = local(home)
        if (mine != loads) return false
        rows = shown
        loaded = true
        return true
    }

    /**
     * [home] in the replica's order of rows without those turned off, each entry whose item or
     * video the replica no longer has dropped, a row left empty with it, and the replica's watch
     * state where newer. Before the first snapshot, or with the replica unread, [home] as it is.
     */
    private suspend fun local(home: Home): List<HomeRow> {
        val ids =
            home.rows.flatMap { row ->
                row.propertyEntries.mapNotNull { it.item?.id ?: it.video?.id }
            }
        val (held, states, settings) =
            try {
                replica.read { db ->
                    val list = ReplicaRows.json(ids.distinct())
                    val held =
                        db.rows(
                                "SELECT id FROM item WHERE ${ReplicaRows.inIds("id", "?")}",
                                list,
                            ) {
                                Uid.text(it.getBlob(0))
                            }
                            .toSet()
                    val states =
                        db.rows(
                                "SELECT * FROM watch_state WHERE account_id = ? " +
                                    "AND ${ReplicaRows.inIds("item_id", "?")}",
                                ReplicaRows.id(profileId),
                                list,
                            ) {
                                ReplicaRows.watchState(it.row())
                            }
                            .associateBy { it.itemId }
                    Triple(held, states, HomeRows.read(db, profileId))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return home.rows
            }
        return HomeRows.arranged(home.rows, settings)
            .map { row ->
                row.copy(
                    propertyEntries =
                        row.propertyEntries.mapNotNull { entry ->
                            val item = entry.item
                            val video = entry.video
                            when {
                                item != null -> {
                                    if (item.id !in held) return@mapNotNull null
                                    val state = states[item.id]
                                    val kept = entry.watchState
                                    if (
                                        state != null &&
                                            (kept == null || state.changedAt > kept.changedAt)
                                    )
                                        entry.copy(watchState = state)
                                    else entry
                                }
                                video != null -> {
                                    if (video.id !in held) return@mapNotNull null
                                    // A video carries no instant of its state, so the replica's
                                    // stands.
                                    val state = states[video.id] ?: return@mapNotNull entry
                                    entry.copy(
                                        video =
                                            video.copy(
                                                watched = state.watched,
                                                positionMs = state.positionMs,
                                                lastPlayedAt = state.lastPlayedAt,
                                            ),
                                    )
                                }
                                else -> entry
                            }
                        },
                )
            }
            .filter { it.propertyEntries.isNotEmpty() }
    }

    private companion object {
        val json = DownloadStore.json

        /** The rows a watch-state change moves. */
        val WATCH_ROWS =
            listOf(HomeRowKind.continue_watching, HomeRowKind.next_up, HomeRowKind.on_now)
    }
}

/** What Home loads again for: the replica's watch states, and the [rest] of what it follows. */
data class HomeCause(val watched: Int, val rest: List<Any?>)
