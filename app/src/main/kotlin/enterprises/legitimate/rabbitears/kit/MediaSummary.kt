package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import enterprises.legitimate.rabbitears.api.models.Chapter
import enterprises.legitimate.rabbitears.api.models.HdrFormat
import enterprises.legitimate.rabbitears.api.models.MediaFile
import enterprises.legitimate.rabbitears.api.models.Track
import enterprises.legitimate.rabbitears.api.models.TrackKind

/**
 * What the details screens say about one media file's tracks. [name], the file's base name, comes
 * only from the server's answer; the replica holds none.
 */
class MediaSummary(
    val id: String,
    tracks: List<Track>,
    chapters: List<Chapter>,
    private val bitrate: Long?,
    private val sizeBytes: Long,
    private val name: String?,
) {
    constructor(
        file: MediaFile,
    ) : this(
        file.id,
        file.tracks,
        file.chapters,
        file.bitrate,
        file.sizeBytes,
        file.path.substringAfterLast('/'),
    )

    val video: Track? = tracks.firstOrNull { it.kind == TrackKind.video }
    val audio: List<Track> = tracks.filter { it.kind == TrackKind.audio }
    val subtitles: List<Track> = tracks.filter { it.kind == TrackKind.subtitle }
    val defaultAudio: Track? = audio.firstOrNull { it.isDefault } ?: audio.firstOrNull()
    val chapters = Chapters(chapters)
    val chapterCount = chapters.size

    /** The `4K` and `HDR` tags beside the title. */
    val tags: List<String>
        get() {
            val video = video ?: return emptyList()
            val (w, h) = (video.width ?: return emptyList()) to (video.height ?: return emptyList())
            return listOfNotNull(
                "4K".takeIf { Format.resolution(w, h) == "4K" },
                "HDR".takeIf { video.hdrFormat != null },
            )
        }

    /** Such as `4K HDR10 · HEVC · 38 Mb/s`. */
    val videoLine: String?
        get() {
            val video = video ?: return null
            var quality = Format.resolution(video.width ?: 0, video.height ?: 0)
            video.hdrFormat?.let { quality += " " + HDR_NAMES.getValue(it) }
            return listOfNotNull(
                    quality,
                    video.codec.uppercase(),
                    bitrate?.let(Format::bitrate),
                )
                .joinToString(" · ")
        }

    /**
     * Every label for up to three tracks; past that the English labels and `+N other languages`, or
     * `N languages` when none is English.
     */
    val subtitleLine: String
        get() {
            val labels = subtitles.map(::lineLabel).distinct()
            if (subtitles.size <= 3) return labels.joinToString(", ")
            val (english, rest) = subtitles.partition { isEnglish(it.language) }
            val others = rest.map { Format.language(it.language) }.distinct().size
            if (english.isEmpty())
                return if (others == 1) labels.joinToString(", ") else "$others languages"
            val more =
                when (others) {
                    0 -> null
                    1 -> "+1 other language"
                    else -> "+$others other languages"
                }
            return (english.map(::lineLabel).distinct() + listOfNotNull(more)).joinToString(", ")
        }

    /** As [label], without the language twice when the title names it: `English SDH`. */
    private fun lineLabel(track: Track): String {
        val language = Format.language(track.language)
        val title = track.title?.takeIf { it.isNotBlank() }
        val label =
            when {
                title == null -> language
                title.contains(language, ignoreCase = true) -> title
                else -> "$language $title"
            }
        return if (track.isForced) "$label (forced)" else label
    }

    private fun isEnglish(code: String?) =
        code?.lowercase()?.split('-', '_')?.first() in setOf("en", "eng")

    val fileLine: String
        get() = listOfNotNull(name, Format.bytes(sizeBytes)).joinToString(" · ")

    /** `English · 5.1` for audio; `English SDH` or `English (forced)` for subtitles. */
    fun label(track: Track): String {
        val language = Format.language(track.language)
        if (track.kind == TrackKind.audio) {
            val channels =
                track.channels?.let { CHANNELS[it] ?: "$it ch" } ?: track.codec.uppercase()
            return "$language · $channels"
        }
        val label = track.title?.let { "$language $it" } ?: language
        return if (track.isForced) "$label (forced)" else label
    }

    companion object {
        /** getMediaFile as the replica holds it; null for a file it does not hold. */
        internal fun read(id: ByteArray, db: SQLiteConnection): MediaSummary? {
            val (size, bitrate) =
                db.rows("SELECT size_bytes, bitrate FROM media_file WHERE id = ?", id) {
                        it.getLong(0) to if (it.isNull(1)) null else it.getLong(1)
                    }
                    .firstOrNull() ?: return null
            val tracks =
                db.rows("SELECT * FROM track WHERE media_file_id = ? ORDER BY stream_index", id) {
                        it.row()
                    }
                    .mapNotNull(::track)
            val chapters =
                db.rows("SELECT * FROM chapter WHERE media_file_id = ? ORDER BY position", id) {
                    Chapter(
                        Uid.text(it.getBlob(0)),
                        it.getLong(2).toInt(),
                        it.getLong(3),
                        it.getLong(4),
                        if (it.isNull(5)) null else it.getText(5),
                    )
                }
            return MediaSummary(Uid.text(id), tracks, chapters, bitrate, size, null)
        }

        private fun track(row: Map<String, Any?>): Track? {
            val kind = TrackKind.entries.firstOrNull { it.value == row["kind"] } ?: return null
            fun int(column: String) = (row[column] as Long?)?.toInt()
            return Track(
                id = Uid.text(row["id"] as ByteArray),
                streamIndex = (row["stream_index"] as Long).toInt(),
                kind = kind,
                codec = row["codec"] as String? ?: "",
                isDefault = row["is_default"] == 1L,
                isForced = row["is_forced"] == 1L,
                profile = row["profile"] as String?,
                level = int("level"),
                language = row["language"] as String?,
                title = row["title"] as String?,
                bitrate = row["bitrate"] as Long?,
                width = int("width"),
                height = int("height"),
                frameRate = (row["frame_rate"] as Number?)?.toDouble(),
                bitDepth = int("bit_depth"),
                pixelFormat = row["pixel_format"] as String?,
                colorPrimaries = row["color_primaries"] as String?,
                colorTransfer = row["color_transfer"] as String?,
                hdrFormat = HdrFormat.entries.firstOrNull { it.value == row["hdr_format"] },
                channels = int("channels"),
                channelLayout = row["channel_layout"] as String?,
                sampleRate = int("sample_rate"),
                subtitleIsText = (row["subtitle_is_text"] as Long?)?.let { it != 0L },
            )
        }

        val HDR_NAMES =
            mapOf(
                HdrFormat.hdr10 to "HDR10",
                HdrFormat.hdr10plus to "HDR10+",
                HdrFormat.dolby_vision to "Dolby Vision",
                HdrFormat.hlg to "HLG",
            )
        val CHANNELS = mapOf(1 to "Mono", 2 to "Stereo", 6 to "5.1", 8 to "7.1")
    }
}
