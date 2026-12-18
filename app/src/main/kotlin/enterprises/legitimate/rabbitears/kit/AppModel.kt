package enterprises.legitimate.rabbitears.kit

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import enterprises.legitimate.rabbitears.api.models.AcceptRequest
import enterprises.legitimate.rabbitears.api.models.Account
import enterprises.legitimate.rabbitears.api.models.AccountKind
import enterprises.legitimate.rabbitears.api.models.DeviceHouseholdInput
import enterprises.legitimate.rabbitears.api.models.DeviceLinkCreated
import enterprises.legitimate.rabbitears.api.models.DeviceLinkInput
import enterprises.legitimate.rabbitears.api.models.DeviceLinkStatus
import enterprises.legitimate.rabbitears.api.models.Event
import enterprises.legitimate.rabbitears.api.models.EventKind
import enterprises.legitimate.rabbitears.api.models.HouseholdChoice
import enterprises.legitimate.rabbitears.api.models.JoinPreview
import enterprises.legitimate.rabbitears.api.models.Me
import enterprises.legitimate.rabbitears.api.models.Platform
import enterprises.legitimate.rabbitears.api.models.ProfilePreferences
import enterprises.legitimate.rabbitears.api.models.SignInRequest
import enterprises.legitimate.rabbitears.api.models.SignInResult
import enterprises.legitimate.rabbitears.api.models.SkipSeconds
import enterprises.legitimate.rabbitears.api.models.UnlockRequest
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.time.ZoneId
import java.util.concurrent.Executors
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/** The signed-in state of this device: which server, which household, which profile is watching. */
class AppModel(
    private val store: CredentialStore,
    private val deviceName: String,
    private val http: OkHttpClient = Api.shared,
    /** This device's downloads, which outlast a server out of reach and go with the sign-in. */
    private val downloads: DownloadStore? = null,
    /** Where the signed-in server's replica is kept; none syncs without it. */
    private val replicaDirectory: File? = null,
    /** The splash over each launch and each start of browsing. */
    val launching: LaunchProgress = LaunchProgress(),
    /** Browses the local network for a server that moved; none rediscovers without it. */
    private val browser: Browser? = null,
    /** Forgets the device-local choices this model does not keep, on [Clearing.Reset]. */
    private val forgetChoices: () -> Unit = {},
    /** Remember profile and Skip PIN for an adult who has set neither on this device. */
    rememberProfileByDefault: Boolean = true,
) {
    private val blankMemory = ProfileMemory(rememberProfileByDefault, rememberProfileByDefault)

    init {
        route()
    }

    /**
     * Puts the stored session's route in place, for every token-carrying client of this process,
     * the download worker's too.
     */
    private fun route() {
        val key = store.server?.let(ServerEndpoint::parse)
        ServerRoute.current = key?.let {
            ServerRoute(
                it,
                store.serverAddress?.let(ServerEndpoint::parse) ?: it,
                store.serverId,
                store.serverPin,
                browser?.let { b -> Rediscovery(b, http) },
                moved = { at -> if (store.server == key.base) store.serverAddress = at.base },
            )
        }
    }

    /**
     * The first Me with the server's key a session hears, as one stored before servers had keys
     * does: its id and pin are kept, and a plain-http session moves to TLS with that pin, its
     * opt-in dropped. A stored pin is never replaced.
     */
    private fun learnKey(me: Me) {
        val key = me.serverKey ?: return
        if (store.serverPin != null || store.token == null) return
        store.serverId = key.serverId
        store.serverPin = key.spkiSha256
        store.server?.let(store::forgetPlainHttp)
        route()
    }

    /**
     * Goes back to a public server's own address after rediscovery found it on the local network,
     * once that answers as the server, and reads Me again there.
     */
    suspend fun returnToPublic() {
        if (ServerRoute.current?.returnToStored(http) == true && api != null) reload()
    }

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
    val live = LiveFeed()

    /** Browsing goes on under the splash or brings it back; any other screen hands off to it. */
    var phase: Phase
        get() = phaseShown
        private set(value) {
            if (value == phaseShown) return
            phaseShown = value
            when (value) {
                Phase.Starting -> {}
                Phase.Browsing -> launching.browse()
                else -> launching.handOff()
            }
        }

    private var phaseShown by mutableStateOf(Phase.Starting)

    /** The link waiting for a profile and its catalog, held in memory; a later one replaces it. */
    var link by mutableStateOf<DeepLink?>(null)

    /** Browsing what is downloaded, the server out of reach; [reconnect] tries it again. */
    var offline by mutableStateOf(false)
        private set

    var me by mutableStateOf<Me?>(null)
        private set

    /** Also whom the replica's people views show. */
    var activeProfile: Account?
        get() = activeShown
        private set(value) {
            activeShown = value
            sync?.replica?.profile = value?.id
            live.profile = value?.id
        }

    private var activeShown by mutableStateOf<Account?>(null)

    var api by mutableStateOf<Api?>(null)
        private set

    var sync: SyncSession? = null
        private set

    /** Held while a session ends or opens: both use the one replica directory. */
    private val turnover = Mutex()

    /**
     * Whether the replica waits for a snapshot, as after an update drops one this build can't read.
     */
    val needsLibrary: Boolean
        get() = sync?.replica?.isEmpty == true

    /**
     * The sections the server has a library for: every one until it has answered, and from the last
     * answer for this server on a later launch, so destinations do not flash in and out.
     */
    var librarySections by mutableStateOf(LibrarySection.entries.toSet())
        private set

    /** The signed-in adult's Remember profile and Skip PIN on this device. */
    var profileMemory by mutableStateOf(blankMemory)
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

    /** Held at Who's watching by the server until a profile is unlocked. */
    val locked: Boolean
        get() = me?.locked == true

    val isKid: Boolean
        get() = activeProfile?.kind == AccountKind.kid

    val householdName: String?
        get() = me?.let { it.household?.name ?: it.account.name }

    /** Where the server was last reached, for the Server field. */
    val lastServer: String
        get() = (store.serverAddress ?: store.server).orEmpty()

    /** What the server last called itself, stored so it shows before the network answers. */
    var serverName by mutableStateOf(store.serverName)
        private set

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
            ?: serverName?.takeIf { reached(ServerEndpoint.parse(lastServer)) }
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
            .copy(
                allowed =
                    found.allowed ||
                        store.plainHttp(base) ||
                        (store.server == base && store.serverPin == null),
            )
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

    private fun nameServer(name: String?, zone: String? = null, public: String? = null) {
        serverName = name?.takeIf { it.isNotBlank() }
        store.serverName = serverName
        store.serverZone = zone
        store.serverPublicUrl = public
    }

    /** The server's version, as its last health answer in this launch said; none before one. */
    var serverVersion by mutableStateOf<String?>(null)
        private set

    /** The server's address from outside its network, as it last reported it. */
    val serverPublicUrl: String?
        get() = store.serverPublicUrl

    /**
     * The zone station days and hours are in: the server's, else, when it names none, this
     * device's.
     */
    val serverZone: ZoneId
        get() =
            store.serverZone?.let { runCatching { ZoneId.of(it) }.getOrNull() }
                ?: ZoneId.systemDefault()

    /** Best effort: a server out of reach keeps the name and zone last stored. */
    private suspend fun refreshName(api: Api) {
        runCatching { api.call { system.getHealth() } }
            .onSuccess {
                nameServer(it.serverName, it.timeZone, it.publicUrl?.toString())
                serverVersion = it.version
            }
    }

    /** Held while [restore] runs, which the activity and Android Auto may each start. */
    private val restoring = Mutex()

    /**
     * Resumes the stored session, or asks to sign in when there is none or it was revoked. With the
     * last Me kept, it opens on that at once and takes the server's when it comes. Asked while one
     * runs, it waits for that one instead.
     */
    suspend fun restore() {
        if (!restoring.tryLock()) return restoring.withLock {}
        try {
            resumeSession()
        } finally {
            restoring.unlock()
        }
    }

    private suspend fun resumeSession() {
        val server = store.server?.let(ServerEndpoint::parse)
        val token = store.token
        route()
        if (server == null || token == null) {
            launching.start(emptyList())
            phase = Phase.SignedOut
            return
        }
        launching.start(listOf(LaunchStage.Opening, LaunchStage.Loading, LaunchStage.Home))
        launching.begin(LaunchStage.Opening)
        phase = Phase.Starting
        val api = Api(server, token, http, ::lockedOut, ::unreachable)
        connect(server, token, fresh = false)
        val kept = kept()
        if (kept != null) {
            enter(api, kept, launching = true)
            refresh(api)
            refreshName(api)
            return
        }
        launching.begin(LaunchStage.Account)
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
    private suspend fun kept(): Me? {
        val replica = sync?.replica ?: return null
        if (!hasDownloads() && replica.isEmpty) return null
        val key = store.server?.let(::keptMe) ?: return null
        val kept = withContext(keeping) { replica.kept(key) } ?: return null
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
            launching.start(emptyList())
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
        ClientErrors.shared?.clear()
        end(wipe = true)
    }

    /**
     * With the server out of reach, no Me kept in the replica and something downloaded or a
     * replica's snapshot, browses the household as the downloads last kept it: the remembered
     * profile, unless [asksPin], else Who's watching. False leaves nothing to show.
     */
    private suspend fun browseOffline(api: Api): Boolean {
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
        profileMemory = store.profileMemory(memoryKey(me), blankMemory)
        val last = profiles.firstOrNull { it.id == me.activeProfileId }
        if (profileMemory.remember && last != null && !asksPin(last)) {
            activeProfile = last
            phase = Phase.Browsing
        } else phase = Phase.ChoosingProfile
        // With no server to say so, the profile last active browses.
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
     * While browsing offline, asks the server again. Reached, it carries on as the profile
     * browsing, which the server unlocks when it was chosen offline; one the household lost or the
     * server will not unlock goes to Who's watching. The server's unauthorized signs out.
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
        val browsing =
            activeProfile?.let { active ->
                fresh.profiles.firstOrNull {
                    it.id == active.id && !it.pending && it.revokedAt == null
                }
            } ?: return enter(api, fresh)
        if (fresh.activeProfileId != browsing.id || fresh.locked == true) {
            try {
                unlockOnServer(api, browsing, null)
            } catch (e: Exception) {
                // Still out of reach, the next reconnect tries again.
                if (AppError.from(e, AppError.SignedOut) != AppError.Unreachable) enter(api, fresh)
                return
            }
        }
        offline = false
        me = fresh.copy(activeProfileId = browsing.id, locked = false).also(::heard)
        activeProfile = browsing
    }

    suspend fun signIn(server: String, email: String, password: String) {
        val found = secure(server)
        val request = SignInRequest(email.trim(), password, deviceName, Platform.android)
        val result: SignInResult
        try {
            result = Api(found.endpoint, null, client(found)).call { auth.signIn(request) }
        } catch (e: Exception) {
            throw AppError.from(e)
        }
        adopt(found, result)
    }

    /** Asks the server for a code this TV shows, for an adult to approve elsewhere. */
    suspend fun requestLink(server: String): DeviceLinkOffer {
        val found = secure(server)
        val link =
            try {
                Api(found.endpoint, null, client(found)).call {
                    auth.createDeviceLink(DeviceLinkInput(deviceName, Platform.android))
                }
            } catch (e: Exception) {
                throw AppError.from(e)
            }
        val token = URLEncoder.encode(link.pollToken, "UTF-8")
        return DeviceLinkOffer(
            link,
            found.endpoint.resolve("/api/v2/device-links/${link.id}/qr?token=$token"),
        )
    }

    /** The PNG of a link's QR code, fetched trusting only the key the server presented, if any. */
    suspend fun linkQr(offer: DeviceLinkOffer, server: String): ByteArray? {
        val found = secure(server)
        return withContext(Dispatchers.IO) {
            runCatching {
                client(found)
                    .newCall(okhttp3.Request.Builder().url(offer.qrUrl).build())
                    .execute()
                    .use { if (it.isSuccessful) it.body.bytes() else null }
            }
                .getOrNull()
        }
    }

    /**
     * One poll of a link; the answer carrying the sign-in signs this device in without asking which
     * household. A link the server no longer knows, such as one handed over already, reads as
     * expired. A poll that failed on the network or with a 5xx throws what it met, for a retry.
     */
    suspend fun pollLink(link: DeviceLinkCreated, server: String): DeviceLinkStatus {
        val found = secure(server)
        val poll =
            try {
                Api(found.endpoint, null, client(found)).call {
                    auth.pollDeviceLink(linkId = link.id, token = link.pollToken)
                }
            } catch (e: Exception) {
                val status = ApiError.from(e)?.status
                if (status == 404) return DeviceLinkStatus.expired
                // Left as thrown, so the caller can tell a poll worth repeating.
                if (e is IOException || status in 500..599) throw e
                throw AppError.from(e)
            }
        // Whatever fails after the approval is final: the link is spent.
        poll.signIn?.let {
            try {
                adopt(found, it, askHousehold = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw AppError.from(e)
            }
        }
        return poll.status
    }

    /** Who an invite is for and who sent it, asked before any account exists. */
    suspend fun joinPreview(server: String, code: String): JoinPreview {
        val found = secure(server)
        val canonical = JoinCode.normalize(code) ?: throw AppError.InviteInvalid
        return try {
            Api(found.endpoint, null, client(found)).call { auth.getJoin(canonical) }
        } catch (e: Exception) {
            throw if (ApiError.from(e)?.status == 404) AppError.InviteInvalid else AppError.from(e)
        }
    }

    /** Creates the invited adult's account with the code, which it uses up, and signs in. */
    suspend fun acceptJoin(server: String, code: String, name: String, password: String) {
        val found = secure(server)
        val canonical = JoinCode.normalize(code) ?: throw AppError.InviteInvalid
        val request = AcceptRequest(name, password, deviceName, Platform.android)
        val result: SignInResult
        try {
            result =
                Api(found.endpoint, null, client(found)).call {
                    auth.acceptJoin(code = canonical, acceptRequest = request)
                }
        } catch (e: Exception) {
            throw if (ApiError.from(e)?.status == 404) AppError.InviteInvalid else AppError.from(e)
        }
        adopt(found, result)
    }

    /** The server a [check] of the address typed allows, the only place a credential is sent. */
    private suspend fun secure(server: String): ServerCheck {
        val found = check(server)
        if (!found.allowed) throw AppError.NotEncrypted
        return found
    }

    /** A client for what [found] allows: one trusting only the key it presented, when it did. */
    private fun client(found: ServerCheck): OkHttpClient =
        found.pin?.let { http.newBuilder().trusting(pinned(it)).build() } ?: http

    /**
     * Keeps the session a sign-in or join returned, then asks which household this device is in
     * when the adult is in several, else who's watching. A LAN server's answer must name the key it
     * presented, or nothing is kept; its session is keyed by its plain-http address, where streams
     * go.
     */
    private suspend fun adopt(
        found: ServerCheck,
        result: SignInResult,
        askHousehold: Boolean = true,
    ) {
        val key = result.me.serverKey
        if (found.pin != null && key?.spkiSha256 != found.pin) throw AppError.KeyMismatch
        val endpoint = if (found.pin != null) found.endpoint.plain else found.endpoint
        if (store.server != endpoint.base) nameServer(null)
        store.server = endpoint.base
        store.serverAddress = null
        store.serverId = key?.serverId
        store.serverPin = key?.spkiSha256
        route()
        store.token = result.token
        // A token the store does not keep is signed out at once: the next launch would find no
        // token and land on sign-in unexplained.
        if (store.token != result.token) {
            runCatching { Api(endpoint, result.token, http).call { auth.signOut() } }
            throw AppError.TokenNotKept
        }
        connect(endpoint, result.token, fresh = true)
        val api = Api(endpoint, result.token, http, ::lockedOut, ::unreachable)
        // Before the phase moves: the sign-in screen's own scope ends with it.
        refreshName(api)
        val choices = result.households.orEmpty()
        if (askHousehold && choices.size > 1) {
            this.api = api
            arrived = result.me
            households = choices
            phase = Phase.ChoosingHousehold
        } else enter(api, result.me)
    }

    /** Puts this device in [household], one of [households], then asks who's watching there. */
    suspend fun chooseHousehold(household: HouseholdChoice) {
        val api = signedIn()
        val moving = household != households.firstOrNull()
        // What is unsent belongs to the household the device is leaving.
        val sync = sync?.takeIf { moving && !it.replica.isEmpty }
        if (sync != null && sync.queue.flush() != ActionQueue.Flush.Done)
            throw AppError(
                "Changes made here haven’t reached the server yet. Try again once it’s back.",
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
            if (hasPin(profile)) throw AppError.PinNeedsServer
            activeProfile = profile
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
            unlockOnServer(api, profile, pin)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A cancelled request fails as an IOException, which is not the server out of reach.
            currentCoroutineContext().ensureActive()
            if (ApiError.from(e)?.code == "forbidden") throw AppError.WrongPin
            // Out of reach, a profile without a PIN is switched to on this device alone, and
            // [reconnect] makes it the server's once the server answers.
            val failure = AppError.from(e, AppError.SignedOut)
            if (failure != AppError.Unreachable || hasPin(profile)) throw failure
            offline = true
        }
        me = me?.copy(activeProfileId = profile.id, locked = false)?.also(::keep)
    }

    /**
     * Sends the queue, then makes [profile] the server's active one: the server refuses a PIN
     * profile's queued actions once another is active or the device is locked.
     */
    private suspend fun unlockOnServer(api: Api, profile: Account, pin: String?) {
        if (flushQueue() == ActionQueue.Flush.Offline) throw AppError.Unreachable
        api.call {
            profiles.unlockProfile(profileId = profile.id, unlockRequest = UnlockRequest(pin))
        }
    }

    /** Sends what waits in the queue; null without a replica to send it against. */
    private suspend fun flushQueue(): ActionQueue.Flush? =
        sync?.takeIf { !it.replica.isEmpty }?.queue?.flush()

    /**
     * Whether [profile] has a PIN as the replica, kept current by sync, says; one it lacks has a
     * PIN. Without a replica, as the household was last read.
     */
    private suspend fun hasPin(profile: Account): Boolean {
        val replica = sync?.replica?.takeIf { !it.isEmpty } ?: return profile.hasPin
        return runCatching {
            replica.read { db ->
                db.rows("SELECT has_pin FROM account WHERE id = ?", ReplicaRows.id(profile.id)) {
                        it.isNull(0) || it.getLong(0) != 0L
                    }
                    .firstOrNull()
            }
        }
            .getOrNull() ?: true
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
    suspend fun lock() = lock(pendingLock())

    private fun pendingLock() = CompletableDeferred<Unit>().also { locking = it }

    /** Completes [sent], already [locking], however the lock ends. */
    private suspend fun lock(sent: CompletableDeferred<Unit>) {
        try {
            me?.let { keep(it.copy(locked = true)) }
            // Written before Who's watching shows, so an app killed there still asks the PIN.
            withContext(keeping) {}
            if (offline) return
            val api = api ?: return
            // A PIN profile's queued actions are refused once the device is locked.
            flushQueue()
            runCatching { api.call { profiles.lockDevice() } }
                .onSuccess { me = me?.copy(locked = true) }
        } finally {
            sent.complete(Unit)
        }
    }

    /** The lock last begun, which an unlock waits on. */
    @Volatile private var locking: CompletableDeferred<Unit>? = null

    /**
     * Saves a profile's color, as the server's uppercase hex, its Autoplay, its skip amounts or,
     * for an adult's own, whether kids' content is hidden: here at once, offline too, and queued.
     * Then reads the household again so every avatar shows it.
     */
    suspend fun setPreferences(
        profile: Account,
        color: String? = null,
        hideKidsContent: Boolean? = null,
        autoplay: Boolean? = null,
        skipForward: SkipSeconds? = null,
        skipBack: SkipSeconds? = null,
        /** A language, or blank to clear it. */
        audioLanguage: String? = null,
        subtitleLanguage: String? = null,
    ) {
        val queue = sync?.queue ?: throw AppError.SignedOut
        try {
            queue.setProfilePreferences(
                ProfilePreferences(
                    color?.uppercase(),
                    hideKidsContent,
                    autoplay,
                    skipForward,
                    skipBack,
                    audioLanguage = audioLanguage,
                    subtitleLanguage = subtitleLanguage,
                ),
                profile.id,
            )
        } catch (e: Exception) {
            throw AppError.from(e, AppError.SignedOut)
        }
        reload()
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
                    api.call { libraries.listLibraries(limit = Paging.PAGE, offset = o ?: 0) }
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

    /** What a pull to refresh runs: the sections and [reload], returning once both are applied. */
    suspend fun refresh(reload: suspend () -> Unit) {
        coroutineScope {
            launch { loadLibrarySections() }
            reload()
        }
    }

    /**
     * Reads the household again after a change made elsewhere; a server that fails, or none
     * offline, keeps it. Each profile's own settings are then the replica's, which hold this
     * device's unsent changes.
     */
    suspend fun reload() {
        if (!offline)
            runCatching { signedIn().call { auth.getMe() } }
                .onSuccess {
                    learnKey(it)
                    me = it
                }
        me = me?.let { settled(it) }?.also(::keep)
        activeProfile = activeProfile?.let { active -> known(active.id) ?: active }
    }

    /**
     * [me] with each profile's color, Autoplay, skip amounts and an adult's Hide kids' content as
     * the replica's account rows hold them; a profile with no row, or no replica, keeps the
     * server's.
     */
    private suspend fun settled(me: Me): Me {
        class Settings(
            val color: String?,
            val hide: Boolean,
            val autoplay: Boolean,
            val forward: Long?,
            val back: Long?,
            val audio: String?,
            val subtitle: String?,
        )
        val replica = sync?.replica?.takeIf { !it.isEmpty } ?: return me
        val rows =
            runCatching {
                replica.read { db ->
                    (listOf(me.account) + me.profiles)
                        .mapNotNull { profile ->
                            val id = Uid.bytes(profile.id) ?: return@mapNotNull null
                            db.rows(
                                    "SELECT color, hide_kids_content, no_autoplay, " +
                                        "skip_forward_seconds, skip_back_seconds, " +
                                        "audio_language, subtitle_language " +
                                        "FROM account WHERE id = ?",
                                    id,
                                ) {
                                    Settings(
                                        if (it.isNull(0)) null else it.getText(0),
                                        !it.isNull(1) && it.getLong(1) != 0L,
                                        it.isNull(2) || it.getLong(2) == 0L,
                                        if (it.isNull(3)) null else it.getLong(3),
                                        if (it.isNull(4)) null else it.getLong(4),
                                        if (it.isNull(5)) null else it.getText(5),
                                        if (it.isNull(6)) null else it.getText(6),
                                    )
                                }
                                .firstOrNull()
                                ?.let { profile.id to it }
                        }
                        .toMap()
                }
            }
                .getOrNull() ?: return me
        fun skip(seconds: Long?) = SkipSeconds.entries.firstOrNull { it.value.toLong() == seconds }
        fun settle(profile: Account): Account {
            val row = rows[profile.id] ?: return profile
            return profile.copy(
                color = row.color?.takeIf { it.isNotEmpty() } ?: profile.color,
                autoplay = row.autoplay,
                skipForwardSeconds = skip(row.forward) ?: profile.skipForwardSeconds,
                skipBackSeconds = skip(row.back) ?: profile.skipBackSeconds,
                audioLanguage = row.audio?.takeIf { it.isNotEmpty() },
                subtitleLanguage = row.subtitle?.takeIf { it.isNotEmpty() },
                hideKidsContent =
                    if (profile.kind == AccountKind.adult) row.hide else profile.hideKidsContent,
            )
        }
        return me.copy(account = settle(me.account), profiles = me.profiles.map(::settle))
    }

    private fun known(id: String): Account? = me?.let { me ->
        me.profiles.firstOrNull { it.id == id } ?: me.account.takeIf { it.id == id }
    }

    /**
     * Signs out here at once; telling the server waits on a server that may not answer. With
     * [reset], unsent changes are dropped unsent, nothing this device kept stays, the server is
     * told only when it was reachable, and the app returns to its first run.
     */
    suspend fun signOut(reset: Boolean = false) {
        val signedIn = api
        val reachable = !offline
        store.token = null
        downloads?.wipe(settings = reset)
        ClientErrors.shared?.clear()
        offline = false
        me = null
        activeProfile = null
        api = null
        phase = Phase.SignedOut
        end(wipe = true, flush = !reset)
        if (reset) {
            store.clear()
            route()
            forgetChoices()
            checked = null
            profileMemory = blankMemory
            pinFor = null
            link = null
            http.cache?.let { runCatching { it.evictAll() } }
            serverName = null
            serverVersion = null
        }
        if (!reset || reachable) runCatching { signedIn?.call { auth.signOut() } }
    }

    /** The changes made here that the server has not taken yet. */
    suspend fun unsentChanges(): Int {
        val replica = sync?.replica?.takeIf { !it.isEmpty } ?: return 0
        return runCatching {
                replica.read { db ->
                    db.rows(ActionQueue.CHANGES_QUEUED) { it.getLong(0).toInt() }.single()
                }
            }
            .getOrDefault(0)
    }

    /**
     * Removes what this device keeps from the server, as [clearing] says, and loads it again: the
     * replica, with the changes still unsent, goes at once, and so do the HTTP cache and, for
     * [Clearing.All], every download, while the sign-in, the profile and the choices stay. The
     * splash shows while the snapshot comes; the server is asked for Me again, and a profile it no
     * longer has chosen goes to Who's watching. [Clearing.Reset] signs out instead.
     *
     * @throws AppError.Unreachable while offline, since what goes could not come back.
     */
    suspend fun clear(clearing: Clearing) {
        if (clearing == Clearing.Reset) return withContext(NonCancellable) { signOut(reset = true) }
        val api = signedIn()
        val profile = activeProfile ?: throw AppError.SignedOut
        if (offline) throw AppError.Unreachable
        val endpoint = store.server?.let(ServerEndpoint::parse) ?: throw AppError.SignedOut
        val token = store.token ?: throw AppError.SignedOut
        // The screens end with the splash, so nothing the caller's scope runs may end this halfway.
        withContext(NonCancellable) {
            launching.start(listOf(LaunchStage.Updating, LaunchStage.Loading, LaunchStage.Home))
            phase = Phase.Starting
            http.cache?.let { runCatching { it.evictAll() } }
            if (clearing == Clearing.All) downloads?.removeAll()
            connect(endpoint, token, fresh = true, flush = false, refreshed = true)
            val fresh =
                try {
                    api.call { auth.getMe() }
                } catch (e: Exception) {
                    if (ApiError.from(e)?.code == "unauthorized") {
                        forget()
                        me = null
                        activeProfile = null
                        this@AppModel.api = null
                        phase = Phase.SignedOut
                    } else phase = Phase.Unreachable
                    return@withContext
                }
            val active =
                fresh.profiles.firstOrNull {
                    it.id == profile.id && !it.pending && it.revokedAt == null
                }
            if (active == null || fresh.activeProfileId != profile.id || fresh.locked == true)
                return@withContext enter(api, fresh)
            me = fresh.also(::heard)
            activeProfile = active
            phase = Phase.Browsing
        }
    }

    /**
     * Opens the sync of a session. A [fresh] sign-in, as to another server or household, starts
     * from no replica.
     */
    private suspend fun connect(
        endpoint: ServerEndpoint,
        token: String,
        fresh: Boolean,
        /** Whether unsent changes get their last chance to reach the server first. */
        flush: Boolean = true,
        /** Whether the replica goes on purpose, for the splash to say it updates. */
        refreshed: Boolean = false,
    ) {
        val directory = replicaDirectory ?: return
        turnover.withLock {
            ending(wipe = fresh, flush = flush)
            if (fresh) Replica(directory).wipe()
            sync =
                SyncSession.open(
                    directory,
                    endpoint,
                    token,
                    http,
                    live,
                    { signOut() },
                    refreshed,
                    activeProfile?.id,
                )
        }
    }

    private suspend fun end(wipe: Boolean, flush: Boolean = true) = turnover.withLock {
        ending(wipe, flush)
    }

    /** Under [turnover]. */
    private suspend fun ending(wipe: Boolean, flush: Boolean = true) {
        val ending = sync ?: return
        sync = null
        // Its Me still being kept would write the queue back after the wipe. Nested, so a cancelled
        // caller is not thrown out on the way back, before the session ends.
        withContext(NonCancellable) { withContext(keeping) {} }
        ending.end(wipe, flush)
    }

    fun rememberProfiles(memory: ProfileMemory) {
        me?.let { store.setProfileMemory(memoryKey(it), memory) }
        profileMemory = memory
    }

    private fun memoryKey(me: Me) = "${store.server}/${me.account.id}"

    fun signedIn(): Api = api ?: throw AppError.SignedOut

    /**
     * Keeps [me] in the replica's queue for [browseOffline], so a launch without a server opens as
     * this device stands, and for the downloads, which read it while no screen is up. The queue is
     * written on [keeping], off the caller's thread: the sync writer can hold it for seconds.
     */
    private fun keep(me: Me) {
        val json = DownloadStore.json.encodeToString(Me.serializer(), me)
        downloads?.setMe(json)
        val replica = sync?.replica ?: return
        val key = keptMe(store.server ?: return)
        keeping.executor.execute { replica.keep(json.toByteArray(), key) }
    }

    /** Keeps the server's answer [me], whose household drops the downloads of profiles it lost. */
    private fun heard(me: Me) {
        learnKey(me)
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
        profileMemory = store.profileMemory(memoryKey(me), blankMemory)
        if (launching && profileMemory.remember && resume()) return
        // Pending before Who's watching shows, so a profile picked there unlocks only after it.
        val sent = if (me.locked != true) pendingLock() else null
        phase = Phase.ChoosingProfile
        sent?.let { lock(it) }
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
        if (locked) {
            launching.begin(LaunchStage.Profile)
            try {
                unlock(last)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return false
            }
        }
        activeProfile = last
        phase = Phase.Browsing
        return true
    }

    /**
     * Whether continuing as [profile] asks its PIN: on a locked device, since the server unlocks a
     * PIN profile only with it, or with Skip PIN off.
     */
    private suspend fun asksPin(profile: Account) =
        hasPin(profile) && (locked || !profileMemory.skipPin)

    /**
     * The server answered device_locked, so another profile must be picked, with the server: no
     * [reconnect] runs at Who's watching.
     */
    private fun lockedOut() {
        if (me == null) return
        offline = false
        me = me?.copy(locked = true)?.also(::keep)
        activeProfile = null
        pinFor = null
        phase = Phase.ChoosingProfile
    }

    companion object {
        /**
         * The one thread every model writes and reads its kept Me on: writes land in the order
         * kept, so no older Me, such as an unlocked one, replaces a lock's, and a launch reads the
         * last.
         */
        internal val keeping =
            Executors.newSingleThreadExecutor { Thread(it, "kept-me").apply { isDaemon = true } }
                .asCoroutineDispatcher()

        /** The key the replica's queue keeps the server at [base]'s last Me under. */
        fun keptMe(base: String) = "me $base"

        /** The key the replica's queue keeps [profileId]'s last Home from [base] under. */
        fun keptHome(base: String, profileId: String) = "home $base $profileId"
    }
}
