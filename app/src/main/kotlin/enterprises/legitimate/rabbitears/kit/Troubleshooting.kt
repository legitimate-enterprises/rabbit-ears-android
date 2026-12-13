package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.infrastructure.Serializer
import enterprises.legitimate.rabbitears.api.models.CapabilitySnapshot
import enterprises.legitimate.rabbitears.api.models.ClientError

/** What each removal on Troubleshooting takes. */
data class Sizes(val library: Long, val artwork: Long, val downloads: Long)

/** The removals on Troubleshooting, each taking all the one before takes. */
enum class Clearing(val button: String) {
    Cache("Clear"),
    All("Clear all"),
    Reset("Reset");

    /** Cached data is loaded again from the server, so only a reset works without one. */
    val needsServer: Boolean
        get() = this != Reset

    fun title(device: String) =
        when (this) {
            Cache -> "Clear cached data?"
            All -> "Clear all local data?"
            Reset -> "Reset this $device?"
        }

    /** The confirmation's words; [unsent] changes made here that the server lacks are named. */
    fun body(device: String, unsent: Int): String {
        val what =
            when (this) {
                Cache ->
                    "This removes the library and artwork kept on this $device and loads them " +
                        "again from your server, which can take a few minutes. You stay signed " +
                        "in, and your downloads and preferences stay."
                All ->
                    "This also removes every download on this $device. You stay signed in, and " +
                        "your preferences stay."
                Reset ->
                    "This removes everything Rabbit Ears keeps on this $device, downloads and " +
                        "preferences included, and signs out."
            }
        if (unsent == 0) return what
        val lost =
            if (unsent == 1) "1 change made here hasn't reached your server and will be lost."
            else "$unsent changes made here haven't reached your server and will be lost."
        return "$what\n\n$lost"
    }

    /** The row's line: what it would remove, or why it cannot run. */
    fun detail(sizes: Sizes, device: String, offline: Boolean): String =
        if (needsServer && offline) Troubleshooting.NEEDS_SERVER
        else
            when (this) {
                Cache ->
                    "Library ${Format.bytes(sizes.library)} · Artwork ${Format.bytes(sizes.artwork)}"
                All ->
                    "Library ${Format.bytes(sizes.library)} · Artwork " +
                        "${Format.bytes(sizes.artwork)} · Downloads ${Format.bytes(sizes.downloads)}"
                Reset ->
                    "Library ${Format.bytes(sizes.library)} · Artwork " +
                        "${Format.bytes(sizes.artwork)} · Downloads " +
                        "${Format.bytes(sizes.downloads)} · Preferences"
            }

    /** The row's warning line, shown beside its detail. */
    val callout: String?
        get() = if (this == Reset) "Nuke everything; the factory reset button." else null
}

/** What the page lists, each as it reads off this device; a null is a row left out. */
data class TroubleshootingFacts(
    val appVersion: String,
    val build: Int,
    val serverName: String?,
    val serverUrl: String,
    val serverVersion: String?,
    val apiVersion: String,
    /** The replica's sync schema and version, none while it holds no snapshot. */
    val replicaSchema: Long?,
    val replicaVersion: Long?,
    val replicaBytes: Long,
    /** The server's ranges from the last answer to a read of changes. */
    val ranges: enterprises.legitimate.rabbitears.api.models.SyncRanges?,
    val syncState: String,
    /** When the last pass caught up, already as a person reads it. */
    val lastSync: String?,
    val deviceName: String?,
    val deviceId: String?,
    val household: String?,
    val profile: String?,
    val unsent: Int,
    val downloads: Int,
    val downloadBytes: Long,
    val artworkBytes: Long,
    val freeBytes: Long,
    val atHome: Boolean?,
    /** Wi-Fi, Cellular and the like. */
    val connection: String?,
)

/** The page as rows and as plain text, and the report that sends it. */
object Troubleshooting {
    const val CONTEXT = "troubleshooting"
    const val MESSAGE = "Troubleshooting details"
    const val NEEDS_SERVER = "Needs a connection to your server"

