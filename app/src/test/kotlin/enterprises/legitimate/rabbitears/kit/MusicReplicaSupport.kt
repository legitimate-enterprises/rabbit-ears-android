package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection

/*
 * Music and YouTube rows of sync schema 1, in library 3 (music) and 4 (YouTube) as the scanner files
 * them. A file's edition, media file and first track share the item's id.
 */

fun SQLiteConnection.artist(
    id: Int,
    name: String,
    sort: String? = null,
    added: String = "2026-01-01T00:00:00Z",
) =
    execute(
        "INSERT INTO item(id, library_id, kind, parsed_title, sort_title, added_at) " +
            "VALUES (?, ${sqlId(3)}, 'artist', ?, ?, ?)",
        idBytes(id),
        name,
        sort,
        ms(added),
    )

fun SQLiteConnection.album(
    id: Int,
    title: String,
    artist: Int,
    year: Int? = null,
    sort: String? = null,
    added: String = "2026-01-01T00:00:00Z",
) =
    execute(
        "INSERT INTO item(id, library_id, parent_id, kind, parsed_title, parsed_year, sort_title, added_at) " +
            "VALUES (?, ${sqlId(3)}, ?, 'album', ?, ?, ?, ?)",
        idBytes(id),
        idBytes(artist),
        title,
        year,
        sort,
        ms(added),
    )

/** A song with one file of [durationMs] whose audio is [codec]; no codec, no file. */
fun SQLiteConnection.song(
    id: Int,
    title: String,
    album: Int,
    disc: Int? = null,
    track: Int? = null,
    performer: Int? = null,
    year: Int? = null,
    explicit: Boolean = false,
    durationMs: Long = 200_000,
    codec: String? = "flac",
    missing: Boolean = false,
    added: String = "2026-01-01T00:00:00Z",
) {
    execute(
        "INSERT INTO item(id, library_id, parent_id, kind, parsed_title, parsed_year, disc_number, " +
            "track_number, artist_id, added_at, explicit) VALUES (?, ${sqlId(3)}, ?, 'song', ?, ?, ?, ?, ?, ?, ?)",
        idBytes(id),
        idBytes(album),
        title,
        year,
        disc,
        track,
        performer?.let(::idBytes),
        ms(added),
        explicit,
    )
    if (codec != null) file(id, durationMs, "audio", codec, missing = missing)
}

/**
 * Provider facts as the server shows them: MusicBrainz's, matched, unless [status] says otherwise.
 */
fun SQLiteConnection.described(
    id: Int,
    overview: String? = null,
    mbid: String? = null,
    status: String = "matched",
) =
    execute(
        "INSERT INTO item_metadata(item_id, source, provider, status, overview, external_id) " +
            "VALUES (?, 'remote', 'musicbrainz', ?, ?, ?)",
        idBytes(id),
        status,
        overview,
        mbid,
    )

fun SQLiteConnection.genre(id: Int, name: String, on: Int) {
    execute("INSERT OR IGNORE INTO genre(id, name) VALUES (?, ?)", idBytes(id), name)
    execute("INSERT INTO item_genre VALUES (?, ?, 'remote')", idBytes(on), idBytes(id))
}

fun SQLiteConnection.file(
    id: Int,
    durationMs: Long,
    kind: String,
    codec: String,
    height: Int? = null,
    missing: Boolean = false,
) {
    execute("INSERT INTO edition(id, item_id) VALUES (?, ?)", idBytes(id), idBytes(id))
    execute("INSERT INTO edition_file VALUES (?, ?)", idBytes(id), idBytes(id))
    execute(
        "INSERT INTO media_file(id, size_bytes, duration_ms, missing_at) VALUES (?, 1, ?, ?)",
        idBytes(id),
        durationMs,
        if (missing) 1 else null,
    )
    execute(
        "INSERT INTO track(id, media_file_id, stream_index, kind, codec, height) VALUES (?, ?, 0, ?, ?, ?)",
        idBytes(id),
        idBytes(id),
        kind,
        codec,
        height,
    )
}

/** A channel of library 4; [audience] is who it is marked for. */
fun SQLiteConnection.channel(
    id: Int,
    title: String,
    audience: String? = null,
    external: String? = null,
    overview: String? = null,
    added: String = "2026-01-01T00:00:00Z",
) {
    execute(
        "INSERT INTO item(id, library_id, kind, parsed_title, added_at, audience) " +
            "VALUES (?, ${sqlId(4)}, 'channel', ?, ?, ?)",
        idBytes(id),
        title,
        ms(added),
        audience,
    )
    shown(id)
    youTubeMetadata(id, external, overview, published = null)
}

/** A video with its local metadata, as the scanner reads it from its sidecar. */
fun SQLiteConnection.video(
    id: Int,
    title: String,
    channel: Int,
    published: String? = null,
    external: String? = null,
    overview: String? = null,
    durationMs: Long? = null,
    height: Int? = null,
    added: String = "2026-01-01T00:00:00Z",
) {
    execute(
        "INSERT INTO item(id, library_id, parent_id, kind, parsed_title, added_at) " +
            "VALUES (?, ${sqlId(4)}, ?, 'video', ?, ?)",
        idBytes(id),
        idBytes(channel),
        title,
        ms(added),
    )
    youTubeMetadata(id, external, overview, published)
    if (durationMs != null) file(id, durationMs, "video", "h264", height)
}

private fun SQLiteConnection.youTubeMetadata(
    id: Int,
    external: String?,
    overview: String?,
    published: String?,
) =
    execute(
        "INSERT INTO item_metadata(item_id, source, provider, status, overview, external_id, published_at) " +
            "VALUES (?, 'local', 'youtube', 'matched', ?, ?, ?)",
        idBytes(id),
        overview,
        external,
        published?.let(::ms),
    )
