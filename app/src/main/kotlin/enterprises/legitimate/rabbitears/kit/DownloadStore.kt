package enterprises.legitimate.rabbitears.kit

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import enterprises.legitimate.rabbitears.api.infrastructure.Serializer
import enterprises.legitimate.rabbitears.api.models.DownloadQuality
import enterprises.legitimate.rabbitears.api.models.DownloadTarget
import enterprises.legitimate.rabbitears.api.models.DownloadTitle
import enterprises.legitimate.rabbitears.api.models.Me
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.serialization.Serializable

@Serializable
enum class TitleState {
    Pending,
    WaitingForWifi,
    WaitingForDataSaver,
    WaitingForSpace,
    Downloading,
    OnDevice,
    Failed,
}

/**
 * What one profile asked to keep. A [container] stands: refreshed, it covers what the container
 * holds then. [titles] are the item ids it covers now, after the keep-after-watched policy.
 */
@Serializable
data class DownloadRequest(
    val id: Long,
    val profileId: String,
    val target: DownloadTarget,
    val name: String,
    val container: Boolean,
    val titles: List<String>,
)

@Serializable
data class StoredSubtitle(
    val trackId: String,
    val language: String? = null,
    val title: String? = null,
    val forced: Boolean,
    val file: String,
)

/** The server's claim on a title's file, made as [profileId], the only profile that may use it. */
@Serializable data class Claim(val id: String, val profileId: String)

/**
 * The one copy of a title on this device, whichever requests and profiles cover it. [file] is the
 * name of the media under the store's directory, set once the transfer starts. [claim] is held from
 * when the title is claimed until it is fetched, fails or goes.
 */
@Serializable
data class StoredTitle(
    val itemId: String,
    val kind: DownloadTitle.Kind,
    val libraryId: String,
    val quality: DownloadQuality,
    val editionId: String? = null,
    val runtimeMs: Long? = null,
    val sizeBytes: Long = 0,
    val receivedBytes: Long = 0,
    val state: TitleState = TitleState.Pending,
    val error: String? = null,
    val file: String? = null,
    val etag: String? = null,
    val subtitles: List<StoredSubtitle> = emptyList(),
    val claim: Claim? = null,
) {
    val progress: Double
        get() = if (sizeBytes <= 0) 0.0 else minOf(1.0, receivedBytes.toDouble() / sizeBytes)
}

/**
 * One profile's downloads settings on this device; [keep] is keep-after-watched and [qualities] the
 * quality downloads are kept at, each by library.
 */
@Serializable
data class ProfileDownloadSettings(
    val preferLocal: Boolean = true,
    val keep: Map<String, Boolean> = emptyMap(),
    val dontAskBig: Boolean = false,
    val qualities: Map<String, DownloadQuality> = emptyMap(),
)

/**
 * [keepsWatched] is whether a library no profile set keep-after-watched for keeps watched titles,
 * whatever its kind. A state written before it existed reads false, under which only movies keep.
 */
@Serializable
data class DeviceDownloadSettings(
    val wifiOnly: Boolean = true,
    val keepsWatched: Boolean = false,
)

@Serializable
data class DownloadState(
    val requests: List<DownloadRequest> = emptyList(),
    val titles: Map<String, StoredTitle> = emptyMap(),
    val profiles: Map<String, ProfileDownloadSettings> = emptyMap(),
    val device: DeviceDownloadSettings = DeviceDownloadSettings(),
    /** The signed-in household as last read, for browsing with no server; JSON of a Me. */
    val me: String? = null,
    val nextId: Long = 1,
    /** Claims of titles that went unfetched, for the server to let go of. */
    val releases: List<Claim> = emptyList(),
)

/**
 * This device's downloads under [dir]. A title is stored once and goes, file and all, with the last
 * request covering it. [writer] writes the whole state off the caller's thread, replacing the last
 * whole file, so a crash loses only the latest changes. [free] is the bytes the disk under [dir]
 * can give, which only the system knows: unlimited unless told.
 */
