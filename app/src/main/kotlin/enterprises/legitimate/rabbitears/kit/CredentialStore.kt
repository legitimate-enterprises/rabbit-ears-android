package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.LibraryKind

/**
 * Where the device token, the last server with its name and each adult's profile memory live
 * between launches.
 */
interface CredentialStore {
    /**
     * The address signed in at, which keys what this device keeps for the session; [serverAddress]
     * is where the server was last reached when that moved.
     */
    var server: String?
    /** Where the server signed in to was last found, when not at [server]; a hint. */
    var serverAddress: String?
    /** The server's id, from its Me's serverKey. */
    var serverId: String?
    /** The SHA-256 of the server's public key, from its Me's serverKey. */
    var serverPin: String?
    /** What [server] last called itself. */
    var serverName: String?
    /** The IANA zone [server] last said it keeps local time in. */
    var serverZone: String?
    /** The address [server] last said it is reached at from outside its network. */
    var serverPublicUrl: String?
    var token: String?

    /** The [LocalData.SCHEMA] of what this device keeps; null before any was recorded. */
    var dataSchema: Int?

    /** [key] names one signed-in adult on one server. */
    fun profileMemory(key: String, default: ProfileMemory = ProfileMemory()): ProfileMemory

    fun setProfileMemory(key: String, memory: ProfileMemory)

    /** The library kinds [server] last answered with; null before it has. */
    fun libraryKinds(server: String): Set<LibraryKind>?

    fun setLibraryKinds(server: String, kinds: Set<LibraryKind>)

    /** Whether the person opted in to plain http for [server], a base address. */
    fun plainHttp(server: String): Boolean

    fun allowPlainHttp(server: String)

    fun forgetPlainHttp(server: String)

    /** Forgets everything kept: the session, the server and every choice. */
    fun clear()
}

/**
 * Whether launch continues as the profile last active on this device and, for one with a PIN,
 * without asking it.
 */
data class ProfileMemory(val remember: Boolean = true, val skipPin: Boolean = true)
