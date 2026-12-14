package enterprises.legitimate.rabbitears.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import enterprises.legitimate.rabbitears.R
import enterprises.legitimate.rabbitears.api.models.DownloadQuality
import enterprises.legitimate.rabbitears.api.models.DownloadTarget
import enterprises.legitimate.rabbitears.api.models.DownloadTitle
import enterprises.legitimate.rabbitears.api.models.LibraryKind
import enterprises.legitimate.rabbitears.kit.AppError
import enterprises.legitimate.rabbitears.kit.DownloadPlan
import enterprises.legitimate.rabbitears.kit.DownloadRequest
import enterprises.legitimate.rabbitears.kit.Format
import enterprises.legitimate.rabbitears.kit.LibraryEntry
import enterprises.legitimate.rabbitears.kit.StatusMark
import enterprises.legitimate.rabbitears.kit.TitleState
import enterprises.legitimate.rabbitears.kit.downloadExpansion
import enterprises.legitimate.rabbitears.kit.downloadedLabel
import enterprises.legitimate.rabbitears.kit.label
import enterprises.legitimate.rabbitears.kit.statusMarks
import enterprises.legitimate.rabbitears.ui.theme.Palette
import kotlinx.coroutines.CancellationException

/** A Download asked for from a More menu: what it names, and whether it is music. */
data class DownloadAsk(val target: DownloadTarget, val name: String, val music: Boolean)

/** Download, or Remove download once the profile has asked for this one. */
@Composable
fun DownloadMenuItem(ask: DownloadAsk, close: () -> Unit, onDownload: (DownloadAsk) -> Unit) {
    val nav = LocalNav.current
    val downloads = nav.downloads ?: return
    val profileId = nav.catalog.profileId
    if (downloads.store.request(profileId, ask.target) != null)
        MenuAction("Remove download") {
            close()
            downloads.remove(profileId, ask.target)
        }
    else
        MenuAction(
            "Download",
            enabled = !nav.app.offline,
            note = "Needs the server".takeIf { nav.app.offline },
        ) {
            close()
            onDownload(ask)
        }
}

private val VIDEO_QUALITIES =
    listOf(
        DownloadQuality.original,
        DownloadQuality._1080p,
        DownloadQuality._720p,
        DownloadQuality._480p,
        DownloadQuality._360p,
    )
private val MUSIC_QUALITIES = listOf(DownloadQuality.original, DownloadQuality.aac256)

private fun label(quality: DownloadQuality) =
    when (quality) {
        DownloadQuality.original -> "Original"
        DownloadQuality.aac256 -> "AAC 256"
        DownloadQuality.unknown_default_open_api -> ""
        else -> quality.value
    }

/**
 * Works out what the request holds, each title at its library's quality, and files it; a big one is
 * confirmed first with its count and size, and may stop asking for the profile.
 */
@Composable
fun DownloadDialog(ask: DownloadAsk, onDone: () -> Unit) {
    val nav = LocalNav.current
    val downloads = nav.downloads ?: return onDone()
    val api = nav.catalog.api
    val profileId = nav.catalog.profileId
    var plan by remember { mutableStateOf<DownloadPlan?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val notify = notificationAsker()
    val add = { p: DownloadPlan, dontAsk: Boolean ->
        notify()
        downloads.add(p, dontAsk)
        onDone()
    }
    LaunchedEffect(ask) {
        try {
            val p =
                downloads.plan(
                    api,
                    profileId,
                    ask.target,
                    ask.name,
                    nav.catalog.replica.downloadExpansion(),
                )
            when {
                p.count == 0 -> error = "Nothing here can be downloaded now."
                p.big -> plan = p
                else -> add(p, false)
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            error = AppError.from(e, AppError.SignedOut).message
        }
    }
    val big = plan
    if (big != null) {
        AlertDialog(
            onDone,
            {
                FlowRow(horizontalArrangement = Arrangement.End) {
                    TextButton({ add(big, true) }) { Text("Download, don’t ask again") }
                    TextButton({ add(big, false) }) { Text("Download") }
                }
            },
            dismissButton = { TextButton(onDone) { Text("Cancel") } },
            title = { Text("This is a lot") },
            text = {
                Text(
                    "${Format.plural(big.count, "title")}, about ${Format.bytes(big.bytes)}.",
                    color = Palette.secondary,
                )
            },
            containerColor = Palette.raised,
        )
        return
    }
    AlertDialog(
        onDone,
        { TextButton(onDone) { Text(if (error == null) "Cancel" else "OK") } },
        title = { Text("Download") },
        text = { Text(error ?: "Getting ${ask.name} ready…", color = Palette.secondary) },
        containerColor = Palette.raised,
    )
}

/** Asks once for the notification that shows downloads under way, where Android asks for it. */
@Composable
private fun notificationAsker(): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    return {
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) != PackageManager.PERMISSION_GRANTED
        )
            launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}

