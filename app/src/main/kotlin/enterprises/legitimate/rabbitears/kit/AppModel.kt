package enterprises.legitimate.rabbitears.kit

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import enterprises.legitimate.rabbitears.api.models.AcceptRequest
import enterprises.legitimate.rabbitears.api.models.Account
import enterprises.legitimate.rabbitears.api.models.AccountKind
import enterprises.legitimate.rabbitears.api.models.CeilingSuggestion
import enterprises.legitimate.rabbitears.api.models.DeviceHouseholdInput
import enterprises.legitimate.rabbitears.api.models.Event
import enterprises.legitimate.rabbitears.api.models.EventKind
import enterprises.legitimate.rabbitears.api.models.FilterMode
import enterprises.legitimate.rabbitears.api.models.HouseholdChoice
import enterprises.legitimate.rabbitears.api.models.JoinPreview
import enterprises.legitimate.rabbitears.api.models.Me
import enterprises.legitimate.rabbitears.api.models.PinRequest
import enterprises.legitimate.rabbitears.api.models.Platform
import enterprises.legitimate.rabbitears.api.models.ProfilePreferences
import enterprises.legitimate.rabbitears.api.models.SignInRequest
import enterprises.legitimate.rabbitears.api.models.SignInResult
import enterprises.legitimate.rabbitears.api.models.SkipSeconds
import enterprises.legitimate.rabbitears.api.models.UnlockRequest
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/** The signed-in state of this device: which server, which household, which profile is watching. */
class AppModel(
    private val store: CredentialStore,
    private val deviceName: String,
    private val http: OkHttpClient = Api.shared,
    /** This device's downloads, which outlast a server out of reach and go with the sign-in. */
    private val downloads: DownloadStore? = null,
    /** The server's answers kept for the profile active, which go with the sign-in too. */
    private val cache: ResponseCache? = null,
    /** Where the signed-in server's replica is kept; none syncs without it. */
    private val replicaDirectory: File? = null,
) {
    /** [Phase.Unreachable] keeps the stored session: only the server's unauthorized signs out. */
    enum class Phase {
        Starting,
        Unreachable,
        SignedOut,
        ChoosingHousehold,
        ChoosingProfile,
        Browsing,
    }

    /** What the server says has changed, for what is on screen to load again. */
    val live = LiveFeed(cache)

    init {
        cache?.onUnreachable(::unreachable)
    }

    var phase by mutableStateOf(Phase.Starting)
        private set

    /** Browsing what is downloaded, the server out of reach; [reconnect] tries it again. */
    var offline by mutableStateOf(false)
        private set

    var me by mutableStateOf<Me?>(null)
        private set

    var activeProfile by mutableStateOf<Account?>(null)
        private set

    var api by mutableStateOf<Api?>(null)
        private set

    /** The signed-in server's replica and its sync engine. */
    var sync: SyncSession? = null
        private set

    /**
     * The sections the server has a library for: every one until it has answered, and from the last
     * answer for this server on a later launch, so destinations do not flash in and out.
     */
    var librarySections by mutableStateOf(LibrarySection.entries.toSet())
        private set

    /** The signed-in adult's Remember profile and Skip PIN on this device. */
    var profileMemory by mutableStateOf(ProfileMemory())
        private set

    /** The remembered profile whose PIN Who's watching asks for at once. */
    var pinFor by mutableStateOf<Account?>(null)
        private set

    /**
     * The households of an adult just signed in who is in several, their own first, for
     * [chooseHousehold]; empty otherwise.
     */
    var households by mutableStateOf<List<HouseholdChoice>>(emptyList())
        private set

    /** What the sign-in answered, entered once [chooseHousehold] leaves the device where it is. */
    private var arrived: Me? = null

    /** Household members to choose from; invited adults appear once they join. */
    val profiles: List<Account>
        get() = me?.profiles.orEmpty().filter { !it.pending && it.revokedAt == null }

    /** The profile the server answers as, which differs from [activeProfile] on Who's watching. */
    val serverActiveProfile: Account?
        get() = me?.let { me ->
            if (me.account.id == me.activeProfileId) me.account
            else me.profiles.firstOrNull { it.id == me.activeProfileId }
        }

    /**
     * Any adult of the household adds kids while they are the server's active profile, unlocked
     * first when [locked]; an adult only visiting it manages nothing there.
     */
    val canAddKid: Boolean
        get() =
            serverActiveProfile?.let { it.kind == AccountKind.adult && it.present != true } == true

    /** Whether the server's active profile owns the household, so manages its adults. */
    val isOwner: Boolean
        get() = me?.let { it.household?.adultId == it.activeProfileId } == true

    /** Held at Who's watching by the server until a profile is unlocked. */
    val locked: Boolean
        get() = me?.locked == true

    /** Kids whose filter is a manual allow list, which an adult adds titles and channels to. */
    val listKids: List<Account>
        get() = profiles.filter {
            it.kind == AccountKind.kid && it.filterMode == FilterMode.allow_list
        }

    val isKid: Boolean
        get() = activeProfile?.kind == AccountKind.kid

    val householdName: String?
        get() = me?.let { it.household?.name ?: it.account.name }

    val lastServer: String
        get() = store.server.orEmpty()

    /** What the server last called itself, stored so it shows before the network answers. */
    private var serverName by mutableStateOf(store.serverName)

    /** What the last [check] found, which the sign-in or join that follows uses unasked. */
    private var checked by mutableStateOf<ServerCheck?>(null)

    /**
     * Names the place [typed] reaches, for headings: the server's own name once a check that allows
     * it or the last sign-in has heard it, else the product's.
     */
    fun placeName(typed: String): String {
        val address = ServerAddress.parse(typed)
        fun reached(endpoint: ServerEndpoint?) =
            endpoint != null && address?.reaches(endpoint) == true
        return checked?.takeIf { it.allowed && reached(it.endpoint) }?.name
            ?: serverName?.takeIf { reached(store.server?.let(ServerEndpoint::parse)) }
            ?: "Rabbit Ears"
    }

    /**
     * Finds the server at the address [typed], sending it nothing but requests for its health. A
     * server found over plain http is allowed once the person has opted in to it, or when the
     * sign-in this device keeps is to it; one last reached over TLS is never asked over plain http.
     *
     * @throws AppError.BadServer for what is no address, before anything is sent.
     * @throws AppError.NoServer when no server there can be used.
     */
    suspend fun check(typed: String): ServerCheck {
        val address = ServerAddress.parse(typed) ?: throw AppError.BadServer
        checked
            ?.takeIf { address.reaches(it.endpoint) }
            ?.let {
                return it
            }
        val found = address.find(http, tlsOnly = store.server == address.https.base)
        val base = found.endpoint.base
        return found
            .copy(allowed = found.allowed || store.plainHttp(base) || store.server == base)
            .also { checked = it }
    }

    /**
     * The person's opt-in to the server [check] found over plain http, kept so each server asks
     * once. Only the last check can be opted in to.
     */
    fun connectUnencrypted(check: ServerCheck): ServerCheck {
        if (check != checked) return check
        store.allowPlainHttp(check.endpoint.base)
        return check.copy(allowed = true).also { checked = it }
    }

    private fun nameServer(name: String?) {
        serverName = name?.takeIf { it.isNotBlank() }
        store.serverName = serverName
    }

    /** Best effort: a server out of reach keeps the name last stored. */
    private suspend fun refreshName(api: Api) {
        runCatching { api.call { system.getHealth() } }.onSuccess { nameServer(it.serverName) }
    }

    /**
     * Resumes the stored session, or asks to sign in when there is none or it was revoked. With the
     * last Me kept, it opens on that at once and takes the server's when it comes.
     */
    suspend fun restore() {
        val server = store.server?.let(ServerEndpoint::parse)
        val token = store.token
        if (server == null || token == null || !server.isSecure) {
            phase = Phase.SignedOut
            return
        }
        phase = Phase.Starting
        val api = Api(server, token, http, ::lockedOut, cache, ::unreachable)
        connect(server, token, fresh = false)
        val kept = kept()
        if (kept != null) {
            enter(api, kept, launching = true)
            refresh(api)
            refreshName(api)
            return
        }
        try {
            enter(api, api.call { auth.getMe() }, launching = true)
            refreshName(api)
        } catch (e: Exception) {
            // Only the server's own code says it no longer knows the device; a proxy's 401 does
            // not.
            if (ApiError.from(e)?.code != "unauthorized") {
                if (!browseOffline(api)) phase = Phase.Unreachable
                return
            }
            forget()
            phase = Phase.SignedOut
        }
    }

    /** The Me the replica's queue keeps, while there is a library or a download to show with it. */
    private fun kept(): Me? {
        val replica = sync?.replica ?: return null
        if (!hasDownloads() && replica.isEmpty) return null
        val kept = store.server?.let { replica.kept(keptMe(it)) } ?: return null
        return runCatching {
            DownloadStore.json.decodeFromString(Me.serializer(), kept.decodeToString())
        }
            .getOrNull()
    }

    /**
     * The server's Me after a launch opened on the kept one. The profile shown still active takes
     * it in place; a server answering otherwise takes the launch as it would have gone. A server
     * that does not answer leaves the kept one, browsed offline, and a pick or switch made
     * meanwhile stands.
     */
    private suspend fun refresh(api: Api) {
        val shown = phase to activeProfile?.id
        val fresh =
            try {
                api.call { auth.getMe() }
            } catch (e: Exception) {
                if (this.api !== api) return
                if (ApiError.from(e)?.code != "unauthorized") {
                    offline = true
                    cache?.profile = activeProfile?.id
                    return
                }
                forget()
                me = null
                activeProfile = null
                this.api = null
                phase = Phase.SignedOut
                return
            }
        if (
            this.api !== api ||
                store.token == null ||
                phase != shown.first ||
                activeProfile?.id != shown.second
        )
            return
        val active =
            fresh.profiles.firstOrNull {
                it.id == shown.second && !it.pending && it.revokedAt == null
            }
        if (
            phase == Phase.Browsing &&
                (fresh.locked == true || fresh.activeProfileId != shown.second || active == null)
        ) {
            phase = Phase.Starting
            return enter(api, fresh, launching = true)
        }
        me = fresh.also(::heard)
        if (active != null) activeProfile = active
    }

    /** Drops the session and what it kept on this device. */
    private suspend fun forget() {
        store.token = null
        downloads?.wipe()
        cache?.clear()
        ClientErrors.shared?.clear()
        end(wipe = true)
    }

    /**
     * With the server out of reach, no Me kept in the replica and something downloaded or a
     * replica's snapshot, browses the household as the downloads last kept it: the remembered
     * profile, unless [asksPin], else Who's watching. False leaves nothing to show.
     */
    private fun browseOffline(api: Api): Boolean {
        val replica = sync?.replica ?: return false
        if (!hasDownloads() && replica.isEmpty) return false
        val me =
            // Only for installs not online since the replica arrived, which kept no Me in it.
            downloads?.state?.me?.let {
                runCatching { DownloadStore.json.decodeFromString(Me.serializer(), it) }.getOrNull()
            } ?: return false
        this.api = api
        this.me = me
        offline = true
        recallSections()
        activeProfile = null
        pinFor = null
        profileMemory = store.profileMemory(memoryKey(me))
        val last = profiles.firstOrNull { it.id == me.activeProfileId }
        if (profileMemory.remember && last != null && !asksPin(last)) {
            activeProfile = last
            phase = Phase.Browsing
        } else phase = Phase.ChoosingProfile
        // With no server to say so, the profile browsing is the one whose kept answers show.
        cache?.profile = activeProfile?.id
        return true
    }

    private fun hasDownloads() =
        downloads?.state?.titles?.values?.any { it.state == TitleState.OnDevice } == true

    /**
     * A call or a refresh found no server while browsing with something downloaded or a replica's
     * snapshot: browse those, and [reconnect] asks again.
     */
    private fun unreachable() {
        if (
            phase == Phase.Browsing &&
                api != null &&
                (hasDownloads() || sync?.replica?.isEmpty == false)
        )
            offline = true
    }

    /**
     * While browsing offline, asks the server again. Reached, it carries on as the profile browsing
     * when the server still has it active and unlocked, else at Who's watching; the server's
     * unauthorized signs out.
     */
    suspend fun reconnect() {
        val api = api ?: return
        if (!offline) return
        val fresh =
            try {
                api.call { auth.getMe() }
            } catch (e: Exception) {
                if (ApiError.from(e)?.code == "unauthorized") signOut()
                return
            }
        val browsing = activeProfile
        if (browsing != null && fresh.activeProfileId == browsing.id && fresh.locked != true) {
            offline = false
            me = fresh.also(::heard)
            activeProfile = known(browsing.id) ?: browsing
        } else enter(api, fresh)
    }

    suspend fun signIn(server: String, email: String, password: String) {
        val endpoint = secure(server)
        val request = SignInRequest(email.trim(), password, deviceName, Platform.android)
        val result: SignInResult
        try {
            result = Api(endpoint, null, http).call { auth.signIn(request) }
        } catch (e: Exception) {
            throw AppError.from(e)
        }
        adopt(endpoint, result)
    }

    /** Who an invite is for and who sent it, asked before any account exists. */
    suspend fun joinPreview(server: String, code: String): JoinPreview {
        val endpoint = secure(server)
        val canonical = JoinCode.normalize(code) ?: throw AppError.InviteInvalid
        return try {
            Api(endpoint, null, http).call { auth.getJoin(canonical) }
        } catch (e: Exception) {
            throw if (ApiError.from(e)?.status == 404) AppError.InviteInvalid else AppError.from(e)
        }
    }

    /** Creates the invited adult's account with the code, which it uses up, and signs in. */
    suspend fun acceptJoin(server: String, code: String, name: String, password: String) {
        val endpoint = secure(server)
        val canonical = JoinCode.normalize(code) ?: throw AppError.InviteInvalid
        val request = AcceptRequest(name, password, deviceName, Platform.android)
        val result: SignInResult
        try {
            result = Api(endpoint, null, http).call { auth.acceptJoin(canonical, request) }
        } catch (e: Exception) {
            throw if (ApiError.from(e)?.status == 404) AppError.InviteInvalid else AppError.from(e)
        }
        adopt(endpoint, result)
    }

    /** The server a [check] of the address typed allows, the only place a credential is sent. */
    private suspend fun secure(server: String): ServerEndpoint {
        val found = check(server)
        if (!found.allowed) throw AppError.NotEncrypted
        return found.endpoint
    }

    /**
     * Keeps the session a sign-in or join returned, then asks which household this device is in
     * when the adult is in several, else who's watching.
     */
    private suspend fun adopt(endpoint: ServerEndpoint, result: SignInResult) {
        if (store.server != endpoint.base) nameServer(null)
        store.server = endpoint.base
        store.token = result.token
        // A token the store does not keep is signed out at once: the next launch would find no
        // token and land on sign-in unexplained.
        if (store.token != result.token) {
            runCatching { Api(endpoint, result.token, http).call { auth.signOut() } }
            throw AppError.TokenNotKept
        }
        connect(endpoint, result.token, fresh = true)
        val api = Api(endpoint, result.token, http, ::lockedOut, cache, ::unreachable)
        val choices = result.households.orEmpty()
        if (choices.size > 1) {
            this.api = api
            arrived = result.me
            households = choices
            phase = Phase.ChoosingHousehold
        } else enter(api, result.me)
        refreshName(api)
    }

    /** Puts this device in [household], one of [households], then asks who's watching there. */
    suspend fun chooseHousehold(household: HouseholdChoice) {
        val api = signedIn()
        val moving = household != households.firstOrNull()
        // What is unsent belongs to the household the device is leaving.
        val sync = sync?.takeIf { moving && !it.replica.isEmpty }
        if (sync != null && sync.queue.flush() != ActionQueue.Flush.Done)
            throw AppError(
                "Changes made here haven't reached the server yet. Try again once it's back.",
            )
        val me =
            arrived.takeIf { !moving }
                ?: try {
                    api.call { profiles.moveDevice(DeviceHouseholdInput(household.id)) }
                    api.call { auth.getMe() }.also { sync?.reset() }
                } catch (e: Exception) {
                    throw AppError.from(e, AppError.SignedOut)
                }
        arrived = null
        households = emptyList()
        enter(api, me)
    }

    /**
     * Asks who's watching again once the active profile left the device's household; the server
     * signs out a device of their own there.
     */
    suspend fun reenter() {
        val api = signedIn()
        val me =
            try {
                api.call { auth.getMe() }
            } catch (e: Exception) {
                if (ApiError.from(e)?.code == "unauthorized") return signOut()
                throw AppError.from(e, AppError.SignedOut)
            }
        enter(api, me)
    }

    /** Switches this device to a profile; the server checks the PIN. */
    suspend fun choose(profile: Account, pin: String? = null) {
        if (offline) {
            // With no server to check it, a PIN is never taken on trust.
            if (profile.hasPin) throw AppError.PinNeedsServer
            activeProfile = profile
            cache?.profile = profile.id
            phase = Phase.Browsing
            return
        }
        unlock(profile, pin)
        activeProfile = profile
        phase = Phase.Browsing
    }

    /**
     * Makes a profile the server's active one and unlocks this device, staying on Who's watching.
     */
    suspend fun unlock(profile: Account, pin: String? = null) {
        val api = signedIn()
        // Who's watching shows before its lock is answered; a lock the server took after this
        // unlock would undo it.
        locking?.await()
        try {
            api.call { profiles.unlockProfile(profile.id, UnlockRequest(pin)) }
        } catch (e: Exception) {
            if (ApiError.from(e)?.code == "forbidden") throw AppError.WrongPin
            // Out of reach, a profile without a PIN is switched to on this device alone.
            val failure = AppError.from(e, AppError.SignedOut)
            if (failure != AppError.Unreachable || profile.hasPin) throw failure
        }
        me = me?.copy(activeProfileId = profile.id, locked = false)?.also(::keep)
    }

    suspend fun switchProfile() {
        if (me == null) return
        pinFor = null
        lock()
        activeProfile = null
        phase = Phase.ChoosingProfile
    }

    /**
     * Holds this device at Who's watching; a server that does not answer stays as it was. The
     * household kept for offline is held regardless, so no relaunch without a server skips a PIN.
     */
    suspend fun lock() {
        me?.let { keep(it.copy(locked = true)) }
        if (offline) {
            cache?.profile = null
            return
        }
        val api = api ?: return
        val sent = CompletableDeferred<Unit>()
        locking = sent
        try {
            runCatching { api.call { profiles.lockDevice() } }
                .onSuccess { me = me?.copy(locked = true) }
        } finally {
            sent.complete(Unit)
        }
    }

    /** The lock last sent, which an unlock waits on. */
    private var locking: CompletableDeferred<Unit>? = null

    suspend fun suggestCeilings(form: AddKidForm): CeilingSuggestion? = runCatching {
        signedIn().call { profiles.suggestCeilings(form.birthday) }
    }
        .getOrNull()

    suspend fun addKid(form: AddKidForm) {
        val api = signedIn()
        try {
            val kid =
                form.made?.also { api.call { profiles.replaceProfile(it.id, form.input) } }
                    ?: api.call { profiles.createProfile(form.input) }.also { form.made = it }
            if (form.requirePin) api.call { profiles.setProfilePin(kid.id, PinRequest(form.pin)) }
            me = api.call { auth.getMe() }.also(::heard)
        } catch (e: Exception) {
            if (form.made != null) runCatching { me = api.call { auth.getMe() }.also(::heard) }
            throw AppError.from(e, AppError.SignedOut)
        }
    }

    /**
     * Saves a profile's color, its Autoplay, its skip amounts or, for an adult's own, whether kids'
     * content is hidden, then reads the household again so every avatar shows it.
     */
    suspend fun setPreferences(
        profile: Account,
        color: String? = null,
        hideKidsContent: Boolean? = null,
        autoplay: Boolean? = null,
        skipForward: SkipSeconds? = null,
        skipBack: SkipSeconds? = null,
    ) {
        val api = signedIn()
        try {
            api.call {
                profiles.setProfilePreferences(
                    profile.id,
                    ProfilePreferences(color, hideKidsContent, autoplay, skipForward, skipBack),
                )
            }
            me = api.call { auth.getMe() }.also(::heard)
            activeProfile = activeProfile?.let { active -> known(active.id) ?: active }
        } catch (e: Exception) {
            throw AppError.from(e, AppError.SignedOut)
        }
    }

    private fun recallSections() {
        librarySections = LibrarySection.visible(store.server?.let(store::libraryKinds))
    }

    /** A server that cannot answer keeps the sections as they were. */
    suspend fun loadLibrarySections() {
        val api = api?.takeIf { !offline } ?: return
        val kinds =
            runCatching {
                pages { o ->
                    api.call { libraries.listLibraries(CatalogModel.PAGE, o ?: 0) }
                        .let { it.items to it.nextOffset }
                }
            }
                .getOrNull()
                ?.map { it.kind }
                ?.toSet() ?: return
        store.server?.let { store.setLibraryKinds(it, kinds) }
        librarySections = LibrarySection.visible(kinds)
    }

    /** A library change, or a batch that says to read everything, changes the sections. */
    suspend fun librariesChanged(batch: List<Event>) {
        if (batch.isEmpty() || batch.any { it.kind == EventKind.library }) loadLibrarySections()
    }

    /**
     * What a pull to refresh runs: the kept answers are set aside so every read asks the server,
     * then the sections and [reload] are read, and it returns once both are applied.
     */
    suspend fun refresh(reload: suspend () -> Unit) {
        cache?.expire()
        coroutineScope {
            launch { loadLibrarySections() }
            reload()
        }
    }

    /** Reads the household again after a change made elsewhere; a server that fails keeps it. */
    suspend fun reload() {
        runCatching { signedIn().call { auth.getMe() } }.onSuccess { me = it.also(::keep) }
        activeProfile = activeProfile?.let { active -> known(active.id) ?: active }
    }

    private fun known(id: String): Account? = me?.let { me ->
        me.profiles.firstOrNull { it.id == id } ?: me.account.takeIf { it.id == id }
    }

    /** Signs out here at once; telling the server waits on a server that may not answer. */
    suspend fun signOut() {
        val signedIn = api
        store.token = null
        downloads?.wipe()
        cache?.clear()
        ClientErrors.shared?.clear()
        offline = false
        me = null
        activeProfile = null
        api = null
        phase = Phase.SignedOut
        end(wipe = true)
        runCatching { signedIn?.call { auth.signOut() } }
    }

    /**
     * Opens the sync of a session. A [fresh] sign-in, as to another server or household, starts
     * from no replica.
     */
    private suspend fun connect(endpoint: ServerEndpoint, token: String, fresh: Boolean) {
        val directory = replicaDirectory ?: return
        end(wipe = fresh)
        if (fresh) Replica(directory).wipe()
        sync = SyncSession.open(directory, endpoint, token, http, live, ::signOut)
    }

    /** Ends the open session, if any, as [SyncSession.end]. */
    private suspend fun end(wipe: Boolean) {
        val ending = sync ?: return
        sync = null
        ending.end(wipe)
    }

    fun rememberProfiles(memory: ProfileMemory) {
        me?.let { store.setProfileMemory(memoryKey(it), memory) }
        profileMemory = memory
    }

    private fun memoryKey(me: Me) = "${store.server}/${me.account.id}"

    fun signedIn(): Api = api ?: throw AppError.SignedOut

    /**
     * Keeps [me] in the replica's queue for [browseOffline], so a launch without a server opens as
     * this device stands, and for the downloads, which read it while no screen is up.
     */
    private fun keep(me: Me) {
        val json = DownloadStore.json.encodeToString(Me.serializer(), me)
        downloads?.setMe(json)
        store.server?.let { sync?.replica?.keep(json.toByteArray(), keptMe(it)) }
    }

    /** Keeps the server's answer [me], whose household drops the downloads of profiles it lost. */
    private fun heard(me: Me) {
        keep(me)
        downloads?.prune(me)
    }

    private suspend fun enter(api: Api, me: Me, launching: Boolean = false) {
        this.api = api
        this.me = me
        offline = false
        heard(me)
        recallSections()
        activeProfile = null
        pinFor = null
        profileMemory = store.profileMemory(memoryKey(me))
        if (launching && profileMemory.remember && resume()) return
        phase = Phase.ChoosingProfile
        if (me.locked != true) lock()
    }

    /**
     * Continues as the server's active profile, the one last active on this device. False leaves
     * Who's watching to show.
     */
    private suspend fun resume(): Boolean {
        val last = profiles.firstOrNull { it.id == me?.activeProfileId } ?: return false
        if (asksPin(last)) {
            pinFor = last
            return false
        }
        if (locked && runCatching { unlock(last) }.isFailure) return false
        activeProfile = last
        phase = Phase.Browsing
        return true
    }

    /**
     * Whether continuing as [profile] asks its PIN: on a locked device, since the server unlocks a
     * PIN profile only with it, or with Skip PIN off.
     */
    private fun asksPin(profile: Account) = profile.hasPin && (locked || !profileMemory.skipPin)

    /** The server answered device_locked, so another profile must be picked. */
    private fun lockedOut() {
        if (me == null) return
        me = me?.copy(locked = true)?.also(::keep)
        activeProfile = null
        pinFor = null
        phase = Phase.ChoosingProfile
    }

    companion object {
        /** The key the replica's queue keeps the server at [base]'s last Me under. */
        fun keptMe(base: String) = "me $base"
    }
}
