package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import enterprises.legitimate.rabbitears.api.models.PlaylistEntriesInput
import enterprises.legitimate.rabbitears.api.models.PlaylistEntry
import enterprises.legitimate.rabbitears.api.models.PlaylistEntryInput
import enterprises.legitimate.rabbitears.api.models.PlaylistHouseholdShareInput
import enterprises.legitimate.rabbitears.api.models.PlaylistInput
import enterprises.legitimate.rabbitears.api.models.PlaylistKind
import enterprises.legitimate.rabbitears.api.models.PlaylistShareAccess
import enterprises.legitimate.rabbitears.api.models.PlaylistShareChange
import enterprises.legitimate.rabbitears.api.models.PlaylistShareInput
import enterprises.legitimate.rabbitears.api.models.SyncTouched

/*
 * The playlist writes this device makes. A create carries its client ids, and `apply` writes the
 * rows and audit cells the server will.
 */

/** The profile's new playlist under the client id [id]. */
suspend fun ActionQueue.createPlaylist(
    profileId: String,
    id: String,
    name: String,
    kind: PlaylistKind,
) =
    act(
        "createPlaylist",
        profileId,
        listOf(touchedRow("playlist", id)),
        call = {
            playlists.createPlaylist(
                profileId = profileId,
                playlistInput = PlaylistInput(name, kind, id),
            )
        },
        apply = { db, at ->
            db.execute(
                "INSERT INTO playlist(id, account_id, owner_id, name, kind, station_owned, " +
                    "created_at, modified_at, created_by, modified_by) " +
                    "VALUES (?1, ?2, ?2, ?3, ?4, 0, ?5, ?5, ?2, ?2)",
                ReplicaRows.id(id),
                ReplicaRows.id(profileId),
                name,
                kind.value,
                at,
            )
        },
    )

/**
 * One entry, named in [entry] with its client id, rank and edition as the server is to write it.
 */
suspend fun ActionQueue.addEntry(profileId: String, playlist: String, entry: PlaylistEntryInput) =
    act(
        "addPlaylistEntry",
        profileId,
        touchedEntries(listOf(entry)),
        call = {
            playlists.addPlaylistEntry(
                profileId = profileId,
                playlistId = playlist,
                playlistEntryInput = entry,
            )
        },
        apply = { db, at -> insertEntries(db, listOf(entry), playlist, profileId, at) },
    )

/**
 * Entries appended in consecutive calls of at most [ActionQueue.ITEMS_LIMIT], as addEntry names
 * each; the server ranks each call's itself, after its last entry, as [entries] already are.
 */
suspend fun ActionQueue.addEntries(
    profileId: String,
    playlist: String,
    entries: List<PlaylistEntryInput>,
) {
    for (chunk in entries.chunked(ActionQueue.ITEMS_LIMIT)) {
        val sent = chunk.map { it.copy(rank = null) }
        act(
            "addPlaylistEntries",
            profileId,
            touchedEntries(chunk),
            call = {
                playlists.addPlaylistEntries(
                    profileId = profileId,
                    playlistId = playlist,
                    playlistEntriesInput = PlaylistEntriesInput(sent),
                )
            },
            apply = { db, at -> insertEntries(db, chunk, playlist, profileId, at) },
        )
    }
}

suspend fun ActionQueue.renamePlaylist(
    profileId: String,
    id: String,
    name: String,
    kind: PlaylistKind,
) =
    act(
        "replacePlaylist",
        profileId,
        listOf(touchedRow("playlist", id)),
        call = {
            playlists.replacePlaylist(
                profileId = profileId,
                playlistId = id,
                playlistInput = PlaylistInput(name, kind),
            )
        },
        apply = { db, at ->
            db.execute(
                "UPDATE playlist SET name = ?, kind = ?, modified_at = ?, modified_by = ? WHERE id = ?",
                name,
                kind.value,
                at,
                ReplicaRows.id(profileId),
                ReplicaRows.id(id),
            )
        },
    )

/**
 * Refused at once while one of the owner's stations plays it, as the server refuses. Its entries,
 * shares and cover stay until the server's tombstones arrive: nothing reads them without their
 * playlist, and a rejection restores the playlist with them.
 */
