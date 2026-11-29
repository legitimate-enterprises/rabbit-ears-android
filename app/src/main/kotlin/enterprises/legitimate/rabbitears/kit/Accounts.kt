package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.PasswordChange
import enterprises.legitimate.rabbitears.api.models.PinRequest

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
            if (pin != null) profiles.setProfilePin(id, PinRequest(pin))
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
