package enterprises.legitimate.rabbitears.kit

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.sqlite.SQLiteConnection
import enterprises.legitimate.rabbitears.api.models.AccountKind
import enterprises.legitimate.rabbitears.api.models.PlaylistHouseholdShare
import enterprises.legitimate.rabbitears.api.models.PlaylistShare
import enterprises.legitimate.rabbitears.api.models.PlaylistShareAccess
import enterprises.legitimate.rabbitears.api.models.ShareCandidate
import enterprises.legitimate.rabbitears.api.models.ShareHousehold
import java.time.OffsetDateTime
import java.time.ZoneOffset

val PlaylistShareAccess.label: String
    get() =
        when (this) {
            PlaylistShareAccess.read -> "Can view"
            PlaylistShareAccess.write -> "Can edit"
            PlaylistShareAccess.unknown_default_open_api -> "Shared"
        }

/**
 * A row of the share sheet's Profiles section: [subtitle] names the profile's labeling household
 * only when the owner is in several, and says Kid for a kid. A null access is Not shared; a null
 * [color] draws the initial on a neutral circle.
 */
class ShareProfile(
    val profileId: String,
    val name: String,
    val kind: AccountKind,
    val subtitle: String,
    val access: PlaylistShareAccess?,
    val color: String?,
    val avatarUrl: String? = null,
) {
    /** A kid only views. */
    val choices: List<PlaylistShareAccess?>
        get() =
            if (kind == AccountKind.kid) listOf(null, PlaylistShareAccess.read)
            else listOf(null, PlaylistShareAccess.read, PlaylistShareAccess.write)
}

/**
 * The owner's view of who has one playlist: the [households] they are in and the [profiles] they
 * can share with, as the server lists them, each with its access, as the replica holds it. Each
 * change is queued, so what shows is the change made here until the next load.
 */