    /** The server cuts a report's detail here. */
    const val DETAIL_LIMIT = 4000

    data class Row(val label: String, val value: String)

    /** How the sync reads from what the session and the connection say. */
    fun syncState(offline: Boolean, unsupported: Boolean, syncing: Boolean) =
        when {
            unsupported -> "Needs update"
            offline -> "Offline"
            syncing -> "Syncing"
            else -> "Synced"
        }

    fun rows(f: TroubleshootingFacts): List<Row> =
        listOfNotNull(
            Row("App version", "${f.appVersion} (build ${f.build})"),
            f.serverName?.let { Row("Server", it) },
            Row("Server URL", f.serverUrl),
            f.serverVersion?.let { Row("Server version", it) },
            Row("API version built for", f.apiVersion),
            Row(
                "Sync schema",
                "replica ${f.replicaSchema ?: "none"}" +
                    (f.ranges?.let { ", server ${it.schemaMin}–${it.schemaMax}" } ?: ""),
            ),
            f.ranges?.let { Row("Server API range", "${it.apiMin}–${it.apiMax}") },
            Row("Sync", f.syncState),
            f.lastSync?.let { Row("Last sync", it) },
            Row(
                "Replica",
                (f.replicaVersion?.let { "version $it, " } ?: "") + Format.bytes(f.replicaBytes),
            ),
            f.deviceName?.let { Row("Device", it) },
            f.deviceId?.let { Row("Device id", it) },
            f.household?.let { Row("Household", it) },
            f.profile?.let { Row("Profile", it) },
            Row("Unsent changes", f.unsent.toString()),
            Row("Downloads", "${f.downloads} · ${Format.bytes(f.downloadBytes)}"),
            Row(
                "Cache",
                "library ${Format.bytes(f.replicaBytes)}, artwork ${Format.bytes(f.artworkBytes)}",
            ),
            Row("Free space", Format.bytes(f.freeBytes)),
            f.atHome?.let {
                Row(
                    "Network",
                    (if (it) "Home network" else "Away") +
                        (f.connection?.let { c -> " ($c)" } ?: ""),
                )
            },
        )

    /** The playback capabilities the server hears, as rows. */
    fun capabilityRows(snapshot: CapabilitySnapshot): List<Row> {
        val decoder = snapshot.decoder
        val display = snapshot.display
        val audio = snapshot.audioRoute
        return listOf(
            Row(
                "Video decoders",
                decoder.videoCodecs
                    .joinToString(", ") { "${it.codec} to ${it.maxWidth}×${it.maxHeight}" }
                    .ifEmpty { "None" },
            ),
            Row("Video HDR", hdr(decoder.videoCodecs.flatMap { it.hdrFormats.orEmpty() })),
            Row(
                "Display",
                "${display.width}×${display.height} at ${"%.0f".format(display.refreshRate)} Hz, " +
                    "HDR ${hdr(display.hdrFormats)}",
            ),
            Row("Audio output", "${audio.channels} channels"),
        )
    }

    private fun hdr(formats: List<enterprises.legitimate.rabbitears.api.models.HdrFormat>) =
        formats.map { it.value }.distinct().joinToString(", ").ifEmpty { "None" }

    fun capabilitiesJson(snapshot: CapabilitySnapshot): String =
        Serializer.kotlinxSerializationJson.encodeToString(
            CapabilitySnapshot.serializer(),
            snapshot,
        )

    /**
     * The page as plain text: [rows], then [capabilities], when sent, as the JSON the server hears,
     * then the [errors] this device reported, newest first.
     */
    fun text(rows: List<Row>, errors: List<ClientError>, capabilities: String? = null): String =
        buildString {
            rows.forEach { appendLine("${it.label}: ${it.value}") }
            capabilities?.let {
                appendLine()
                appendLine("Capabilities:")
                appendLine(it)
            }
            appendLine()
            if (errors.isEmpty()) append("Recent errors: none")
            else {
                appendLine("Recent errors:")
                errors.reversed().forEach { append("${it.at} ${it.context}: ${it.message}\n") }
            }
        }
        .trimEnd()
}
