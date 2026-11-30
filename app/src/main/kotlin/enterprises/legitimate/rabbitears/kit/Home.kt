package enterprises.legitimate.rabbitears.kit

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import enterprises.legitimate.rabbitears.api.models.Home
import enterprises.legitimate.rabbitears.api.models.HomeRow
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

    /** A server that fails or refuses leaves the kept rows, and is no error to the viewer. */
    suspend fun load() {
        val mine = ++loads
        val kept =
            withContext(Dispatchers.IO) {
                replica.kept(key)?.let {
                    runCatching { json.decodeFromString(Home.serializer(), it.decodeToString()) }
                        .getOrNull()
                }
            }
        if (kept != null) show(mine, kept)
        val fresh =
            try {
                api.call { profiles.getHome(profileId, today()) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (mine == loads) loaded = true
                return
            }
        withContext(Dispatchers.IO) {
            replica.keep(json.encodeToString(Home.serializer(), fresh).toByteArray(), key)
        }
        show(mine, fresh)
    }

    private suspend fun show(mine: Int, home: Home) {
        val shown = local(home)
        if (mine != loads) return
        rows = shown
        loaded = true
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
                                "SELECT id FROM item WHERE id IN (SELECT unhex(value, '-') FROM json_each(?))",
                                list,
                            ) {
                                Uid.text(it.getBlob(0))
                            }
                            .toSet()
                    val states =
                        db.rows(
                                "SELECT * FROM watch_state WHERE account_id = ? " +
                                    "AND item_id IN (SELECT unhex(value, '-') FROM json_each(?))",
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
    }
}