class DownloadStore(
    val dir: File,
    private val free: () -> Long = { Long.MAX_VALUE },
    private val writer: Executor = WRITER,
) {
    private val stateFile = File(dir, "state.json")
    private val dirty = AtomicBoolean()

    var state by mutableStateOf(read())
        private set

    init {
        // What no release reads goes: the metadata folder, and stale fields by writing over them.
        if (stateFile.exists()) {
            writer.execute { File(dir, "meta").deleteRecursively() }
            persist()
        }
    }

    /**
     * Made once per process, before any transfer, so a title still Downloading was cut off by the
     * process dying; it goes back to Pending to resume from its partial file.
     */
    private fun read(): DownloadState = runCatching {
        json.decodeFromString(DownloadState.serializer(), stateFile.readText())
    }
        .getOrDefault(DownloadState(device = FRESH_DEVICE))
        .let { s ->
            s.copy(
                titles =
                    s.titles.mapValues { (_, t) ->
                        if (t.state == TitleState.Downloading) t.copy(state = TitleState.Pending)
                        else t
                    },
            )
        }

    /**
     * Applies [change] and writes the result; titles left uncovered are deleted with it, after the
     * write that no longer lists them, and their claims are kept to be let go of. A change that
     * leaves the state as it was writes nothing.
     */
    @Synchronized
    private fun update(change: (DownloadState) -> DownloadState) {
        val before = state
        val after =
            change(before).let { s ->
                val covered = s.requests.flatMap { it.titles }.toSet()
                val (kept, uncovered) = s.titles.values.partition { it.itemId in covered }
                s.copy(
                    titles = kept.associateBy { it.itemId },
                    releases = s.releases + uncovered.mapNotNull { it.claim },
                )
            }
        if (after == before) return
        state = after
        persist()
        val gone = (before.titles.keys - after.titles.keys).map { before.titles.getValue(it) }
        if (gone.isNotEmpty()) writer.execute { gone.forEach(::deleteFiles) }
    }

    /** Writes the latest state soon; changes made before the write starts share it. */
    private fun persist() {
        if (dirty.compareAndSet(false, true))
            writer.execute {
                dirty.set(false)
                // A write that fails leaves the last whole file, and the next change writes again.
                runCatching {
                    dir.mkdirs()
                    val tmp = File(dir, "state.json.tmp")
                    tmp.writeText(json.encodeToString(DownloadState.serializer(), state))
                    tmp.renameTo(stateFile)
                }
            }
    }

    /** Waits for the changes made so far to be on disk. */
    fun flush() {
        val done = CountDownLatch(1)
        writer.execute { done.countDown() }
        done.await()
    }

    val device: DeviceDownloadSettings
        get() = state.device

    fun settings(profileId: String) = state.profiles[profileId] ?: ProfileDownloadSettings()

    /**
     * The quality [profileId] keeps a library's downloads at; unset, its kind's default; null for a
     * kind this app does not know, which is not downloaded.
     */
    fun quality(profileId: String, libraryId: String, kind: DownloadTitle.Kind): DownloadQuality? =
        settings(profileId).qualities[libraryId]?.takeIf {
            it != DownloadQuality.unknown_default_open_api
        }
            ?: when (kind) {
                DownloadTitle.Kind.movie -> DownloadQuality._1080p
                DownloadTitle.Kind.song -> DownloadQuality.aac256
                DownloadTitle.Kind.episode,
                DownloadTitle.Kind.video -> DownloadQuality._720p
                DownloadTitle.Kind.unknown_default_open_api -> null
            }

    fun setDevice(settings: DeviceDownloadSettings) = update { it.copy(device = settings) }

    fun setSettings(profileId: String, settings: ProfileDownloadSettings) = update {
        it.copy(profiles = it.profiles + (profileId to settings))
    }

    fun requests(profileId: String) = state.requests.filter { it.profileId == profileId }

    fun request(profileId: String, target: DownloadTarget) =
        state.requests.firstOrNull { it.profileId == profileId && it.target == target }

    fun title(itemId: String) = state.titles[itemId]

    fun titles(profileId: String): List<StoredTitle> =
        requests(profileId).flatMap { it.titles }.distinct().mapNotNull { state.titles[it] }

    /** The profile's copy of the title, when it is on the device. */
    fun onDevice(profileId: String, itemId: String): StoredTitle? =
        state.titles[itemId]?.takeIf {
            it.state == TitleState.OnDevice && requests(profileId).any { r -> itemId in r.titles }
        }

    /** The quality of the copy of [itemId] the profile has on the device. */
    fun qualityOf(profileId: String, itemId: String): DownloadQuality? =
        onDevice(profileId, itemId)?.quality

    /**
     * For the artwork badge: a title the profile has on the device, or the profile's request for
     * exactly [target] with every one of its titles on the device.
     */
    fun badged(profileId: String, target: DownloadTarget): Boolean {
        if (target.itemId?.let { onDevice(profileId, it) } != null) return true
        val titles = request(profileId, target)?.titles.orEmpty()
        return titles.isNotEmpty() && titles.all { state.titles[it]?.state == TitleState.OnDevice }
    }

    /** Whether a library's watched titles stay; music always does. */
    fun keeps(profileId: String, libraryId: String, kind: DownloadTitle.Kind): Boolean =
        kind == DownloadTitle.Kind.song ||
            settings(profileId).keep[libraryId]
                ?: (device.keepsWatched || kind == DownloadTitle.Kind.movie)

    /** Whether a request of [count] titles taking [bytes] more is asked about first. */
    fun isBig(profileId: String, count: Int, bytes: Long): Boolean =
        !settings(profileId).dontAskBig && (count > BIG_COUNT || bytes * BIG_SHARE_DIVISOR > disk())

    /** What of [resolved] a request keeps: a container leaves out what its policy removes. */
    fun kept(profileId: String, container: Boolean, resolved: List<DownloadTitle>) =
        resolved.filter {
            it.kind != DownloadTitle.Kind.unknown_default_open_api &&
                it.available &&
                !(container && it.watched && !keeps(profileId, it.libraryId, it.kind))
        }

    fun newBytes(titles: List<DownloadTitle>) =
        titles.filter { it.itemId !in state.titles }.sumOf { it.sizeBytes ?: 0 }

    /**
     * Files the request, or replaces the titles of the profile's request for the same target, with
     * what [resolved] holds now. Titles not yet stored wait as pending.
     */
    fun put(
        profileId: String,
        target: DownloadTarget,
        name: String,
        resolved: List<DownloadTitle>,
    ): DownloadRequest {
        var made: DownloadRequest? = null
        update { s ->
            val existing =
                s.requests.firstOrNull { it.profileId == profileId && it.target == target }
            val container = target.itemId == null || resolved.none { it.itemId == target.itemId }
            val keep = kept(profileId, container, resolved)
            val request =
                existing?.copy(titles = keep.map { it.itemId }, container = container)
                    ?: DownloadRequest(
                        s.nextId,
                        profileId,
                        target,
                        name,
                        container,
                        keep.map { it.itemId },
                    )
            made = request
            val added =
                keep
                    .filter { it.itemId !in s.titles }
                    .mapNotNull { title -> stored(profileId, title)?.let { title.itemId to it } }
                    .toMap()
            s.copy(
                requests =
                    if (existing == null) s.requests + request
                    else s.requests.map { if (it.id == existing.id) request else it },
                titles = s.titles + added,
                nextId = if (existing == null) s.nextId + 1 else s.nextId,
            )
        }
        return made!!
    }

    fun remove(requestId: Long) = update { s ->
        s.copy(requests = s.requests.filter { it.id != requestId })
    }

    /** Takes titles the profile may no longer see out of every request of its. */
    fun drop(profileId: String, itemIds: Collection<String>) = update { s ->
        val gone = itemIds.toSet()
        s.copy(
            requests =
                s.requests.map {
                    if (it.profileId == profileId) it.copy(titles = it.titles - gone) else it
                },
        )
    }

    /**
     * Deletes everything, as on sign-out or a revoked device; the device's settings stay unless
     * [settings] resets them too. The files go on the writer, after the emptied state is on disk,
     * so nothing may bring the old state back once they are gone.
     */
    fun wipe(settings: Boolean = false) {
        update { DownloadState(device = if (settings) FRESH_DEVICE else it.device) }
        writer.execute {
            dir.listFiles()?.filter { it.isDirectory }?.forEach { it.deleteRecursively() }
        }
    }

    /**
     * Deletes every download, as removing each request would, keeping what each profile and the
     * device chose and the household as last read.
     */
    fun removeAll() = update { it.copy(requests = emptyList()) }

    /** Deletes what one profile keeps, as when the server no longer knows it. */
    fun wipe(profileId: String) = update { s ->
        s.copy(
            requests = s.requests.filter { it.profileId != profileId },
            profiles = s.profiles - profileId,
        )
    }

    fun setTitle(itemId: String, change: (StoredTitle) -> StoredTitle) = update { s ->
        val title = s.titles[itemId] ?: return@update s
        s.copy(titles = s.titles + (itemId to change(title)))
    }

    /**
     * Keeps the title's claim. One the title held before, or one for a title gone meanwhile, is
     * kept to be let go of.
     */
    fun claimed(itemId: String, claim: Claim) = update { s ->
        val title = s.titles[itemId] ?: return@update s.copy(releases = s.releases + claim)
        s.copy(
            titles = s.titles + (itemId to title.copy(claim = claim)),
            releases = s.releases + listOfNotNull(title.claim?.takeIf { it != claim }),
        )
    }

    /** The server let go of the claim, or no longer has it. */
    fun released(claim: Claim) = update { s ->
        s.copy(
            titles =
                s.titles.mapValues { (_, t) -> if (t.claim == claim) t.copy(claim = null) else t },
            releases = s.releases - claim,
        )
    }

    /**
     * Notes how much of a title has arrived. Kept in memory and reaching disk with the next write:
     * a resume reads the partial file, not this. A new ETag is written at once, as a resume needs
     * it to know the partial file is still the one asked for.
     */
    @Synchronized
    fun progress(itemId: String, receivedBytes: Long, etag: String?) {
        val title = state.titles[itemId] ?: return
        if (title.etag != etag)
            return setTitle(itemId) { it.copy(receivedBytes = receivedBytes, etag = etag) }
        state =
            state.copy(
                titles = state.titles + (itemId to title.copy(receivedBytes = receivedBytes)),
            )
    }

    fun setMe(me: String?) = update { it.copy(me = me) }

    /**
     * Deletes what each profile the household no longer has keeps. Only the owner's answer lists
     * pending adults, so only it names every profile the household has.
     */
    fun prune(me: Me) {
        if (me.household?.adultId != me.activeProfileId) return
        val known = state.requests.map { it.profileId } + state.profiles.keys
        (known.toSet() - me.profiles.map { it.id }.toSet()).forEach(::wipe)
    }

    /** Bytes the device holds or has set aside for titles under way. */
    val usedBytes: Long
        get() =
            state.titles.values
                .filter { it.state == TitleState.OnDevice || it.state == TitleState.Downloading }
                .sumOf { maxOf(it.sizeBytes, it.receivedBytes) }

    /** The bytes free on the disk under [dir]. */
    private fun disk(): Long {
        // A disk with no directory yet has none to give.
        dir.mkdirs()
        return free()
    }

    /** Bytes the disk can still give a download, beyond what it leaves free. */
    val freeBytes: Long
        get() = disk() - RESERVE_BYTES

    /**
     * The next title to fetch, in request order. Titles that would fill the disk wait for space and
     * are passed over for one that fits; a failed one waits to be retried, and [skip] names titles
     * to pass over.
     */
    fun next(skip: Set<String> = emptySet()): StoredTitle? {
        var disk = freeBytes
        var found: StoredTitle? = null
        for (title in queue()) {
            if (title.state !in WAITING || title.itemId in skip) continue
            val left = left(title)
            val fits = left <= disk
            if (!fits || found != null) {
                if (!fits && title.state != TitleState.WaitingForSpace)
                    setTitle(title.itemId) { it.copy(state = TitleState.WaitingForSpace) }
                continue
            }
            found = title
            disk -= left
        }
        return found
    }

    /** The waiting titles, in request order, that fit the disk all together. */
    fun fitting(): List<StoredTitle> {
        var disk = freeBytes
        return queue().filter { title ->
            val left = left(title)
            val fits = title.state in WAITING && left <= disk
            if (fits) disk -= left
            fits
        }
    }

    private fun queue() =
        state.requests.flatMap { it.titles }.distinct().mapNotNull { state.titles[it] }

    /** The bytes a title still needs on the disk; a partial file already holds its own. */
    private fun left(title: StoredTitle): Long {
        val have = title.file?.let { media("$it.part").length() } ?: 0
        return maxOf(0, title.sizeBytes - have)
    }

    /**
     * Marks every title waiting to start, or waiting on the network, as [waiting]: for Wi-Fi, for
     * Data Saver, or Pending once nothing holds it back.
     */
    fun awaitNetwork(waiting: TitleState) = update { s ->
        s.copy(
            titles =
                s.titles.mapValues { (_, t) ->
                    if (t.state in NETWORK) t.copy(state = waiting) else t
                },
        )
    }

    /** Back to pending after a failure. */
    fun retry(itemId: String) =
        setTitle(itemId) { it.copy(state = TitleState.Pending, error = null) }

    /**
     * A title the profile finished playing from the device leaves each container of a library that
     * does not keep watched titles.
     */
    fun finished(profileId: String, itemId: String) = update { s ->
        s.copy(requests = policed(s, profileId, itemId, true))
    }

    private fun policed(s: DownloadState, profileId: String, itemId: String, watched: Boolean) =
        if (!watched) s.requests
        else {
            val title = s.titles[itemId]
            if (title == null || keeps(profileId, title.libraryId, title.kind)) s.requests
            else
                s.requests.map {
                    if (it.profileId == profileId && it.container)
                        it.copy(titles = it.titles - itemId)
                    else it
                }
        }

    private fun stored(profileId: String, title: DownloadTitle): StoredTitle? =
        StoredTitle(
            title.itemId,
            title.kind,
            title.libraryId,
            title.quality?.takeIf { it != DownloadQuality.unknown_default_open_api }
                ?: quality(profileId, title.libraryId, title.kind)
                ?: return null,
            title.editionId,
            title.runtimeMs,
            title.sizeBytes ?: 0,
        )

    fun media(name: String) = File(dir, "media/$name")

    /** Where the image at the server path is kept, for a download shown offline. */
    fun art(path: String) = File(dir, "art/" + path.trim('/').replace(Regex("[^A-Za-z0-9]+"), "-"))

    private fun deleteFiles(title: StoredTitle) {
        title.file?.let {
            media(it).delete()
            media("$it.part").delete()
        }
        title.subtitles.forEach { media(it.file).delete() }
    }

    companion object {
        /** A device that chose nothing, which keeps watched downloads. */
        private val FRESH_DEVICE = DeviceDownloadSettings(keepsWatched = true)

        /** What a download leaves free on the disk, for the system and the phone's other uses. */
        const val RESERVE_BYTES = 2L * 1024 * 1024 * 1024
        const val BIG_COUNT = 50
        /** A request is a lot past a fifth of the disk's free bytes. */
        const val BIG_SHARE_DIVISOR = 5
        private val NETWORK =
            setOf(TitleState.Pending, TitleState.WaitingForWifi, TitleState.WaitingForDataSaver)
        val WAITING = NETWORK + TitleState.WaitingForSpace
        val json = Serializer.kotlinxSerializationJson

        /** One thread for every store's writes, which wait their turn. */
        private val WRITER = Executors.newSingleThreadExecutor {
            Thread(it, "downloads-state").apply { isDaemon = true }
        }
    }
}
