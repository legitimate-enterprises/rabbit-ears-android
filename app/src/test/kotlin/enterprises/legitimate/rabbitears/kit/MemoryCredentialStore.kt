package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.LibraryKind

class MemoryCredentialStore : CredentialStore {
    override var server: String? = null
    override var serverAddress: String? = null
    override var serverId: String? = null
    override var serverPin: String? = null
    override var serverName: String? = null
    override var serverZone: String? = null
    override var serverPublicUrl: String? = null
    override var token: String? = null
    override var dataSchema: Int? = null
    private val memories = mutableMapOf<String, ProfileMemory>()

    override fun profileMemory(key: String, default: ProfileMemory) = memories[key] ?: default

    override fun setProfileMemory(key: String, memory: ProfileMemory) {
        memories[key] = memory
    }

    private val kinds = mutableMapOf<String, Set<LibraryKind>>()

    override fun libraryKinds(server: String) = kinds[server]

    override fun setLibraryKinds(server: String, kinds: Set<LibraryKind>) {
        this.kinds[server] = kinds
    }

    private val plain = mutableSetOf<String>()

    override fun plainHttp(server: String) = server in plain

    override fun allowPlainHttp(server: String) {
        plain += server
    }

    override fun forgetPlainHttp(server: String) {
        plain -= server
    }

    override fun clear() {
        server = null
        serverAddress = null
        serverId = null
        serverPin = null
        serverName = null
        serverZone = null
        serverPublicUrl = null
        token = null
        dataSchema = null
        memories.clear()
        kinds.clear()
        plain.clear()
    }
}
