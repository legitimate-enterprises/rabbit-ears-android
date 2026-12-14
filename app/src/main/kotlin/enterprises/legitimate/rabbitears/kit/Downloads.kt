package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.CapabilitySnapshot
import enterprises.legitimate.rabbitears.api.models.ConversionStatus
import enterprises.legitimate.rabbitears.api.models.Download
import enterprises.legitimate.rabbitears.api.models.DownloadBatchInput
import enterprises.legitimate.rabbitears.api.models.DownloadBatchTitle
import enterprises.legitimate.rabbitears.api.models.DownloadInput
import enterprises.legitimate.rabbitears.api.models.DownloadResolveInput
import enterprises.legitimate.rabbitears.api.models.DownloadResolveTitle
import enterprises.legitimate.rabbitears.api.models.DownloadSyncInput
import enterprises.legitimate.rabbitears.api.models.DownloadTarget
import enterprises.legitimate.rabbitears.api.models.DownloadTitle
import enterprises.legitimate.rabbitears.api.models.Error.Code as ErrorCode
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/** Starts the background transfers: WorkManager in the app, a counter in tests. */
interface DownloadScheduler {
    /** Runs [Downloads.run] in the background, only on an unmetered network when [wifiOnly]. */
    fun schedule(wifiOnly: Boolean)
}

/** What a Download would hold, for the confirmation a big one asks first. */
data class DownloadPlan(
    val profileId: String,
    val target: DownloadTarget,
    val name: String,
    val resolved: List<DownloadTitle>,
    val count: Int,
    /** Bytes beyond what the device already holds. */
    val bytes: Long,
    val big: Boolean,
)

/** The titles a target stands for to a profile, expanded on the device from its replica. */
typealias DownloadExpansion =
    suspend (profileId: String, target: DownloadTarget) -> List<DownloadSeed>

/**
 * Downloads for every profile of this device: asks the server what a request holds, claims and
 * fetches each title in turn through [transfer], keeps standing requests in step, and syncs watch
 * state made offline. [snapshot] is the device's capability snapshot for a server.
 */