/**
 * While the server is out of reach, dims what this device can't play to a third of its opacity and
 * drains its color.
 */
@Composable
fun Modifier.dimmedOffline(id: String): Modifier {
    val nav = LocalNav.current
    if (nav.canPlay(id)) return this
    return graphicsLayer {
        alpha = 0.33f
        colorFilter = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) })
    }
}

/** Whether the profile has [target] on the device, by [DownloadStore.badged]. */
@Composable
fun isDownloaded(target: DownloadTarget): Boolean {
    val nav = LocalNav.current
    val store = nav.downloads?.store ?: return false
    return store.badged(nav.catalog.profileId, target)
}

/** [Navigator.playable] while [on], else null. */
@Composable
fun rememberPlayable(on: Boolean): Set<String>? = LocalNav.current.playable().takeIf { on }

@Composable fun isDownloaded(id: String) = isDownloaded(DownloadTarget(itemId = id))

/** What the Downloaded mark of the title [id] says, with its resolution when known. */
@Composable
fun downloadedLabel(id: String): String {
    val nav = LocalNav.current
    return downloadedLabel(nav.downloads?.store?.qualityOf(nav.catalog.profileId, id))
}

/**
 * The marks in the artwork's bottom end corner, laid right to left in [statusMarks]' order;
 * [overBar] lifts them above a [TileBar]. They carry no tooltip, which would take the tile's long
 * press.
 */
@Composable
fun BoxScope.StatusBadges(
    downloaded: Boolean,
    downloadedAs: String = StatusMark.Downloaded.label,
    shared: Boolean = false,
    overBar: Boolean = false,
    smart: Boolean = false,
) {
    Row(
        Modifier.align(Alignment.BottomEnd)
            .padding(end = 6.dp, bottom = if (overBar) 10.dp else 6.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        statusMarks(downloaded, shared, smart).asReversed().forEach {
            when (it) {
                StatusMark.Downloaded -> StatusBadge(R.drawable.ic_download, downloadedAs)
                StatusMark.Shared -> StatusBadge(R.drawable.ic_people, it.label)
                StatusMark.Smart -> StatusBadge(R.drawable.ic_sparkle, it.label, Palette.dim)
            }
        }
    }
}

/** A row's Downloaded mark, beside its trailing text. A tooltip would take the row's long press. */
@Composable
fun DownloadedMark(label: String = StatusMark.Downloaded.label) {
    Icon(painterResource(R.drawable.ic_download), label, Modifier.size(16.dp), tint = Palette.dim)
}

@Composable
private fun StatusBadge(icon: Int, label: String, tint: Color = Palette.accent) {
    Box(
        Modifier.size(22.dp).background(Color.Black.copy(alpha = 0.55f), CircleShape).semantics {
            contentDescription = label
        },
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(icon), null, Modifier.size(14.dp), tint = tint)
    }
}

/**
 * Downloads' page: [profileName]'s own settings, then this device's, which every profile on it
 * shares, then the profile's downloads.
 */
@Composable
fun DownloadsPreferences(profileName: String) {
    val nav = LocalNav.current
    val downloads = nav.downloads ?: return
    val store = downloads.store
    val profileId = nav.catalog.profileId
    val settings = store.settings(profileId)
    val device = store.device
    Heading("For $profileName")
    Toggle("Play downloads", "Play from downloads when possible.", settings.preferLocal) {
        store.setSettings(profileId, settings.copy(preferLocal = it))
    }
    Toggle(
        "Ask before big downloads",
        "Over 50 titles or 20% of free space.",
        !settings.dontAskBig,
    ) {
        store.setSettings(profileId, settings.copy(dontAskBig = !it))
    }
    ByLibrary(profileId)
    Heading("On this phone, for every profile")
    Toggle("Wi-Fi only", null, device.wifiOnly) {
        store.setDevice(device.copy(wifiOnly = it))
        downloads.schedule()
    }
    Text("Room on this phone", style = MaterialTheme.typography.titleMedium)
    Text("${Format.bytes(store.usedBytes)} used", color = Palette.secondary)
    val requests = store.requests(profileId)
    Heading("Downloaded · ${requests.size}")
    if (requests.isEmpty())
        Text("Nothing downloaded. Download is in a title’s More menu.", color = Palette.secondary)
    requests.forEach { RequestRow(it) }
}

