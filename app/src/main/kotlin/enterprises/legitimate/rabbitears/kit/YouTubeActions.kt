package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.YouTubeChannelWatchInput

/**
 * putYouTubeChannelWatchState through the queue: every video of the channel marked at once, as the
 * server marks each (watchstate.Mark, position 0) unless its state changed after this. A channel of
 * more videos than an action may name is marked on the server at once.
 */
internal suspend fun YouTubeModel.markChannel(channel: String, watched: Boolean) {
    val profile = profileId
    val videos = replica.read { db ->
        db.rows(
            "SELECT id FROM item WHERE kind = 'video' AND parent_id = ?",
            ReplicaRows.id(channel),
        ) {
            Uid.text(it.getBlob(0))
        }
    }
    queue.act(
        "putYouTubeChannelWatchState",
        profile,
        videos.map { ActionQueue.watchKey(profile, it) },
        call = { at ->
            youtube.putYouTubeChannelWatchState(
                profileId = profile,
                channelId = channel,
                youTubeChannelWatchInput = YouTubeChannelWatchInput(watched, at),
            )
        },
        apply = { db, at -> ActionQueue.mark(db, profile, videos, watched, at) },
    )
}
