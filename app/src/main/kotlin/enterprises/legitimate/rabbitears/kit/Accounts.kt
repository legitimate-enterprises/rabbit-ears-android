package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.Account
import enterprises.legitimate.rabbitears.api.models.HouseholdChoice
import enterprises.legitimate.rabbitears.api.models.PasswordChange
import enterprises.legitimate.rabbitears.api.models.PinRequest
import kotlinx.coroutines.CancellationException

/** The server's admin console, offered while an admin is browsing. */
val AppModel.adminUrl: String?
    get() = activeProfile?.takeIf { it.isAdmin }?.let { api?.endpoint?.resolve("/admin/") }

/** Replaces the signed-in adult's password; their other devices are signed out. */
suspend fun AppModel.changePassword(current: String, new: String) {
    try {
        signedIn().call { auth.changePassword(PasswordChange(current, new)) }
    } catch (e: Exception) {
        if (ApiError.from(e)?.code == "forbidden") throw AppError.WrongPassword
        throw AppError.from(e, AppError.SignedOut)
    }
}

/** Whether the active adult is only visiting the device's household, so may leave it. */
val AppModel.visiting: Boolean
    get() = serverActiveProfile?.present == true

/** Sets the active profile's own PIN, or removes it when null, then reads the household again. */
suspend fun AppModel.setOwnPin(pin: String?) {
    val id = activeProfile?.id ?: throw AppError.SignedOut
    try {
        signedIn().call {
            if (pin != null) profiles.setProfilePin(profileId = id, pinRequest = PinRequest(pin))
            else profiles.clearProfilePin(id)
        }
    } catch (e: Exception) {
        throw AppError.from(e, AppError.SignedOut)
    }
    reload()
}

/** Takes the visiting adult out of this household, back to Who's watching or signed out. */
suspend fun AppModel.leaveHousehold() {
    val active = serverActiveProfile ?: return
    try {
        signedIn().call { profiles.deleteProfile(active.id) }
    } catch (e: Exception) {
        throw AppError.from(e, AppError.SignedOut)
    }
    reenter()
}

/** What [block] was refused with, in the words to show; null when it ran. */
internal suspend fun refusal(block: suspend () -> Unit): AppError? =
    try {
        block()
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        AppError.from(e)
    }

/** What choosing a profile on Who's watching came to. */
sealed interface Picked {
    /** The profile's PIN is asked for. */
    object NeedsPin : Picked

    class Refused(val message: String) : Picked

    object Done : Picked
}

/** Switches to [profile], unless it has a PIN, which a PIN set since the list loaded also means. */
suspend fun AppModel.pickProfile(profile: Account): Picked {
    if (profile.hasPin) return Picked.NeedsPin
    val refused = refusal { choose(profile) } ?: return Picked.Done
    return if (refused == AppError.PinRequired) Picked.NeedsPin else Picked.Refused(refused.message)
}

/** Puts this device in [household]; null when it did, else what to show. */
suspend fun AppModel.chooseHouseholdOrMessage(household: HouseholdChoice): String? = refusal {
    chooseHousehold(household)
}
    ?.message

val HouseholdChoice.title: String
    get() = "$name’s household"

/** Whose household [household] is to the signed-in adult: the first of [AppModel.households] is. */
fun AppModel.householdSubtitle(household: HouseholdChoice): String =
    if (household == households.firstOrNull()) "Yours" else "Visiting"

fun whichHouseholdTitle(device: String) = "Which household is this $device in?"

fun householdChoiceNote(device: String) = "Your choice will be remembered on this $device."

/** Who's watching's line naming the household this device shows. */
fun AppModel.householdLine(device: String): String =
    "This $device is in ${householdName?.let { "$it’s" } ?: "your"} household."
