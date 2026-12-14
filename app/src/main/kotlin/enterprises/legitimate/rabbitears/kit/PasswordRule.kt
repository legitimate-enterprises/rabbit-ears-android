package enterprises.legitimate.rabbitears.kit

/** The server's minimum password length. */
object PasswordRule {
    const val MIN_LENGTH = 12
    const val TOO_SHORT = "Use at least $MIN_LENGTH characters."
}