suspend fun ActionQueue.deletePlaylist(profileId: String, id: String) =
    act(
        "deletePlaylist",
        profileId,
        listOf(touchedRow("playlist", id)),
        call = { playlists.deletePlaylist(profileId = profileId, playlistId = id) },
        apply = { db, _ ->
            val played =
                db.rows(
                    "SELECT EXISTS (SELECT 1 FROM station s JOIN playlist p ON p.id = s.playlist_id " +
                        "WHERE p.id = ? AND s.owner_id = p.owner_id)",
                    ReplicaRows.id(id),
                ) {
                    it.getLong(0) == 1L
                }
            if (played.single())
                throw AppError(
                    "A station plays this playlist. Delete the station or give it another playlist first.",
                )
            db.execute("DELETE FROM playlist WHERE id = ?", ReplicaRows.id(id))
        },
    )

/** Gives the entry [rank], which places it among the others. */
suspend fun ActionQueue.rankEntry(profileId: String, entry: PlaylistEntry, rank: String) =
    act(
        "replacePlaylistEntry",
        profileId,
        listOf(touchedRow("playlist_entry", entry.id)),
        call = {
            playlists.replacePlaylistEntry(
                profileId = profileId,
                playlistId = entry.playlistId,
                entryId = entry.id,
                playlistEntryInput =
                    PlaylistEntryInput(
                        itemId = entry.itemId,
                        collectionId = entry.collectionId,
                        rank = rank,
                    ),
            )
        },
        apply = { db, at ->
            db.execute(
                "UPDATE playlist_entry SET rank = ?, modified_at = ?, modified_by = ? WHERE id = ?",
                rank,
                at,
                ReplicaRows.id(profileId),
                ReplicaRows.id(entry.id),
            )
        },
    )

suspend fun ActionQueue.removeEntry(profileId: String, entry: PlaylistEntry) =
    act(
        "removePlaylistEntry",
        profileId,
        listOf(touchedRow("playlist_entry", entry.id)),
        call = {
            playlists.removePlaylistEntry(
                profileId = profileId,
                playlistId = entry.playlistId,
                entryId = entry.id,
            )
        },
        apply = { db, _ ->
            db.execute("DELETE FROM playlist_entry WHERE id = ?", ReplicaRows.id(entry.id))
        },
    )

/**
 * Creates, replaces or deletes the playlist's share with a profile, as [from] and [to] differ; null
 * is none.
 */
suspend fun ActionQueue.share(
    profileId: String,
    playlist: String,
    account: String,
    from: PlaylistShareAccess?,
    to: PlaylistShareAccess?,
) {
    val touched = listOf(touchedRow("playlist_share", playlist, account))
    val apply = { db: SQLiteConnection, at: Long ->
        share(db, "playlist_share", "account_id", playlist, account, to, at)
    }
    when {
        to == null && from == null -> {}
        to == null ->
            act(
                "deletePlaylistShare",
                profileId,
                touched,
                {
                    playlists.deletePlaylistShare(
                        profileId = profileId,
                        playlistId = playlist,
                        shareProfileId = account,
                    )
                },
                apply,
            )
        from == null ->
            act(
                "createPlaylistShare",
                profileId,
                touched,
                {
                    playlists.createPlaylistShare(
                        profileId = profileId,
                        playlistId = playlist,
                        playlistShareInput = PlaylistShareInput(account, to),
                    )
                },
                apply,
            )
        else ->
            act(
                "replacePlaylistShare",
                profileId,
                touched,
                {
                    playlists.replacePlaylistShare(
                        profileId = profileId,
                        playlistId = playlist,
                        shareProfileId = account,
                        playlistShareChange = PlaylistShareChange(to),
                    )
                },
                apply,
            )
    }
}

