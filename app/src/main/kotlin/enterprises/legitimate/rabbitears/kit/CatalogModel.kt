package enterprises.legitimate.rabbitears.kit

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.sqlite.SQLiteConnection
import enterprises.legitimate.rabbitears.api.models.Audience
import enterprises.legitimate.rabbitears.api.models.Collection
import enterprises.legitimate.rabbitears.api.models.Credit
import enterprises.legitimate.rabbitears.api.models.Edition
import enterprises.legitimate.rabbitears.api.models.FavoriteKind
import enterprises.legitimate.rabbitears.api.models.Item
import enterprises.legitimate.rabbitears.api.models.ItemCredits
import enterprises.legitimate.rabbitears.api.models.ItemKind
import enterprises.legitimate.rabbitears.api.models.ItemRelated
import enterprises.legitimate.rabbitears.api.models.LibraryKind
import enterprises.legitimate.rabbitears.api.models.Person
import enterprises.legitimate.rabbitears.api.models.RelatedCollection
import enterprises.legitimate.rabbitears.api.models.SearchResult
import enterprises.legitimate.rabbitears.api.models.Verdict
import enterprises.legitimate.rabbitears.api.models.WatchState
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Every page of a paged listing, following nextOffset until it is absent. */
suspend fun <T> pages(fetch: suspend (offset: Int?) -> Pair<List<T>, Int?>): List<T> {
    val all = mutableListOf<T>()
    var offset: Int? = null
    do {
        val (items, next) = fetch(offset)
        all += items
        offset = next
    } while (offset != null)
    return all
}