class Downloads(
    val store: DownloadStore,
    private val transfer: Transfer,
    private val scheduler: DownloadScheduler,
    private val snapshot: (Api) -> CapabilitySnapshot,
    private val pollMs: Long = POLL_MS,
) {
    fun request(profileId: String, target: DownloadTarget) = store.request(profileId, target)

    /** What downloading [target] would keep, each title at its library's quality. */
    suspend fun plan(
        api: Api,
        profileId: String,
        target: DownloadTarget,
        name: String,
        expand: DownloadExpansion,
    ): DownloadPlan {
        val resolved = resolve(api, profileId, expand(profileId, target))
        val container = target.itemId == null || resolved.none { it.itemId == target.itemId }
        val kept = store.kept(profileId, container, resolved)
        val bytes = store.newBytes(kept)
        return DownloadPlan(
            profileId,
            target,
            name,
            resolved,
            kept.size,
            bytes,
            store.isBig(profileId, kept.size, bytes),
        )
    }

    /** Files the plan and starts fetching; [dontAskAgain] stops big requests asking first. */
    fun add(plan: DownloadPlan, dontAskAgain: Boolean = false) {
        if (dontAskAgain)
            store.setSettings(
                plan.profileId,
                store.settings(plan.profileId).copy(dontAskBig = true),
            )
        store.put(plan.profileId, plan.target, plan.name, plan.resolved)
        schedule()
    }

    fun remove(profileId: String, target: DownloadTarget) {
        store.request(profileId, target)?.let { store.remove(it.id) }
        // The server converts for a claim until a run lets go of it.
        if (store.state.releases.isNotEmpty()) schedule()
    }

    fun retry(itemId: String) {
        store.retry(itemId)
        schedule()
    }

    fun schedule() = scheduler.schedule(store.device.wifiOnly)

    /**
     * Claims ahead, then fetches every waiting title, one at a time, as [active], the server's
     * active profile read again for each title since it can change during a run, or as a kid that
     * asked for it. The server answers for another adult only once they are active, and for no
     * other profile while a kid is; a title nobody may claim now waits. On a network that holds
     * transfers back ([waitingFor]) it only claims. True asks to be run again later: the network
     * went, or the server was not reached.
     */
    suspend fun run(
        api: Api,
        active: () -> String?,
        kids: Set<String>,
        unmetered: Boolean,
        dataSaver: Boolean = false,
    ): Boolean {
        val waiting = waitingFor(store.device.wifiOnly, !unmetered, dataSaver)
        store.awaitNetwork(waiting ?: TitleState.Pending)
        val passed = mutableSetOf<String>()
        val asked = mutableSetOf<String>()
        while (true) {
            // Titles added during the run are claimed before the next transfer starts.
            claimAhead(api, active(), kids, asked)
            if (waiting != null) return false
            val title = store.next(passed) ?: return false
            val profile = claimant(title.itemId, active(), kids)
            if (profile == null) {
                passed += title.itemId
                continue
            }
            when (
                fetch(api, profile, title) { claimant(title.itemId, active(), kids) == profile }
            ) {
                Outcome.Done -> Unit
                Outcome.Later -> return true
                Outcome.Stop -> return false
            }
        }
    }

    /** [kids] are the household's kids, whom the server lets an active adult act for. */
    private fun claimant(itemId: String, active: String?, kids: Set<String>): String? {
        val asking = store.state.requests.filter { itemId in it.titles }.map { it.profileId }
        if (active != null && active in asking) return active
        return if (active in kids) null else asking.firstOrNull { it in kids }
    }

    /** [run]'s claims alone, for a network that holds transfers back. */
    suspend fun claim(api: Api, active: String?, kids: Set<String>) =
        claimAhead(api, active, kids, mutableSetOf())

    /**
     * Lets go of the claims of titles that went unfetched, then claims every waiting title that
     * fits and holds no claim, each at its own quality, in one batch per profile, in the order they
     * are fetched, so the server converts them back to back while earlier ones transfer. [asked]
     * holds the titles already sent this run. A title the batch could not claim fails as its own
     * claim would; a batch the server did not answer leaves its titles to be claimed at their turn.
     */
    private suspend fun claimAhead(
        api: Api,
        active: String?,
        kids: Set<String>,
        asked: MutableSet<String>,
    ) {
        for (claim in store.state.releases) {
            try {
                api.call {
                    downloads.deleteDownload(profileId = claim.profileId, downloadId = claim.id)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                // Unreached, it is let go of on a later run; any answer of the server's ends it.
                if (ApiError.from(e) == null) return
            }
            store.released(claim)
        }
        val groups =
            store
                .fitting()
                .filter { it.claim == null && it.itemId !in asked }
                .mapNotNull { title -> claimant(title.itemId, active, kids)?.let { it to title } }
                .groupBy({ (profile, _) -> profile }, { it.second })
        for ((profileId, titles) in groups) {
            for (chunk in titles.chunked(BATCH_LIMIT)) {
                asked += chunk.map { it.itemId }
                val input =
                    DownloadBatchInput(
                        chunk.map {
                            DownloadBatchTitle(
                                it.itemId,
                                editionId = it.editionId,
                                quality = it.quality,
                            )
                        },
                        snapshot(api),
                    )
                val results =
                    try {
                        api.call {
                                downloads.createDownloads(
                                    profileId = profileId,
                                    downloadBatchInput = input,
                                )
                            }
                            .results
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        return
                    }
                for (result in results) {
                    result.download?.let { store.claimed(result.itemId, Claim(it.id, profileId)) }
                    result.error?.let { error ->
                        val status =
                            when (error.code) {
                                ErrorCode.conflict -> CONFLICT
                                ErrorCode.not_found -> NOT_FOUND
                                else -> 0
                            }
                        store.setTitle(result.itemId) {
                            it.copy(
                                state = TitleState.Failed,
                                error = refusal(status, error.message),
                            )
                        }
                    }
                }
            }
        }
    }

    /** The title being fetched was removed, or the device signed out, so its transfer is moot. */
    private class Removed : Exception()

    private enum class Outcome {
        Done,
        Later,
        Stop,
    }

    /** [still] says whether [profileId] may still claim the title, which a profile switch ends. */
    private suspend fun fetch(
        api: Api,
        profileId: String,
        title: StoredTitle,
        still: () -> Boolean,
    ): Outcome {
        val id = title.itemId
        store.setTitle(id) { it.copy(state = TitleState.Downloading, error = null) }
        var claimed: Claim? = null
        // The server's copy is only for fetching, kept while a fetch may resume against it.
        var release = true
        try {
            var tries = 0
            // Past its days, or claimed by a cleanup, the claim is made again, once.
            fun lost(e: Exception): Boolean {
                val gone = claimed ?: return false
                if (ApiError.from(e)?.status != NOT_FOUND || !still() || tries++ > 0) return false
                store.released(gone)
                claimed = null
                return true
            }
            while (true) {
                // A claim made as another profile is not this one's to use; claiming anew lets it
                // go.
                val held = store.title(id)?.claim?.takeIf { it.profileId == profileId }
                claimed = held
                var download: Download
                try {
                    download =
                        if (held != null)
                            api.call {
                                downloads.getDownload(profileId = profileId, downloadId = held.id)
                            }
                        else
                            claim(api, profileId, title).also {
                                val made = Claim(it.id, profileId)
                                claimed = made
                                store.claimed(id, made)
                            }
                    // A status this app does not know keeps waiting, as queued does.
                    while (
                        download.status != ConversionStatus.ready &&
                            download.status != ConversionStatus.failed
                    ) {
                        delay(pollMs)
                        download = api.call {
                            downloads.getDownload(profileId = profileId, downloadId = download.id)
                        }
                    }
                } catch (e: Exception) {
                    if (lost(e)) continue
                    throw e
                }
                if (download.status == ConversionStatus.failed) {
                    store.setTitle(id) {
                        it.copy(
                            state = TitleState.Failed,
                            error = download.error ?: "Couldn’t be converted.",
                        )
                    }
                    return Outcome.Done
                }
                val name = "$id.${download.container}"
                // A new claim may be another file; a partial one of the old must not be resumed.
                val etag = store.title(id)?.takeIf { it.file == name }?.etag
                store.setTitle(id) { it.copy(file = name, sizeBytes = download.sizeBytes) }
                // The file appears only once whole, so one held claim's file is fetched only once.
                if (held == null || !store.media(name).exists())
                    try {
                        transfer.fetch(
                            api.endpoint.resolve(download.url!!),
                            store.media(name),
                            etag,
                        ) { got, tag ->
                            // A transfer writing into an unlinked file only learns of a removal
                            // here.
                            if (store.title(id) == null) throw Removed()
                            store.progress(id, got, tag)
                        }
                    } catch (e: ApiError) {
                        if (lost(e)) continue
                        throw e
                    }
                val subtitles =
                    download.subtitles.map {
                        val file = "$id.${it.trackId}.vtt"
                        transfer.fetch(api.endpoint.resolve(it.url), store.media(file), null)
                        StoredSubtitle(it.trackId, it.language, it.title, it.isForced, file)
                    }
                val size = store.media(name).length()
                store.setTitle(id) {
                    it.copy(
                        state = TitleState.OnDevice,
                        sizeBytes = size,
                        receivedBytes = size,
                        subtitles = subtitles,
                    )
                }
                // Removed while it was being fetched: nothing covers what arrived.
                if (store.title(id) == null) {
                    store.media(name).delete()
                    subtitles.forEach { store.media(it.file).delete() }
                }
                return Outcome.Done
            }
        } catch (e: CancellationException) {
            release = false
            store.setTitle(id) { it.copy(state = TitleState.Pending) }
            throw e
        } catch (e: Exception) {
            val error = ApiError.from(e)
            return when {
                e is Removed -> Outcome.Done
                error == null -> {
                    release = false
                    // A full disk is no lost connection: running again would only fill it anew.
                    val full = e is IOException && store.freeBytes < 0
                    store.setTitle(id) {
                        it.copy(
                            state = if (full) TitleState.WaitingForSpace else TitleState.Pending,
                        )
                    }
                    if (full) Outcome.Stop else Outcome.Later
                }
                error.code == "unauthorized" -> {
                    store.wipe()
                    Outcome.Stop
                }
                // Another 401, as a proxy's or a file fetch's, waits as a locked device does.
                error.status == 401 || error.code == "device_locked" -> {
                    release = false
                    store.setTitle(id) { it.copy(state = TitleState.Pending) }
                    Outcome.Stop
                }
                // Refused as a profile no longer active: the title and its claim wait for it.
                !still() -> {
                    release = false
                    store.setTitle(id) { it.copy(state = TitleState.Pending) }
                    Outcome.Done
                }
                else -> {
                    store.setTitle(id) {
                        it.copy(
                            state = TitleState.Failed,
                            error = refusal(error.status, error.message),
                        )
                    }
                    Outcome.Done
                }
            }
        } finally {
            val done = claimed
            if (release && done != null) {
                runCatching {
                    api.call {
                        downloads.deleteDownload(profileId = profileId, downloadId = done.id)
                    }
                }
                store.released(done)
            }
        }
    }

    /** What a title the server would not claim says, by the status it answered for it. */
    private fun refusal(status: Int, message: String) =
        when (status) {
            CONFLICT -> "Can’t be kept on this device."
            NOT_FOUND -> "No longer available."
            else -> message
        }

    private suspend fun claim(api: Api, profileId: String, title: StoredTitle): Download {
        val input = DownloadInput(title.itemId, title.quality, snapshot(api), title.editionId)
        return api.call { downloads.createDownload(profileId = profileId, downloadInput = input) }
    }

    /** What the server would keep of [seeds], each at its library's quality, in one request. */
    private suspend fun resolve(
        api: Api,
        profileId: String,
        seeds: List<DownloadSeed>,
    ): List<DownloadTitle> =
        seeds.chunked(RESOLVE_LIMIT).flatMap { chunk ->
            val input =
                DownloadResolveInput(
                    snapshot(api),
                    chunk.mapNotNull {
                        store.quality(profileId, it.libraryId, it.kind)?.let { quality ->
                            DownloadResolveTitle(it.itemId, quality, it.editionId)
                        }
                    },
                )
            api.call {
                    downloads.resolveDownloads(profileId = profileId, downloadResolveInput = input)
                }
                .titles
        }

    /**
     * While online as the profile: removes what it may no longer see, and brings each request up to
     * what it stands for now. The server's not_found for the profile deletes what it keeps, its
     * unauthorized everything; a proxy's 401 or 404 deletes nothing. What already waits is fetched
     * whether or not the rest went through.
     */
    suspend fun sync(api: Api, profileId: String, expand: DownloadExpansion) {
        try {
            try {
                val ids = store.titles(profileId).map { it.itemId }
                if (ids.isNotEmpty()) {
                    val answer =
                        ids.chunked(SYNC_LIMIT).flatMap { chunk ->
                            api.call {
                                    downloads.syncDownloads(
                                        profileId = profileId,
                                        downloadSyncInput = DownloadSyncInput(chunk),
                                    )
                                }
                                .remove
                        }
                    store.drop(profileId, answer)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                when (ApiError.from(e)?.code) {
                    "unauthorized" -> store.wipe()
                    "not_found" -> store.wipe(profileId)
                }
                return
            }
            refresh(api, profileId, expand)
        } finally {
            schedule()
        }
    }

    /**
     * Expands and resolves each of the profile's requests again. One whose target the replica no
     * longer has goes; a request the server did not answer stays as it is.
     */
    private suspend fun refresh(api: Api, profileId: String, expand: DownloadExpansion) {
        for (request in store.requests(profileId)) {
            val seeds =
                try {
                    expand(profileId, request.target)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    if (ApiError.from(e)?.code == "not_found") store.remove(request.id)
                    continue
                }
            val resolved =
                try {
                    resolve(api, profileId, seeds)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    continue
                }
            store.put(profileId, request.target, request.name, resolved)
        }
    }

    companion object {
        const val POLL_MS = 3_000L
        const val SYNC_LIMIT = 5000
        /** The most titles the server claims in one batch. */
        const val BATCH_LIMIT = 5000
        /** The most titles the server resolves in one request. */
        const val RESOLVE_LIMIT = 5000
        private const val CONFLICT = 409
        private const val NOT_FOUND = 404

        /**
         * What transfers wait for on the network, or null when they may go. Only a metered network
         * holds them back: when the owner asks for Wi-Fi only, and always under Data Saver.
         */
        fun waitingFor(wifiOnly: Boolean, metered: Boolean, dataSaver: Boolean): TitleState? =
            when {
                !metered -> null
                wifiOnly -> TitleState.WaitingForWifi
                dataSaver -> TitleState.WaitingForDataSaver
                else -> null
            }
    }
}