/** [share] for everyone in a household. */
suspend fun ActionQueue.shareWithHousehold(
    profileId: String,
    playlist: String,
    household: String,
    from: PlaylistShareAccess?,
    to: PlaylistShareAccess?,
) {
    val touched = listOf(touchedRow("playlist_household_share", playlist, household))
    val apply = { db: SQLiteConnection, at: Long ->
        share(db, "playlist_household_share", "household_id", playlist, household, to, at)
    }
    when {
        to == null && from == null -> {}
        to == null ->
            act(
                "deletePlaylistHouseholdShare",
                profileId,
                touched,
                {
                    playlists.deletePlaylistHouseholdShare(
                        profileId = profileId,
                        playlistId = playlist,
                        householdId = household,
                    )
                },
                apply,
            )
        from == null ->
            act(
                "createPlaylistHouseholdShare",
                profileId,
                touched,
                {
                    playlists.createPlaylistHouseholdShare(
                        profileId = profileId,
                        playlistId = playlist,
                        playlistHouseholdShareInput = PlaylistHouseholdShareInput(household, to),
                    )
                },
                apply,
            )
        else ->
            act(
                "replacePlaylistHouseholdShare",
                profileId,
                touched,
                {
                    playlists.replacePlaylistHouseholdShare(
                        profileId = profileId,
                        playlistId = playlist,
                        householdId = household,
                        playlistShareChange = PlaylistShareChange(to),
                    )
                },
                apply,
            )
    }
}

/**
 * A rank for position [at] among the playlist's entries other than [except], as the server's
 * rankAt: past the end is last, and no key sorts between two equal ranks, so a place between them
 * lands after both.
 */
internal fun PlaylistRows.rank(
    db: SQLiteConnection,
    playlist: ByteArray,
    except: ByteArray?,
    at: Int,
): String {
    val ranks =
        db.rows(
            "SELECT rank FROM playlist_entry WHERE playlist_id = ? AND id IS NOT ? ORDER BY rank, id",
            playlist,
            except,
        ) {
            it.getText(0)
        }
    val index = at.coerceIn(0, ranks.size)
    val lower = if (index > 0) ranks[index - 1] else null
    return FractionalIndex.key(lower, ranks.drop(index).firstOrNull { it != lower })
}

private fun touchedEntries(entries: List<PlaylistEntryInput>): List<SyncTouched> =
    entries.mapNotNull { it.id }.map { touchedRow("playlist_entry", it) }

private fun insertEntries(
    db: SQLiteConnection,
    entries: List<PlaylistEntryInput>,
    playlist: String,
    profileId: String,
    at: Long,
) {
    for (entry in entries) {
        db.execute(
            "INSERT INTO playlist_entry(id, playlist_id, item_id, collection_id, edition_id, rank, " +
                "added_at, created_at, modified_at, created_by, modified_by) " +
                "VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?7, ?7, ?8, ?8)",
            entry.id?.let(ReplicaRows::id),
            ReplicaRows.id(playlist),
            entry.itemId?.let(ReplicaRows::id),
            entry.collectionId?.let(ReplicaRows::id),
            entry.editionId?.let(ReplicaRows::id),
            entry.rank,
            at,
            ReplicaRows.id(profileId),
        )
    }
}

/** [table] holds the share and [column] whom it reaches. */
private fun share(
    db: SQLiteConnection,
    table: String,
    column: String,
    playlist: String,
    whom: String,
    access: PlaylistShareAccess?,
    at: Long,
) {
    if (access == null) {
        db.execute(
            "DELETE FROM $table WHERE playlist_id = ? AND $column = ?",
            ReplicaRows.id(playlist),
            ReplicaRows.id(whom),
        )
        return
    }
    // Not an upsert: playlist_share is a view, which takes none.
    db.execute(
        "INSERT INTO $table(playlist_id, $column, access, created_at) SELECT ?1, ?2, ?3, ?4 " +
            "WHERE NOT EXISTS (SELECT 1 FROM $table WHERE playlist_id = ?1 AND $column = ?2)",
        ReplicaRows.id(playlist),
        ReplicaRows.id(whom),
        access.value,
        at,
    )
    db.execute(
        "UPDATE $table SET access = ? WHERE playlist_id = ? AND $column = ?",
        access.value,
        ReplicaRows.id(playlist),
        ReplicaRows.id(whom),
    )
}
