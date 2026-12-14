package enterprises.legitimate.rabbitears.kit

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.sqlite.SQLiteConnection
import enterprises.legitimate.rabbitears.api.models.Audience
import enterprises.legitimate.rabbitears.api.models.YouTubeChannel
import enterprises.legitimate.rabbitears.api.models.YouTubeChannelSort
import enterprises.legitimate.rabbitears.api.models.YouTubeVideo
import enterprises.legitimate.rabbitears.api.models.YouTubeVideoSort
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** Channel: the header and every video newest first. */
data class ChannelDetail(val channel: YouTubeChannel, val videos: List<YouTubeVideo>) {
    val status
        get() = videos.status()
}

enum class VideoSort(val label: String, val api: YouTubeVideoSort) {
    Newest("Newest", YouTubeVideoSort.newest),
    Oldest("Oldest", YouTubeVideoSort.oldest),
    Title("Title", YouTubeVideoSort.title),
    Channel("Channel", YouTubeVideoSort.channel),
    Length("Length", YouTubeVideoSort.length),
    Played("Recently played", YouTubeVideoSort.played),
}

enum class ChannelSort(val label: String, val api: YouTubeChannelSort) {
    Title("Title", YouTubeChannelSort.title),
    Latest("Latest video", YouTubeChannelSort.latest),
}

/**
 * The active profile's YouTube, read from the replica as the server's views let it see, and its
 * watch state, queued. Watch state is the profile's, written per video or per channel.
 */
class YouTubeModel(
    val api: Api,
    val replica: Replica,
    val queue: ActionQueue,
    val profileId: String,
) {
    var channels by mutableStateOf<List<YouTubeChannel>?>(null)
        private set

    /** Each channel's status, by id; one with no video is absent. */
    var statuses by mutableStateOf<Map<String, WatchStatus>>(emptyMap())
        private set

    var error by mutableStateOf<String?>(null)
        private set

    /** shortcut: one page of 200 videos per view; page on scroll once channels keep more. */
    suspend fun videos(
        sort: VideoSort,
        reversed: Boolean = false,
        unwatched: Boolean = false,
        inProgress: Boolean = false,
        channelId: String? = null,
        limit: Int = Paging.PAGE,
    ): List<YouTubeVideo> = read { db, me ->
        YouTubeRows.videos(
                db,
                me,
                YouTubeRows.VideoFilter(
                    channelId = channelId,
                    unwatched = unwatched,
                    inProgress = inProgress,
                    sort = sort.api.value,
                    reversed = reversed,
                    limit = limit,
                ),
            )
            .first
    }
        .orEmpty()

    /** Videos whose title holds [query], newest first. A blank query asks nothing. */
    suspend fun search(query: String): List<YouTubeVideo> {
        val q =
            query.trim().take(QUERY).ifEmpty {
                return emptyList()
            }
        return read { db, me ->
            YouTubeRows.videos(db, me, YouTubeRows.VideoFilter(query = q, limit = Paging.PAGE))
                .first
        }
            .orEmpty()
    }

    suspend fun loadChannels(sort: ChannelSort = ChannelSort.Title, reversed: Boolean = false) {
        read { db, me ->
            YouTubeRows.channels(db, me, sort = sort.api.value, reversed = reversed) to
                YouTubeRows.statuses(db, me)
        }
            ?.let { (found, status) ->
                channels = found
                statuses = status
            }
    }

    suspend fun channel(id: String): ChannelDetail? = read { db, me ->
        val channel =
            found(YouTubeRows.channels(db, me, id = id, audience = YouTubeRows.Audience.Open))
        val videos =
            YouTubeRows.videos(
                    db,
                    me,
                    YouTubeRows.VideoFilter(channelId = id, limit = Int.MAX_VALUE - 1),
                )
                .first
        ChannelDetail(channel, videos)
    }

    suspend fun video(id: String): YouTubeVideo? = read { db, me ->
        found(
            YouTubeRows.videos(
                    db,
                    me,
                    YouTubeRows.VideoFilter(id = id, audience = YouTubeRows.Audience.Open),
                )
                .first,
        )
    }

    /** The videos of its channel published just before and just after [id]. */
    suspend fun neighbors(id: String): Pair<YouTubeVideo?, YouTubeVideo?> =
        read { db, me ->
            val (previous, next) = ReplicaRows.neighbors(db, CHANNEL_VIDEOS, VIDEO_ORDER, id, me)
            fun video(of: String) =
                YouTubeRows.videos(
                        db,
                        me,
                        YouTubeRows.VideoFilter(id = of, audience = YouTubeRows.Audience.Open),
                    )
                    .first
                    .firstOrNull()
            previous?.let(::video) to next?.let(::video)
        } ?: (null to null)

    /** Who the channel is for, as its page shows; null when it can't be read. */
    suspend fun audience(channelId: String): Audience? = read { db, me ->
        found(YouTubeRows.channels(db, me, id = channelId, audience = YouTubeRows.Audience.Open))
            .shownAudience
    }

    /** Who the channel is for, any adult's to set; false when it was refused. */
    suspend fun setAudience(channelId: String, audience: Audience): Boolean = call {
        queue.setAudience(audience, channelId, profileId)
    }

    /** Marks a selection of channels and videos, queued; a channel marks each video. */
    suspend fun setWatched(ids: List<String>, watched: Boolean): Boolean = call {
        queue.putWatchStates(watched, ids, profileId, replica)
    }

    /** Marks a selection of channels for [audience], queued. */
    suspend fun setAudience(ids: List<String>, audience: Audience): Boolean = call {
        queue.setAudiences(audience, ids, profileId)
    }

    /** Mark all watched, or unwatched, on Channel, queued. */
    suspend fun setWatched(channelId: String, watched: Boolean): Boolean = call {
        markChannel(channelId, watched)
    }

    /** Watched on Video, queued; either way the resume position is forgotten. */
    suspend fun setWatched(video: YouTubeVideo, watched: Boolean): Boolean = call {
        queue.putWatchState(watched, item = video.id, profileId = profileId)
    }

    /** Dismiss on Video, queued: it leaves In progress, still watched or not as it was. */
    suspend fun dismiss(video: YouTubeVideo): Boolean = call {
        queue.dismissWatchState(video.id, profileId)
    }

    /** Null after an error, which [error] names. */
    private suspend fun <T> read(body: (SQLiteConnection, String) -> T): T? =
        try {
            replica.read { body(it, profileId) }.also { error = null }
        } catch (e: Exception) {
            error = AppError.from(e, AppError.SignedOut).message
            null
        }

    /** False after an error, which [error] names. */
    private suspend fun call(block: suspend () -> Unit): Boolean =
        try {
            block()
            error = null
            true
        } catch (e: Exception) {
            error = AppError.from(e, AppError.SignedOut).message
            false
        }

    companion object {
        /** The longest search sent; the rest is cut. */
        const val QUERY = 200
    }
}

