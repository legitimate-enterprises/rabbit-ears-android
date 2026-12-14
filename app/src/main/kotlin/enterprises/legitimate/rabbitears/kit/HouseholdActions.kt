package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import enterprises.legitimate.rabbitears.api.models.Audience
import enterprises.legitimate.rabbitears.api.models.AudienceBatchInput
import enterprises.legitimate.rabbitears.api.models.AudienceInput
import enterprises.legitimate.rabbitears.api.models.ProfilePreferences

/*
 * The household's writes on rows that already exist: audiences and profile settings, each
 * applied to the replica at once and queued.
 */

/**
 * setAudience, or clearAudience for null: a movie, show or channel marked for [audience], null
 * leaving a movie or show to its rating and a channel to adults. Seasons, episodes and videos
 * follow it through the replica's views.
 */
suspend fun ActionQueue.setAudience(audience: Audience?, item: String, profileId: String) =
    act(
        if (audience != null) "setAudience" else "clearAudience",
        profileId,
        listOf(touchedRow("item", item)),
        call = {
            if (audience != null)
                items.setAudience(itemId = item, audienceInput = AudienceInput(audience))
            else items.clearAudience(item)
        },
        apply = { db, _ -> setAudience(db, audience, listOf(item)) },
    )

/** setAudiences: movies, shows and channels, an action per [ActionQueue.ITEMS_LIMIT] of them. */
suspend fun ActionQueue.setAudiences(audience: Audience, ids: List<String>, profileId: String) {
    for (chunk in ids.chunked(ActionQueue.ITEMS_LIMIT)) act(
        "setAudiences",
        profileId,
        chunk.map { touchedRow("item", it) },
        call = { items.setAudiences(AudienceBatchInput(chunk, audience)) },
        apply = { db, _ -> setAudience(db, audience, chunk) },
    )
}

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
        call = {
            profiles.setProfilePreferences(profileId = profileId, profilePreferences = preferences)
        },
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
            preferences.audioLanguage?.let {
                db.execute("UPDATE account SET audio_language = NULLIF(?, '') WHERE id = ?", it, id)
            }
            preferences.subtitleLanguage?.let {
                db.execute(
                    "UPDATE account SET subtitle_language = NULLIF(?, '') WHERE id = ?",
                    it,
                    id,
                )
            }
            preferences.color?.let {
                db.execute("UPDATE account_card SET color = ? WHERE id = ?", it, id)
            }
        },
    )

private fun setAudience(db: SQLiteConnection, audience: Audience?, ids: List<String>) {
    for (id in ids) db.execute(
        "UPDATE item SET audience = ?1, shown_audience = ${ReplicaRows.shownAudienceSql("?1")} " +
            "WHERE id = ?2",
        audience?.value,
        ReplicaRows.id(id),
    )
}
