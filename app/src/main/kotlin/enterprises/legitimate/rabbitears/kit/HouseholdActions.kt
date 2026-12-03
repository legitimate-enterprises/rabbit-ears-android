package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import enterprises.legitimate.rabbitears.api.models.KidsContentBatchInput
import enterprises.legitimate.rabbitears.api.models.KidsContentInput
import enterprises.legitimate.rabbitears.api.models.ProfilePreferences
import enterprises.legitimate.rabbitears.api.models.YouTubeChannelForKidsInput

/*
 * The household's writes on rows that already exist: kids' content and profile settings, each
 * applied to the replica at once and queued.
 */

/**
 * setKidsContent, or clearKidsContent for null: a movie's or show's own override, null leaving it
 * to the rating; its seasons and episodes follow it through the replica's views.
 */
suspend fun ActionQueue.setKidsContent(on: Boolean?, item: String, profileId: String) =
    act(
        if (on != null) "setKidsContent" else "clearKidsContent",
        profileId,
        listOf(touchedRow("item", item)),
        call = {
            if (on != null) items.setKidsContent(item, KidsContentInput(on))
            else items.clearKidsContent(item)
        },
        apply = { db, _ -> setKids(db, on, listOf(item)) },
    )

/** setKidsContents: movies, shows and channels, an action per [ActionQueue.ITEMS_LIMIT] of them. */
suspend fun ActionQueue.setKidsContents(on: Boolean, ids: List<String>, profileId: String) {
    for (chunk in ids.chunked(ActionQueue.ITEMS_LIMIT)) act(
        "setKidsContents",
        profileId,
        chunk.map { touchedRow("item", it) },
        call = { items.setKidsContents(KidsContentBatchInput(chunk, on)) },
        apply = { db, _ -> setKids(db, on, chunk) },
    )
}

suspend fun ActionQueue.setYouTubeChannelForKids(
    forKids: Boolean,
    channel: String,
    profileId: String,
) =
    act(
        "setYouTubeChannelForKids",
        profileId,
        listOf(touchedRow("item", channel)),
        call = { youtube.setYouTubeChannelForKids(channel, YouTubeChannelForKidsInput(forKids)) },
        apply = { db, _ -> setKids(db, forKids, listOf(channel)) },
    )

/**
 * setProfilePreferences on [profileId]'s own settings; a null leaves one as it is. account_card
 * mirrors the color.
 */
suspend fun ActionQueue.setProfilePreferences(preferences: ProfilePreferences, profileId: String) =
    act(
        "setProfilePreferences",
        profileId,
        listOfNotNull(
            touchedRow("account", profileId),
            preferences.color?.let { touchedRow("account_card", profileId) },
        ),
        call = { profiles.setProfilePreferences(profileId, preferences) },
        apply = { db, _ ->
            val id = ReplicaRows.id(profileId)
            db.execute(
                "UPDATE account SET color = COALESCE(?, color), " +
                    "hide_kids_content = COALESCE(?, hide_kids_content), " +
                    "no_autoplay = COALESCE(?, no_autoplay), " +
                    "skip_forward_seconds = COALESCE(?, skip_forward_seconds), " +
                    "skip_back_seconds = COALESCE(?, skip_back_seconds) WHERE id = ?",
                preferences.color,
                preferences.hideKidsContent,
                preferences.autoplay?.not(),
                preferences.skipForwardSeconds?.value?.toLong(),
                preferences.skipBackSeconds?.value?.toLong(),
                id,
            )
            preferences.color?.let {
                db.execute("UPDATE account_card SET color = ? WHERE id = ?", it, id)
            }
        },
    )

private fun setKids(db: SQLiteConnection, value: Boolean?, ids: List<String>) {
    for (id in ids) db.execute(
        "UPDATE item SET kids_content = ? WHERE id = ?",
        value,
        ReplicaRows.id(id),
    )
}
