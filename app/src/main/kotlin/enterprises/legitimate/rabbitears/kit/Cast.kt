package enterprises.legitimate.rabbitears.kit

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import enterprises.legitimate.rabbitears.api.infrastructure.Serializer
import enterprises.legitimate.rabbitears.api.models.CapabilitySnapshot
import enterprises.legitimate.rabbitears.api.models.PlaybackPlatform
import enterprises.legitimate.rabbitears.api.models.PlaybackStream
import java.net.URI
import java.net.URLEncoder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * A Cast receiver that plays sessions in this device's place: a session is started for it with its
 * own [snapshot], and its stream goes to it as a standard media LOAD.
 */
interface Receiver {
    val snapshot: CapabilitySnapshot

    /** Loads [request]'s stream, playing it unless [play] is false. */
    fun load(request: CastLoad, play: Boolean)

    /** Shows the text track of the stream's sidecar at [index], or none when null. */
    fun showText(index: Int?)
}

/** A media LOAD for a receiver. A null [positionMs] joins a live stream at its live edge. */
data class CastLoad(
    val contentId: String,
    val contentType: String,
    val live: Boolean,
    val positionMs: Long?,
    val title: String,
    val subtitle: String?,
    val imageUrl: String?,
    /** `{"server", "stream", "sessionId"}` as JSON, which the receiver plays the session by. */
    val customData: String,
)

sealed interface ReceiverMessage {
    data class Capabilities(val snapshot: CapabilitySnapshot) : ReceiverMessage

    /** The receiver moved to another stream itself: a station's next program, or a fallback. */
    data class Stream(val stream: PlaybackStream) : ReceiverMessage

    /** The receiver's session ended: `finished`, `stopped` or `error`. */
    data class Ended(val reason: String, val positionMs: Long) : ReceiverMessage
}

object Cast {
    const val NAMESPACE = "urn:x-cast:enterprises.legitimate.rabbitears"
    const val GET_CAPABILITIES = """{"type":"getCapabilities"}"""

    private val json = Serializer.kotlinxSerializationJson

    /** The server's own types for a file it serves whole, by container. */
    private val fileTypes =
        mapOf(
            "mp4" to "video/mp4",
            "mov" to "video/quicktime",
            "mkv" to "video/x-matroska",
            "webm" to "video/webm",
            "ts" to "video/mp2t",
            "avi" to "video/x-msvideo",
            "flac" to "audio/flac",
            "mp3" to "audio/mpeg",
            "ogg" to "audio/ogg",
            "wav" to "audio/wav",
            "aiff" to "audio/aiff",
        )

    /**
     * A message from the receiver; null for one this app does not know or cannot read. A snapshot
     * with a value this app lacks is sent back to the server as the session's, so it is unread.
     */
    fun parse(text: String): ReceiverMessage? = runCatching {
        val message = json.parseToJsonElement(text).jsonObject
        when (message["type"]?.jsonPrimitive?.content) {
            "capabilities" ->
                json
                    .decodeFromJsonElement(
                        CapabilitySnapshot.serializer(),
                        message.getValue("snapshot"),
                    )
                    .takeUnless {
                        OpenEnums.carries(
                            json.encodeToJsonElement(CapabilitySnapshot.serializer(), it),
                        )
                    }
                    ?.let(ReceiverMessage::Capabilities)
            "stream" ->
                ReceiverMessage.Stream(
                    json.decodeFromJsonElement(
                        PlaybackStream.serializer(),
                        message.getValue("stream"),
                    ),
                )
            "ended" ->
                ReceiverMessage.Ended(
                    message.getValue("reason").jsonPrimitive.content,
                    message["positionMs"]?.jsonPrimitive?.longOrNull ?: 0,
                )
            else -> null
        }
    }
        .getOrNull()

    /**
     * The server's address for the receiver: [publicUrl] when it is https, as a receiver page on
     * https may be refused plain-http media, else [own], where this device reaches it.
     */
    fun base(publicUrl: String?, own: String): String =
        publicUrl?.takeIf { it.startsWith("https://", ignoreCase = true) }?.trimEnd('/') ?: own

    /**
     * The LOAD of [stream] on [base], with [imageUrl] or else the session's poster as its image,
     * which the notification shows too. A file goes as its [container]'s type, a station [live]; a
     * live stream joins at its live edge, anything else at the session's position.
     */
    fun load(
        base: String,
        stream: PlaybackStream,
        container: String?,
        title: String,
        subtitle: String?,
        live: Boolean = false,
        imageUrl: String? = null,
    ): CastLoad {
        val type =
            if (stream.streamKind == PlaybackStream.StreamKind.hls) "application/x-mpegurl"
            else if (container == "mp4" && stream.audio != null) "audio/mp4"
            else fileTypes[container] ?: "video/mp4"
        val custom = buildJsonObject {
            put("server", base)
            put("stream", json.encodeToJsonElement(PlaybackStream.serializer(), stream))
            put("sessionId", stream.sessionId)
        }
        return CastLoad(
            URI("$base/").resolve(stream.streamUrl).toString(),
            type,
            live,
            if (stream.live == true) null else stream.positionMs,
            title,
            subtitle,
            imageUrl ?: stream.streamKey?.let { artwork(base, it) },
            custom.toString(),
        )
    }

    /**
     * What a session starts with: the [receiver]'s snapshot when there is one, whose network group
     * is a placeholder that this device's path replaces; else this device's own.
     */
    fun snapshot(
        receiver: Receiver?,
        facts: DeviceFacts,
        server: ServerEndpoint,
        quality: QualityChoice,
    ): CapabilitySnapshot =
        receiver?.snapshot?.copy(network = Snapshot.network(facts.path, server, quality))
            ?: Snapshot.snapshot(facts, server, quality)

    /** The platform a session is started for: `chromecast` on a [receiver], else this device's. */
    fun platform(receiver: Receiver?): PlaybackPlatform? =
        PlaybackPlatform.chromecast.takeIf { receiver != null }

    /**
     * The poster of the item a session plays, which needs no credential; 404 when the item has
     * none.
     */
    private fun artwork(base: String, streamKey: String) =
        "$base/api/v2/playback/streams/" +
            URLEncoder.encode(streamKey, "UTF-8").replace("+", "%20") +
            "/artwork"

    /** [load], with the server's public address and the file's container asked of [api]. */
    suspend fun request(
        api: Api,
        stream: PlaybackStream,
        title: String,
        subtitle: String?,
        live: Boolean = false,
        imageUrl: String? = null,
    ): CastLoad {
        val publicUrl = runCatching {
            api.call { system.getHealth() }
        }
            .getOrNull()
            ?.publicUrl
            ?.toString()
        val container =
            if (stream.streamKind != PlaybackStream.StreamKind.file) null
            else
                stream.audio?.source?.container
                    ?: runCatching { api.call { media.getMediaFile(stream.mediaFileId) } }
                        .getOrNull()
                        ?.container
        val own = api.endpoint.resolveStream("/").trimEnd('/')
        return load(base(publicUrl, own), stream, container, title, subtitle, live, imageUrl)
    }
}

/**
 * Which output's LOAD a receiver plays: that output alone is told of the receiver's own changes,
 * and alone shows its controls, so a receiver has one set.
 */
class CastOwner<T : Any> {
    var current by mutableStateOf<T?>(null)
        private set

    fun take(owner: T) {
        current = owner
    }

    /** Whether [owner] held the receiver, which it no longer does. */
    fun release(owner: T): Boolean {
        if (current !== owner) return false
        current = null
        return true
    }

    /** The receiver's session ended: who held it, which no one does now. */
    fun end(): T? = current.also { current = null }
}
