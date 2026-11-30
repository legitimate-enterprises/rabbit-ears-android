package enterprises.legitimate.rabbitears.kit

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import enterprises.legitimate.rabbitears.api.models.AccountKind
import enterprises.legitimate.rabbitears.api.models.PlaylistHouseholdShare
import enterprises.legitimate.rabbitears.api.models.PlaylistShare
import enterprises.legitimate.rabbitears.api.models.PlaylistShareAccess
import enterprises.legitimate.rabbitears.api.models.ShareCandidate
import enterprises.legitimate.rabbitears.api.models.ShareHousehold
import java.time.OffsetDateTime
import java.time.ZoneOffset

val PlaylistShareAccess.label: String
    get() = if (this == PlaylistShareAccess.read) "Can view" else "Can edit"

/**
 * A row of the share sheet's Profiles section: [subtitle] names the profile's labeling household
 * only when the owner is in several, and says Kid for a kid. A null access is Not shared; a null
 * [color], from a server before it, draws the initial on a neutral circle.
 */
class ShareProfile(
    val profileId: String,
    val name: String,
    val kind: AccountKind,
    val subtitle: String,
    val access: PlaylistShareAccess?,
    val color: String?,
) {
    /** A kid only views. */
    val choices: List<PlaylistShareAccess?>
        get() =
            if (kind == AccountKind.kid) listOf(null, PlaylistShareAccess.read)
            else listOf(null, PlaylistShareAccess.read, PlaylistShareAccess.write)
}

/**
 * The owner's view of who has one playlist: the [households] they are in and the [profiles] they
 * can share with, each with its access, as the server lists them. Each change is queued, so what
 * shows is the change made here until the next load.
 */
class PlaylistSharesModel(
    val api: Api,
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
                        )
                    }
        }

    suspend fun load() = write {
        candidates = pages { o ->
            api.call { playlists.listShareCandidates(profileId, limit = PAGE, offset = o ?: 0) }
                .let { it.items to it.nextOffset }
        }
        households = api.call { playlists.listShareHouseholds(profileId) }.items
        reload()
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

    private suspend fun reload() {
        shares = pages { o ->
            api.call {
                    playlists.listPlaylistShares(
                        profileId,
                        playlistId,
                        limit = PAGE,
                        offset = o ?: 0,
                    )
                }
                .let { it.items to it.nextOffset }
        }
        householdShares = pages { o ->
            api.call {
                    playlists.listPlaylistHouseholdShares(
                        profileId,
                        playlistId,
                        limit = PAGE,
                        offset = o ?: 0,
                    )
                }
                .let { it.items to it.nextOffset }
        }
    }

    private suspend fun write(block: suspend () -> Unit): Boolean =
        try {
            block()
            error = null
            true
        } catch (e: Exception) {
            error = AppError.from(e, AppError.SignedOut).message
            false
        }

    private companion object {
        const val PAGE = 200
    }
}
