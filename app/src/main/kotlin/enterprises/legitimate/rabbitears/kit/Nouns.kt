package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.PlaylistEntryKind
import enterprises.legitimate.rabbitears.api.models.PlaylistKind

/** The word a count of things is said in. */
object Nouns {
    /** What a playlist of this kind holds. */
    fun held(kind: PlaylistKind) =
        when (kind) {
            PlaylistKind.movies -> "movie"
            PlaylistKind.tv -> "episode"
            PlaylistKind.music -> "song"
            PlaylistKind.youtube -> "video"
            PlaylistKind.unknown_default_open_api -> "item"
        }

    /** What an entry that stands for several things holds; null for one that stands for one. */
    fun held(kind: PlaylistEntryKind): String? =
        when (kind) {
            PlaylistEntryKind.artist,
            PlaylistEntryKind.album -> "song"
            PlaylistEntryKind.collection -> "movie"
            PlaylistEntryKind.channel -> "video"
            else -> null
        }
}