private val LibraryKind.titleKind
    get() =
        when (this) {
            LibraryKind.movies -> DownloadTitle.Kind.movie
            LibraryKind.tv -> DownloadTitle.Kind.episode
            LibraryKind.music -> DownloadTitle.Kind.song
            LibraryKind.youtube -> DownloadTitle.Kind.video
            LibraryKind.unknown_default_open_api -> null
        }

/** Keep watched for each library but music, which always keeps, and each library's quality. */
@Composable
private fun ByLibrary(profileId: String) {
    val nav = LocalNav.current
    val store = nav.downloads?.store ?: return
    val libraries by
        produceState(emptyList<LibraryEntry>(), nav.app.live.library) {
            value = nav.catalog.libraries().filter { it.kind.titleKind != null }
        }
    if (libraries.isEmpty()) return
    val settings = store.settings(profileId)
    val watchable = libraries.filter { it.kind != LibraryKind.music }
    if (watchable.isNotEmpty()) {
        Text("Keep watched", style = MaterialTheme.typography.titleMedium)
        watchable.forEach { library ->
            val keeps = store.keeps(profileId, library.id, library.kind.titleKind ?: return@forEach)
            Toggle(
                library.name,
                if (keeps) "Kept once watched." else "Removed once watched.",
                keeps,
            ) {
                store.setSettings(
                    profileId,
                    settings.copy(keep = settings.keep + (library.id to it)),
                )
            }
        }
        Text("Off removes a title once watched.", color = Palette.secondary)
    }
    Text("Quality", style = MaterialTheme.typography.titleMedium)
    libraries.forEach { library ->
        val chosen = store.quality(profileId, library.id, library.kind.titleKind ?: return@forEach)
        Text(library.name, color = Palette.secondary)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            (if (library.kind == LibraryKind.music) MUSIC_QUALITIES else VIDEO_QUALITIES).forEach {
                Chip(label(it), it == chosen) {
                    store.setSettings(
                        profileId,
                        settings.copy(qualities = settings.qualities + (library.id to it)),
                    )
                }
            }
        }
    }
}

/** A request with its size and where its titles stand, removable, its failures retried. */
@Composable
private fun RequestRow(request: DownloadRequest) {
    val nav = LocalNav.current
    val downloads = nav.downloads ?: return
    val titles = request.titles.mapNotNull { downloads.store.title(it) }
    val size = titles.sumOf { maxOf(it.sizeBytes, it.receivedBytes) }
    val states =
        titles
            .groupBy { it.state }
            .map { (state, of) ->
                when (state) {
                    TitleState.OnDevice -> "${of.size} on this phone"
                    TitleState.Downloading ->
                        "downloading ${(of.first().progress * PERCENT).toInt()}%"
                    TitleState.Pending -> "${of.size} to download"
                    TitleState.WaitingForWifi -> "${of.size} waiting for Wi-Fi"
                    TitleState.WaitingForDataSaver ->
                        "${of.size} waiting for Wi-Fi or Data Saver off"
                    TitleState.WaitingForSpace -> "${of.size} waiting for room"
                    TitleState.Failed -> "${of.size} failed"
                }
            }
    val failed = titles.filter { it.state == TitleState.Failed }
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(request.name.ifEmpty { "Download" }, style = MaterialTheme.typography.titleMedium)
            Text(
                (listOf(Format.bytes(size)) + titles.map { label(it.quality) }.distinct() + states)
                    .joinToString(" · "),
                color = Palette.secondary,
            )
            failed.firstNotNullOfOrNull { it.error }?.let { Text(it, color = Palette.dim) }
        }
        if (failed.isNotEmpty())
            TextButton({ failed.forEach { downloads.retry(it.itemId) } }) { Text("Try again") }
        TextButton({ downloads.remove(request.profileId, request.target) }) { Text("Remove") }
    }
}

private const val PERCENT = 100
