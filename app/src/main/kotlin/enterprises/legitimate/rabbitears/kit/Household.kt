package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.Account
import enterprises.legitimate.rabbitears.api.models.AccountKind
import enterprises.legitimate.rabbitears.api.models.HouseholdNameInput

/** The household's unrevoked profiles in Me's order, owner first; adults include the invited. */
data class HouseholdMembers(val adults: List<Account>, val kids: List<Account>)

val AppModel.householdMembers: HouseholdMembers
    get() {
        val shown = me?.profiles.orEmpty().filter { it.revokedAt == null }
        return HouseholdMembers(
            shown.filter { it.kind == AccountKind.adult },
            shown.filter { it.kind == AccountKind.kid },
        )
    }

/** The web client's Household page, at the server's public address when it reported one. */
val AppModel.householdWebUrl: String?
    get() =
        (serverPublicUrl ?: api?.endpoint?.base)?.let {
            "${it.trimEnd('/')}/#/preferences/household"
        }

/**
 * renameHousehold, made at once and not queued: online only, for an adult whose own household it
 * is. Then reads the household again so every place shows the new name.
 */
suspend fun AppModel.renameHousehold(name: String) {
    try {
        signedIn().call { profiles.renameHousehold(HouseholdNameInput(name.trim())) }
    } catch (e: Exception) {
        throw AppError.from(e, AppError.SignedOut)
    }
    runCatching { sync?.engine?.catchUp() }
    reload()
}
