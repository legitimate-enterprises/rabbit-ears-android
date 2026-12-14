package enterprises.legitimate.rabbitears.kit

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.sqlite.SQLiteConnection
import enterprises.legitimate.rabbitears.api.models.HomeRow
import enterprises.legitimate.rabbitears.api.models.HomeRowKind
import enterprises.legitimate.rabbitears.api.models.HomeRowSetting
import enterprises.legitimate.rabbitears.api.models.ProfilePreferences
import kotlinx.coroutines.CancellationException

/** Home's rows after Continue watching, which is always first and always shown. */
object HomeRows {
    fun name(kind: HomeRowSetting.Kind) =
        when (kind) {
            HomeRowSetting.Kind.next_up -> "Next up"
            HomeRowSetting.Kind.on_now -> "On now"
            HomeRowSetting.Kind.occasion -> "Occasions"
            HomeRowSetting.Kind.recently_added -> "Recently added"
            HomeRowSetting.Kind.new_videos -> "New from your channels"
            HomeRowSetting.Kind.unknown_default_open_api -> ""
        }

    /**
     * Every kind of the profile's rows, in its order, as profile_home_row holds them; a kind this
     * build does not know is kept as unknown, so a save can be refused rather than drop it.
     */
    fun read(db: SQLiteConnection, profileId: String): List<HomeRowSetting> =
        db.rows(
            "SELECT kind, enabled FROM profile_home_row WHERE account_id = ? ORDER BY position",
            ReplicaRows.id(profileId),
        ) {
            val raw = it.getText(0)
            HomeRowSetting(
                HomeRowSetting.Kind.entries.firstOrNull { kind -> kind.value == raw }
                    ?: HomeRowSetting.Kind.unknown_default_open_api,
                it.getLong(1) == 1L,
            )
        }

    /**
     * [rows] in the order [settings] give, without those they turn off; occasion rows move together
     * and keep their own order. With no settings, [rows] as they are.
     */
    fun arranged(rows: List<HomeRow>, settings: List<HomeRowSetting>): List<HomeRow> {
        if (settings.isEmpty()) return rows
        val place = settings.withIndex().associate { (i, s) -> s.kind.value to i }
        val off = settings.filter { !it.enabled }.map { it.kind.value }.toSet()
        return rows
            .filter { it.kind.value !in off }
            .sortedBy {
                if (it.kind == HomeRowKind.continue_watching) -1
                else place[it.kind.value] ?: Int.MAX_VALUE
            }
    }
}

/**
 * setProfilePreferences with only homeRows: replaces the profile's rows, each at its index, as the
 * server stores them.
 */
suspend fun ActionQueue.setHomeRows(rows: List<HomeRowSetting>, profileId: String) =
    act(
        "setProfilePreferences",
        profileId,
        rows.map { touchedRow("home_row", profileId, it.kind.value) },
        call = {
            profiles.setProfilePreferences(
                profileId = profileId,
                profilePreferences = ProfilePreferences(homeRows = rows),
            )
        },
        apply = { db, _ ->
            val id = ReplicaRows.id(profileId)
            db.execute("DELETE FROM home_row WHERE account_id = ?", id)
            rows.forEachIndexed { i, row ->
                db.execute(
                    "INSERT INTO home_row (account_id, kind, position, enabled) VALUES (?, ?, ?, ?)",
                    id,
                    row.kind.value,
                    i.toLong(),
                    row.enabled,
                )
            }
        },
    )

/** The profile's Home rows for its Preferences, read from the replica; each change is queued. */
class HomeRowsModel(
    private val replica: Replica,
    private val queue: ActionQueue,
    private val profileId: String,
) {
    var rows by mutableStateOf<List<HomeRowSetting>>(emptyList())
        private set

    var error by mutableStateOf<String?>(null)
        private set

    /**
     * Rows are written whole, so a list holding a row this app does not know could only lose it or
     * send it as unknown; it is never written.
     */
    private val unsupported: Boolean
        get() = rows.any { it.kind == HomeRowSetting.Kind.unknown_default_open_api }

    /** Before the replica's first snapshot, or for a server too old to give one, there are none. */
    suspend fun load() {
        rows =
            try {
                replica.read { HomeRows.read(it, profileId) }
            } catch (e: Replica.Failure.Empty) {
                emptyList()
            }
    }

    /** Shows [next], as while a row is dragged; [save] keeps it. */
    fun arrange(next: List<HomeRowSetting>) {
        if (refuse()) return
        rows = next
    }

    suspend fun toggle(kind: HomeRowSetting.Kind) {
        if (refuse()) return
        rows = rows.map { if (it.kind == kind) it.copy(enabled = !it.enabled) else it }
        save()
    }

    private fun refuse(): Boolean {
        if (unsupported) error = UNSUPPORTED
        return unsupported
    }

    suspend fun save() {
        if (refuse()) return
        error =
            try {
                queue.setHomeRows(rows, profileId)
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppError.from(e, AppError.SignedOut).message
            }
    }

    companion object {
        const val UNSUPPORTED =
            "Your Home rows include one this app can’t edit. Edit them in the web app."
    }
}