/** Loads the active profile's movies and TV and writes its watch state. */
class CatalogModel(
    val api: Api,
    val replica: Replica,
    val queue: ActionQueue,
    val profileId: String,
    /** What is downloaded, which the screens play from while the server can't be reached. */
    val offline: OfflineLibrary? = null,
    hideKidsContent: Boolean = false,
) {
    var catalog by mutableStateOf(Catalog())
        private set

    /** Whether the profile leaves kids' content out of its browsing; see [hideKids]. */
    var hideKidsContent by mutableStateOf(hideKidsContent)
        private set

    var loaded by mutableStateOf(false)
        private set

    var error by mutableStateOf<String?>(null)
        private set

    /** A load failed with no library to show instead. */
    val unavailable: Boolean
        get() = error != null && catalog.isEmpty

    /** Counts loads, so only the latest one's answer lands. */
    private var loads = 0

    /**
     * One read of the replica into [catalog] at a time, so a cancelled read, which runs on to its
     * end, holds no second reader and no read lands over a later one.
     */
    private val reading = Mutex()

    /**
     * Reads every movie, show, season and episode the profile browses, as the replica's views
     * decide, and under Hide kids' content the kids' titles apart, for the Kids pill alone. Before
     * the replica's first snapshot nothing is loaded. shortcut: the whole catalog is held in
     * memory; read each screen's rows from the replica once libraries reach tens of thousands of
     * episodes.
     */
    suspend fun load() {
        val mine = ++loads
        reading.withLock {
            if (mine != loads) return
            try {
                val next = replica.read { catalogIn(profileId, it) }
                if (mine != loads) return
                catalog = next
                error = null
            } catch (e: Replica.Failure.Empty) {
                return
            } catch (e: Exception) {
                if (mine != loads) return
                error = AppError.from(e, AppError.SignedOut).message
            }
            loaded = true
        }
    }

    suspend fun reload() = load()

    /**
     * Takes the profile's Hide setting as the server now has it, as after a change on another
     * device: a different one reads the catalog again.
     */
    suspend fun hideKids(on: Boolean) {
        if (on == hideKidsContent) return
        hideKidsContent = on
        load()
    }

    /** Marks an item watched or unwatched; a show or season marks each episode. */
    suspend fun setWatched(watched: Boolean, item: Item) {
        val targets =
            if (item.kind == ItemKind.show || item.kind == ItemKind.season)
                catalog.episodes(item.id)
            else listOf(item)
        attempt({ error = it }) {
            for (target in targets) queue.putWatchState(
                watched,
                item = target.id,
                profileId = profileId,
            )
        }
        watched(targets.map { it.id }.toSet())
    }

    /** Takes a movie or episode out of progress, keeping whether it was watched. */
    suspend fun dismiss(item: Item) {
        attempt({ error = it }) { queue.dismissWatchState(item.id, profileId) }
        watched(setOf(item.id))
    }

    /** Marks a selection; a show or season marks each episode. */
    suspend fun setWatched(watched: Boolean, items: List<Item>) {
        val marked =
            attempt({ error = it }) {
                queue.putWatchStates(watched, items.map { it.id }, profileId, replica)
            }
        // A failure may follow chunks already marked, so every state is read again.
        watched(marked?.toSet())
    }

    /** Marks a selection of movies and shows for [audience]. */
    suspend fun setAudience(items: List<Item>, audience: Audience) {
        attempt({ error = it }) { queue.setAudiences(audience, items.map { it.id }, profileId) }
        heard(Replica.Group.Library)
    }

    /**
     * Takes the replica's watch state of a title after play, which holds the server's once caught
     * up, since the server decides when a position counts as watched.
     */
    suspend fun refreshWatchState(id: String) {
        reading.withLock {
            val profile = ReplicaRows.id(profileId)
            val state =
                try {
                    replica.read { db ->
                        db.rows(
                                "SELECT * FROM watch_state WHERE account_id = ? AND item_id = ? " +
                                    "AND item_id $SEEN_BY",
                                profile,
                                ReplicaRows.id(id),
                                profile,
                            ) {
                                ReplicaRows.watchState(it.row())
                            }
                            .firstOrNull()
                    }
                } catch (e: Exception) {
                    return
                }
            // None, as after Mark as unwatched on another device.
            catalog = if (state != null) catalog.with(state) else catalog.without(id)
        }
    }

    /**
     * Takes the watch states of [ids] as the replica holds them now, dropping each it no longer
     * has, or every watch state again when null.
     */
    suspend fun watched(ids: Set<String>?) {
        reading.withLock {
            val fresh =
                runCatching { replica.read { watch(profileId, it, ids) } }.getOrNull() ?: return
            catalog = if (ids == null) catalog.watching(fresh) else catalog.watching(ids, fresh)
        }
    }

    /**
     * Takes what a commit to the replica changed: the watch states, or everything when the library
     * or the profiles changed.
     */
    suspend fun heard(group: Replica.Group) {
        when (group) {
            Replica.Group.Library,
            Replica.Group.Household -> load()
            Replica.Group.Watched -> watched(null)
            Replica.Group.Playlists,
            Replica.Group.Stations,
            Replica.Group.Favorites -> {}
            Replica.Group.Progress -> {}
        }
    }

    /**
     * The credits of an item the profile may see, as getItemCredits answers them; null otherwise or
     * when the replica could not be read.
     */
    suspend fun credits(id: String): ItemCredits? = runCatching {
        replica.read { db ->
            val item = ReplicaRows.id(id)
            if (
                db.rows(
                        "SELECT 1 FROM item WHERE id = ? AND id $SEEN_BY",
                        item,
                        ReplicaRows.id(profileId),
                    ) {}
                    .isEmpty()
            )
                return@read null
            val cast = mutableListOf<Credit>()
            val crew = mutableListOf<Credit>()
            for (row in
                db.rows(
                    "SELECT c.person_id, p.name, p.profile_path, p.headshot_url, c.kind, c.character, " +
                        "c.job, c.department FROM credit_shown c JOIN person p ON p.id = c.person_id " +
                        "WHERE c.item_id = ? ORDER BY c.kind, c.position",
                    item,
                ) {
                    it.row()
                }) {
                fun text(column: String) = (row[column] as String?)?.takeIf { it.isNotEmpty() }
                val credit =
                    Credit(
                        personId = Uid.text(row["person_id"] as ByteArray),
                        name = row["name"] as String,
                        profilePath = text("profile_path"),
                        headshotUrl = text("headshot_url"),
                        character = text("character"),
                        job = text("job"),
                        department = text("department"),
                    )
                if (row["kind"] == "cast") cast += credit else crew += credit
            }
            ItemCredits(cast, crew)
        }
    }
        .getOrNull()

    /**
     * The person and the titles crediting them that the profile browses, by title; null for one the
     * profile does not meet or an unread replica.
     */
    suspend fun person(id: String): Pair<Person, List<Item>>? = runCatching {
        replica.read { db ->
            val me = ReplicaRows.id(profileId)
            val person =
                db.rows("$PEOPLE_SQL AND p.id = ?", me, ReplicaRows.id(id)) {
                        ReplicaRows.person(it.row())
                    }
                    .firstOrNull() ?: return@read null
            val items =
                ReplicaRows.items(
                    db,
                    "EXISTS (SELECT 1 FROM credit_shown c WHERE c.item_id = i.id AND c.person_id = ?) " +
                        "AND i.id $BROWSED_BY ORDER BY ${ReplicaSearch.TITLE_ORDER}",
                    listOf(ReplicaRows.id(id), me),
                    profileId,
                )
            person to items
        }
    }
        .getOrNull()

    /**
     * As getItemRelated answers; null for a title the profile may not see or an unread replica, so
     * the page shows neither the collections nor the neighbors.
     */
    suspend fun related(id: String): ItemRelated? = runCatching {
        replica.read { related(id, profileId, it) }
    }
        .getOrNull()

    /** The title's editions that have files, default first; none when the replica lacks it. */
    suspend fun editions(id: String): List<Edition> = runCatching {
        replica.read { Editions.of(ReplicaRows.id(id), it) }
    }
        .getOrNull()
        .orEmpty()

    /** The libraries, as the replica holds them, by name. */
    suspend fun libraries(): List<LibraryEntry> = runCatching {
        replica.read { db ->
            db.rows("SELECT id, name, kind FROM library ORDER BY name, id") {
                    val kind = LibraryKind.entries.firstOrNull { k -> k.value == it.getText(2) }
                    kind?.let { k -> LibraryEntry(Uid.text(it.getBlob(0)), it.getText(1), k) }
                }
                .filterNotNull()
        }
    }
        .getOrNull()
        .orEmpty()

    /**
     * The tracks of [fileId], else of the item's first media file as listMediaFiles orders them,
     * largest first, for the details lines; null when there is none. The server is asked only when
     * the replica cannot be read.
     */
    suspend fun media(id: String, fileId: String? = null): MediaSummary? = runCatching {
        replica.read { db ->
            val file =
                fileId?.let(ReplicaRows::id)
                    ?: db.rows(
                            "SELECT f.id FROM item_file x " +
                                "JOIN media_file f ON f.id = x.media_file_id " +
                                "WHERE x.item_id = ? AND x.item_id $SEEN_BY " +
                                "ORDER BY f.size_bytes DESC, f.id LIMIT 1",
                            ReplicaRows.id(id),
                            ReplicaRows.id(profileId),
                        ) {
                            it.getBlob(0)
                        }
                        .firstOrNull()
            file?.let { MediaSummary.read(it, db) }
        }
    }
        .getOrElse {
            runCatching {
                if (fileId != null) MediaSummary(api.call { media.getMediaFile(fileId) })
                else
                    api.call { media.listMediaFiles(itemId = id, limit = 1) }
                        .items
                        .firstOrNull()
                        ?.let(::MediaSummary)
            }
                .getOrNull()
        }

    /**
     * How play would go on this device now, from the snapshot the player sends; null when it cannot
     * tell.
     */
    suspend fun verdict(id: String, facts: DeviceFacts): Verdict? = runCatching {
        // As a play start does: at a public address the server is home only once a check says so.
        api.endpoint.confirmHome(api, facts.path)
        val snapshot = Snapshot.snapshot(facts, api.endpoint, QualityChoice.Auto)
        api.call { playback.checkPlayability(itemId = id, capabilitySnapshot = snapshot) }.verdict
    }
        .getOrNull()

    /**
     * Everything matching the query across every library, as the server filters it for the profile;
     * null when blank or when the replica could not be read.
     */
    suspend fun search(query: String, limit: Int = SEARCH_LIMIT): SearchResult? {
        val q = query.trim().take(YouTubeModel.QUERY)
        if (q.isEmpty()) return null
        return runCatching { replica.read { search(q, limit, profileId, it) } }.getOrNull()
    }

    /**
     * Search's answer for [query] once typing pauses, handed to [show] unless a newer query
     * cancelled this one, even while its read was still out.
     */
    suspend fun searchTyped(query: String, show: (SearchResult?) -> Unit) {
        delay(SEARCH_PAUSE_MS)
        val found = search(query)
        currentCoroutineContext().ensureActive()
        show(found)
    }

    /** Marks a movie or show for [audience], whatever its rating. */
    suspend fun setAudience(item: Item, audience: Audience) = mark(item.id, audience)

    /** Drops the mark, so the rating decides again. */
    suspend fun useRating(id: String) = mark(id, null)

    private suspend fun mark(id: String, audience: Audience?) {
        attempt({ error = it }) { queue.setAudience(audience, id, profileId) }
        heard(Replica.Group.Library)
    }

    companion object {
        const val SEARCH_LIMIT = 30
        const val SEARCH_PAUSE_MS = 300L

        /**
         * People the profile browses, over `person p`; it binds the profile. As the server's
         * person.seen: an adult meets whom TMDB names, anyone those credited on what they browse.
         */
        private const val PEOPLE_SQL =
            "SELECT p.id, p.name, p.tmdb_id, p.profile_path, p.headshot_url FROM person p " +
                "CROSS JOIN metadata_setting z JOIN profile_audience a ON a.account_id = ? " +
                "WHERE (a.browse_mode = 0 AND (p.tmdb_id IS NULL OR z.use_remote) " +
                "OR EXISTS (SELECT 1 FROM credit_shown c JOIN profile_item v ON v.item_id = c.item_id " +
                "AND v.account_id = a.account_id WHERE c.person_id = p.id))"

        /**
         * Movies, shows, episodes and people as the server's search finds them for the profile's
         * browsing, each list best first, and its music and YouTube as their listings find them.
         */
        private fun search(
            query: String,
            limit: Int,
            profile: String,
            db: SQLiteConnection,
        ): SearchResult {
            val me = ReplicaRows.id(profile)
            val itemOrder = ReplicaSearch.items(query, db)
            val items =
                ReplicaRows.items(
                        db,
                        "${ReplicaRows.inIds("i.id", "?")} AND i.id $BROWSED_BY",
                        listOf(ReplicaRows.json(itemOrder), me),
                        profile,
                    )
                    .associateBy { it.id }
            val personOrder = ReplicaSearch.people(query, db)
            val people =
                db.rows(
                        "$PEOPLE_SQL AND ${ReplicaRows.inIds("p.id", "?")}",
                        me,
                        ReplicaRows.json(personOrder),
                    ) {
                        ReplicaRows.person(it.row())
                    }
                    .associateBy { it.id }
            val found = itemOrder.mapNotNull { items[it] }
            fun kind(kind: ItemKind) = found.filter { it.kind == kind }.take(limit)
            val music = MusicRows.Filter(query = query, limit = limit)
            return SearchResult(
                movies = kind(ItemKind.movie),
                shows = kind(ItemKind.show),
                episodes = kind(ItemKind.episode),
                people = personOrder.mapNotNull { people[it] }.take(limit),
                artists = MusicRows.artists(db, profile, music).first,
                albums = MusicRows.albums(db, profile, music).first,
                songs = MusicRows.songs(db, profile, music).first,
                channels =
                    YouTubeRows.channels(db, profile, best = true, query = query).take(limit),
                videos =
                    YouTubeRows.videos(
                            db,
                            profile,
                            YouTubeRows.VideoFilter(query = query, best = true, limit = limit),
                        )
                        .first,
            )
        }

        /** The movies each related collection lists at most. */
        const val RELATED_LIMIT = 10

        private val RELATED =
            listOf(FavoriteKind.movie, FavoriteKind.show, FavoriteKind.season, FavoriteKind.episode)

        private fun related(id: String, profile: String, db: SQLiteConnection): ItemRelated? {
            val kind =
                db.rows(
                        "SELECT kind FROM item WHERE id = ? " +
                            "AND kind IN (${RELATED.joinToString { it.sql }}) AND id $SEEN_BY",
                        ReplicaRows.id(id),
                        ReplicaRows.id(profile),
                    ) {
                        it.getText(0)
                    }
                    .firstOrNull()
                    .let(::replicaKind) ?: return null
            var around: Pair<String?, String?> = null to null
            var collections = emptyList<Pair<Collection, List<String>>>()
            if (kind == FavoriteKind.movie) {
                around = ReplicaRows.neighbors(db, FRANCHISE, CollectionRows.ORDER, id, profile)
                collections = collections(holding = id, profile, db)
            } else if (kind == FavoriteKind.episode) {
                around = ReplicaRows.neighbors(db, SHOW_EPISODES, EPISODE_ORDER, id, profile)
            }
            val ids = listOfNotNull(around.first, around.second) + collections.flatMap { it.second }
            val items = ReplicaRows.items(db, ids, profile).associateBy { it.id }
            return ItemRelated(
                collections =
                    collections.map { (c, movies) ->
                        RelatedCollection(c, movies.mapNotNull { items[it] })
                    },
                previous = around.first?.let { items[it] },
                next = around.second?.let { items[it] },
            )
        }

        /**
         * The collections holding the movie that the profile sees, by name, each with the ids of
         * the [RELATED_LIMIT] other movies nearest it; one with none is left out.
         */
        private fun collections(
            holding: String,
            profile: String,
            db: SQLiteConnection,
        ): List<Pair<Collection, List<String>>> =
            // As collection.seen.
            db.rows(
                    "$COLLECTION_SQL WHERE (SELECT use_remote FROM metadata_setting) " +
                        "AND (SELECT COUNT(*) FROM collection_movie n WHERE n.collection_id = c.id) >= 2 " +
                        "AND (a.browse_mode = 0 OR movie_count > 0) " +
                        "AND EXISTS (SELECT 1 FROM collection_movie x WHERE x.collection_id = c.id " +
                        "AND x.item_id = ?) ORDER BY c.name COLLATE NOCASE, c.id",
                    ReplicaRows.id(profile),
                    ReplicaRows.id(holding),
                ) {
                    it.row()
                }
                .mapNotNull { row ->
                    val collection =
                        CollectionRows.collection(row, (row["movie_count"] as Long).toInt())
                    val movies = around(holding, collection.id, profile, db)
                    if (movies.isEmpty()) null else collection to movies
                }

        /**
         * collection.Repo.Around: the collection's other movies the profile browses nearest the
         * movie, half before it and half after, a side short of its half giving the rest to the
         * other. The movie places the window even when the profile does not browse it.
         */
        private fun around(
            movie: String,
            collection: String,
            profile: String,
            db: SQLiteConnection,
        ): List<String> {
            val rows =
                db.rows(
                    "SELECT item.id, item.id IN (SELECT item_id FROM profile_item WHERE account_id = ?2) " +
                        "AS seen FROM collection_movie cm JOIN item ON item.id = cm.item_id " +
                        "WHERE cm.collection_id = ?1 ORDER BY ${CollectionRows.ORDER}",
                    ReplicaRows.id(collection),
                    ReplicaRows.id(profile),
                ) {
                    Uid.text(it.getBlob(0)) to (it.getLong(1) != 0L)
                }
            val others = mutableListOf<String>()
            var at = 0
            for ((id, seen) in rows) {
                if (id == movie) at = others.size else if (seen) others += id
            }
            val low = maxOf(minOf(at - RELATED_LIMIT / 2, others.size - RELATED_LIMIT), 0)
            return others.subList(low, minOf(low + RELATED_LIMIT, others.size))
        }

        private fun catalogIn(profile: String, db: SQLiteConnection): Catalog {
            val browsed = "i.id $BROWSED_BY"
            val me = ReplicaRows.id(profile)
            return Catalog(
                ReplicaRows.items(db, browsed, listOf(me), profile),
                watch(profile, db),
                ReplicaRows.items(
                    db,
                    "i.id IN (SELECT item_id FROM kids_item) AND NOT $browsed AND i.id $SEEN_BY",
                    listOf(me, me),
                    profile,
                ),
            )
        }

        /**
         * The profile's watch states of what it browses, as listWatchStates answers them, of [ids]
         * alone unless null.
         */
        private fun watch(
            profile: String,
            db: SQLiteConnection,
            ids: Set<String>? = null,
        ): List<WatchState> {
            val me = ReplicaRows.id(profile)
            val only = ids?.let { " AND ${ReplicaRows.inIds("item_id", "?")}" }.orEmpty()
            return db.rows(
                "SELECT * FROM watch_state WHERE account_id = ? AND item_id $BROWSED_BY$only",
                me,
                me,
                *listOfNotNull(ids?.let { ReplicaRows.json(it.toList()) }).toTypedArray(),
            ) {
                ReplicaRows.watchState(it.row())
            }
        }
    }
}

data class LibraryEntry(val id: String, val name: String, val kind: LibraryKind)