class PlaylistSharesModel(
    val api: Api,
    private val replica: Replica,
    val queue: ActionQueue,
    val profileId: String,
    val playlistId: String,
) {
    var households by mutableStateOf<List<ShareHousehold>>(emptyList())
        private set

    private var householdShares by mutableStateOf<List<PlaylistHouseholdShare>>(emptyList())

    private var shares by mutableStateOf<List<PlaylistShare>>(emptyList())

    private var candidates by mutableStateOf<List<ShareCandidate>>(emptyList())

    var error by mutableStateOf<String?>(null)
        private set

    fun access(household: ShareHousehold): PlaylistShareAccess? =
        householdShares.firstOrNull { it.householdId == household.id }?.access

    /** Every candidate, then each share with someone no longer among them. */
    val profiles: List<ShareProfile>
        get() {
            val access = shares.associate { it.profileId to it.access }
            val named = households.size > 1
            fun subtitle(householdId: String?, kind: AccountKind) =
                listOfNotNull(
                        households.firstOrNull { it.id == householdId }?.name?.takeIf { named },
                        "Kid".takeIf { kind == AccountKind.kid },
                    )
                    .joinToString(" · ")
            return candidates.map {
                ShareProfile(
                    it.profileId,
                    it.name,
                    it.kind,
                    subtitle(it.householdId, it.kind),
                    access[it.profileId],
                    it.color,
                    it.avatarUrl,
                )
            } +
                shares
                    .filter { s -> candidates.none { it.profileId == s.profileId } }
                    .map {
                        ShareProfile(
                            it.profileId,
                            it.name,
                            it.kind,
                            subtitle(it.householdId, it.kind),
                            it.access,
                            it.color,
                            it.avatarUrl,
                        )
                    }
        }

    /** The shares first, so they show even when the server cannot say who else may have it. */
    suspend fun load() = write {
        replica.read { db ->
            householdShares = householdShares(db)
            shares = shares(db)
        }
        households = api.call { playlists.listShareHouseholds(profileId) }.items
        candidates = pages { o ->
            api.call {
                    playlists.listShareCandidates(
                        profileId = profileId,
                        limit = Paging.PAGE,
                        offset = o ?: 0,
                    )
                }
                .let { it.items to it.nextOffset }
        }
    }

    /** Shares, replaces or, with a null [access], stops sharing, as [household] has it now. */
    suspend fun set(household: ShareHousehold, access: PlaylistShareAccess?) = write {
        queue.shareWithHousehold(profileId, playlistId, household.id, access(household), access)
        householdShares =
            householdShares.filter { it.householdId != household.id } +
                listOfNotNull(
                    access?.let {
                        PlaylistHouseholdShare(
                            playlistId,
                            household.id,
                            household.name,
                            it,
                            OffsetDateTime.now(ZoneOffset.UTC),
                        )
                    },
                )
    }

    /** As for a household; a kid only views, whatever [access] asks. */
    suspend fun set(profile: ShareProfile, access: PlaylistShareAccess?) = write {
        val granted =
            if (access != null && access !in profile.choices) PlaylistShareAccess.read else access
        val old = shares.firstOrNull { it.profileId == profile.profileId }
        queue.share(profileId, playlistId, profile.profileId, old?.access, granted)
        val rest = shares.filter { it.profileId != profile.profileId }
        val candidate = candidates.firstOrNull { it.profileId == profile.profileId }
        shares =
            rest +
                listOfNotNull(
                    granted?.let {
                        old?.copy(access = it)
                            ?: candidate?.let { c ->
                                PlaylistShare(
                                    playlistId,
                                    profile.profileId,
                                    c.name,
                                    c.kind,
                                    it,
                                    OffsetDateTime.now(ZoneOffset.UTC),
                                    c.color,
                                    c.householdId,
                                )
                            }
                    },
                )
    }

    private fun householdShares(db: SQLiteConnection) =
        db.rows(
                "SELECT s.household_id, h.name, s.access, s.created_at " +
                    "FROM playlist_household_share s JOIN household h ON h.id = s.household_id " +
                    "WHERE s.playlist_id = ?1 AND h.id IN " +
                    "(SELECT household_id FROM membership WHERE account_id = ?2 " +
                    "UNION SELECT c.household_id FROM account_visible v " +
                    "JOIN account_card c ON c.id = v.account_id WHERE v.profile_id = ?2 " +
                    "UNION SELECT m.household_id FROM account_visible v " +
                    "JOIN account_card c ON c.id = v.account_id " +
                    "JOIN membership m ON m.account_id = c.id WHERE v.profile_id = ?2) " +
                    "ORDER BY h.name COLLATE NOCASE, h.id",
                ReplicaRows.id(playlistId),
                ReplicaRows.id(profileId),
            ) {
                access(it.getText(2))?.let { access ->
                    PlaylistHouseholdShare(
                        playlistId,
                        Uid.text(it.getBlob(0)),
                        it.getText(1),
                        access,
                        ReplicaRows.instant(it.getLong(3)),
                    )
                }
            }
            .filterNotNull()

    /**
     * Each profile's household is the server's label: one it shares with the owner, the owner's own
     * first, else its own.
     */
    private fun shares(db: SQLiteConnection) =
        db.rows(
                "SELECT s.account_id, c.name, c.kind, c.color, s.access, s.created_at, " +
                    "COALESCE((SELECT m.household_id FROM membership m " +
                    "JOIN membership mine ON mine.household_id = m.household_id " +
                    "AND mine.account_id = ?2 " +
                    "JOIN household mh ON mh.id = m.household_id WHERE m.account_id = c.id " +
                    "ORDER BY m.household_id IS NOT " +
                    "(SELECT household_id FROM account WHERE id = ?2), " +
                    "mh.created_at, m.household_id LIMIT 1), c.household_id) " +
                    "FROM playlist_share s JOIN account_card c ON c.id = s.account_id " +
                    "JOIN account_visible v ON v.profile_id = ?2 AND v.account_id = c.id " +
                    "WHERE s.playlist_id = ?1 ORDER BY c.name COLLATE NOCASE, c.id",
                ReplicaRows.id(playlistId),
                ReplicaRows.id(profileId),
            ) {
                val id = it.getBlob(0)
                val access = access(it.getText(4))
                val kind = AccountKind.entries.firstOrNull { k -> k.value == it.getText(2) }
                if (access == null || kind == null) null
                else
                    PlaylistShare(
                        playlistId,
                        Uid.text(id),
                        it.getText(1),
                        kind,
                        access,
                        ReplicaRows.instant(it.getLong(5)),
                        ProfileColors.shown(id, if (it.isNull(3)) null else it.getText(3)),
                        if (it.isNull(6)) null else Uid.text(it.getBlob(6)),
                    )
            }
            .filterNotNull()

    private fun access(value: String) =
        PlaylistShareAccess.entries.firstOrNull { it.value == value }

    private suspend fun write(block: suspend () -> Unit): Boolean =
        attempt({ error = it }, block = block) != null
}
