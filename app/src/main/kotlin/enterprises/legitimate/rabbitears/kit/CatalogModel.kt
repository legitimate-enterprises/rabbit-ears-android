package enterprises.legitimate.rabbitears.kit

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.sqlite.SQLiteConnection
import enterprises.legitimate.rabbitears.api.models.Item
import enterprises.legitimate.rabbitears.api.models.ItemCredits
import enterprises.legitimate.rabbitears.api.models.ItemKind
import enterprises.legitimate.rabbitears.api.models.ItemRelated
import enterprises.legitimate.rabbitears.api.models.KidsContentBatchInput
import enterprises.legitimate.rabbitears.api.models.KidsContentInput
import enterprises.legitimate.rabbitears.api.models.Person
import enterprises.legitimate.rabbitears.api.models.SearchResult
import enterprises.legitimate.rabbitears.api.models.Verdict
import enterprises.legitimate.rabbitears.api.models.WatchState
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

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
     * Reads every movie, show, season and episode the profile browses, as the replica's views
     * decide, and under Hide kids' content the kids' titles apart, for the Kids pill alone. Before
     * the replica's first snapshot nothing is loaded. shortcut: the whole catalog is held in
     * memory; read each screen's rows from the replica once libraries reach tens of thousands of
     * episodes.
     */
    suspend fun load() {
        val mine = ++loads
        try {
            val next = replica.read { catalogIn(profileId, it) }
            if (mine != loads) return
            catalog = next
            error = null
        } catch (e: Replica.Failure.Empty) {
            return
        } catch (e: Exception) {
            if (mine != loads) return
            error = AppError.from(e).message
        }
        loaded = true
    }

    /** [load], for a pull to refresh. */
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
        try {
            for (target in targets) queue.putWatchState(
                watched,
                item = target.id,
                profileId = profileId,
            )
        } catch (e: Exception) {
            error = AppError.from(e, AppError.SignedOut).message
        }
        heard(Replica.Group.Watched)
    }

    /** Takes a movie or episode out of progress, keeping whether it was watched. */
    suspend fun dismiss(item: Item) {
        try {
            queue.dismissWatchState(item.id, profileId)
            error = null
        } catch (e: Exception) {
            error = AppError.from(e, AppError.SignedOut).message
        }
        heard(Replica.Group.Watched)
    }

    /** Marks a selection; a show or season marks each episode. */
    suspend fun setWatched(watched: Boolean, items: List<Item>) {
        try {
            queue.putWatchStates(watched, items.map { it.id }, profileId, replica)
            error = null
        } catch (e: Exception) {
            error = AppError.from(e, AppError.SignedOut).message
        }
        heard(Replica.Group.Watched)
    }

    suspend fun setKidsContent(items: List<Item>, on: Boolean) {
        try {
            api.call { this.items.setKidsContents(KidsContentBatchInput(items.map { it.id }, on)) }
            catalog =
                items.fold(catalog) { c, it ->
                    c.with(it.copy(kidsContent = on, kidsContentOverride = on))
                }
            error = null
        } catch (e: Exception) {
            error = AppError.from(e, AppError.SignedOut).message
        }
    }

    /**
     * Takes the replica's watch state of a title after play, which holds the server's once caught
     * up, since the server decides when a position counts as watched.
     */
    suspend fun refreshWatchState(id: String) {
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

    /**
     * Takes what a commit to the replica changed: the watch states, or everything when the library
     * or the profiles changed.
     */
    suspend fun heard(group: Replica.Group) {
        when (group) {
            Replica.Group.Library,
            Replica.Group.Household -> load()
            Replica.Group.Watched -> {
                val fresh =
                    runCatching { replica.read { watch(profileId, it) } }.getOrNull() ?: return
                catalog = catalog.watching(fresh)
            }
            Replica.Group.Playlists,
            Replica.Group.Stations,
            Replica.Group.Favorites -> {}
        }
    }

    suspend fun credits(id: String): ItemCredits? = runCatching {
        api.call { people.getItemCredits(id) }
    }
        .getOrNull()

    /** The person and every movie and show crediting them; null when either read fails. */
    suspend fun person(id: String): Pair<Person, List<Item>>? = runCatching {
        coroutineScope {
            val person = async { api.call { people.getPerson(id) } }
            val titles = pages { offset ->
                api.call { items.listItems(personId = id, limit = PAGE, offset = offset ?: 0) }
                    .let { it.items to it.nextOffset }
            }
            person.await() to titles
        }
    }
        .getOrNull()

    /** A title's related movies and its neighbors in play order; null when the read fails. */
    suspend fun related(id: String): ItemRelated? = runCatching {
        api.call { items.getItemRelated(id) }
    }
        .getOrNull()

    /**
     * The tracks of [fileId], else of the item's first media file, for the details lines; null when
     * there is none.
     */
    suspend fun media(id: String, fileId: String? = null): MediaSummary? = runCatching {
        if (fileId != null) MediaSummary(api.call { media.getMediaFile(fileId) })
        else
            api.call { media.listMediaFiles(id, limit = 1) }
                .items
                .firstOrNull()
                ?.let(::MediaSummary)
    }
        .getOrNull()

    /**
     * How play would go on this device now, from the snapshot the player sends; null when it cannot
     * tell.
     */
    suspend fun verdict(id: String, facts: DeviceFacts): Verdict? = runCatching {
        val snapshot = Snapshot.snapshot(facts, api.endpoint, QualityChoice.Auto)
        api.call { playback.checkPlayability(id, snapshot) }.verdict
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

    /** Overrides whether a movie or show is kids' content. */
    suspend fun setKidsContent(item: Item, on: Boolean) {
        try {
            catalog = catalog.with(api.call { items.setKidsContent(item.id, KidsContentInput(on)) })
        } catch (e: Exception) {
            error = AppError.from(e, AppError.SignedOut).message
        }
    }

    /** Drops the override, so the rating decides again. */
    suspend fun useRating(id: String) {
        try {
            api.call { items.clearKidsContent(id) }
            catalog = catalog.with(api.call { items.getItem(id) })
        } catch (e: Exception) {
            error = AppError.from(e, AppError.SignedOut).message
        }
    }

    companion object {
        const val PAGE = 200
        const val SEARCH_LIMIT = 30
        private const val SEARCH_PAUSE_MS = 300L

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
                        "i.id IN (SELECT unhex(value, '-') FROM json_each(?)) AND i.id $BROWSED_BY",
                        listOf(ReplicaRows.json(itemOrder), me),
                        profile,
                    )
                    .associateBy { it.id }
            val personOrder = ReplicaSearch.people(query, db)
            val people =
                db.rows(
                        "$PEOPLE_SQL AND p.id IN (SELECT unhex(value, '-') FROM json_each(?))",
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
                    YouTubeRows.channels(db, profile, sort = "best", query = query).take(limit),
                videos =
                    YouTubeRows.videos(
                            db,
                            profile,
                            YouTubeRows.VideoFilter(query = query, sort = "best", limit = limit),
                        )
                        .first,
            )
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

        /** The profile's watch states of what it browses, as listWatchStates answers them. */
        private fun watch(profile: String, db: SQLiteConnection): List<WatchState> {
            val me = ReplicaRows.id(profile)
            return db.rows(
                "SELECT * FROM watch_state WHERE account_id = ? AND item_id $BROWSED_BY",
                me,
                me,
            ) {
                ReplicaRows.watchState(it.row())
            }
        }
    }
}