/** The watched fraction Play resumes the video at; null when Play starts it from the top. */
fun YouTubeVideo.resumeProgress(): Double? =
    durationMs?.takeIf { it > 0 && positionMs > 0 }?.let { minOf(1.0, positionMs.toDouble() / it) }

fun List<YouTubeVideo>.status() =
    watchStatus(size, count { it.watched }, count { !it.watched && it.positionMs > 0 })

fun YouTubeVideo.status() = listOf(this).status()

/** When a video came out: `today`, `3 days ago`, `last month`. */
fun Format.published(day: LocalDate, today: LocalDate = LocalDate.now()): String {
    val days = ChronoUnit.DAYS.between(day, today)
    fun ago(count: Long, unit: String) = if (count == 1L) "last $unit" else "$count ${unit}s ago"
    return when {
        days < 1 -> "today"
        days == 1L -> "yesterday"
        days < 7 -> "$days days ago"
        days < 30 -> ago(days / 7, "week")
        days < 365 -> ago(days / 30, "month")
        else -> ago(days / 365, "year")
    }
}

/** A channel's caption: `214 videos 12 unwatched Last video today`, as separate parts. */
fun Format.channelParts(channel: YouTubeChannel, today: LocalDate = LocalDate.now()) =
    listOfNotNull(
        plural(channel.videoCount, "video"),
        "${channel.unwatchedCount} unwatched".takeIf { channel.unwatchedCount > 0 },
        channel.lastVideoOn?.let { "Last video ${published(it, today)}" },
    )

/** Where the video's channel avatar is asked for. */
val YouTubeVideo.channelArt: String?
    get() = channelPosterUrl

/** The [Subline] of a video's tile; [showChannel] is false on that channel's own page. */
fun YouTubeVideo.caption(showChannel: Boolean = true, today: LocalDate = LocalDate.now()) =
    Subline.video(durationMs, publishedOn, channelTitle.takeIf { showChannel }, today)
