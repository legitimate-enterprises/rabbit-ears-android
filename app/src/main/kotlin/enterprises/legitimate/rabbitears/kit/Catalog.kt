package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.Audience
import enterprises.legitimate.rabbitears.api.models.Genre
import enterprises.legitimate.rabbitears.api.models.Item
import enterprises.legitimate.rabbitears.api.models.ItemKind
import enterprises.legitimate.rabbitears.api.models.ItemRelated
import enterprises.legitimate.rabbitears.api.models.RelatedCollection
import enterprises.legitimate.rabbitears.api.models.WatchState
import java.time.OffsetDateTime

/** The toggles a list's filters may hold; each list offers its own of them. */
enum class ListFilter(val label: String) {
    Unwatched("Unwatched"),
    InProgress("In progress"),
    Favorites("Favorites"),
}

/**
 * A list's filters, which all hold at once; none is the default. [pick] is the one genre or channel
 * id the list is narrowed to, [audience] the one audience a movie or show is shown for.
 */
data class Filters(
    val on: Set<ListFilter> = emptySet(),
    val pick: String? = null,
    val audience: Audience? = null,
) {
    fun flip(filter: ListFilter) = copy(on = if (filter in on) on - filter else on + filter)

    /** How many are on, as the Filter button's badge counts them. */
    val count: Int
        get() = on.size + listOfNotNull(pick, audience).size
}

/** A sort stored by [name]; [default] when none is stored or it no longer exists. */
inline fun <reified E : Enum<E>> enumNamed(name: String?, default: E): E =
    enumValues<E>().firstOrNull { it.name == name } ?: default

/** What Play starts: a title, where in it, and the edition a resume keeps. */
data class Start(val itemId: String, val positionMs: Long, val editionId: String? = null)

enum class GridSort(val label: String) {
    RecentlyAdded("Recently added"),
    Title("Title"),
    Year("Released"),
    LastWatched("Last watched"),
}

/**
 * A profile's whole catalog and watch state, with every derived list the screens show. The server
 * applied the profile's ceilings before any of it arrived. [kids] are the kids' titles an adult who
 * hides them asked for with the For pick's Kids: found by id and shown under that pick alone, so no
 * other list or count holds them.
 */
class Catalog(
    items: List<Item> = emptyList(),
    watch: List<WatchState> = emptyList(),
    kids: List<Item> = emptyList(),
) {
    private val items = items.associateBy { it.id }
    private val kids = kids.associateBy { it.id }
    private val watch = watch.associateBy { it.itemId }.toMutableMap()
    private val childIds: Map<String, List<String>> =
        (this.items.values + this.kids.values)
            .filter { it.parentId != null }
            .distinctBy { it.id }
            .groupBy { it.parentId!! }
            .mapValues { (_, children) -> children.sortedWith(numberOrder).map { it.id } }

    private fun copy(
        items: Collection<Item> = this.items.values,
        watch: Collection<WatchState> = this.watch.values,
        kids: Collection<Item> = this.kids.values,
    ) = Catalog(items.toList(), watch.toList(), kids.toList())

    val isEmpty: Boolean
        get() = items.isEmpty()

    /** A copy with one item's watch state replaced, so Compose sees a new value. */
    fun with(state: WatchState): Catalog = copy(watch = watch.values + state)

    fun without(id: String): Catalog = copy(watch = (watch - id).values)

    fun with(states: List<WatchState>): Catalog =
        copy(watch = (watch + states.associateBy { it.itemId }).values)

    fun watching(states: List<WatchState>): Catalog = copy(watch = states)

    /** A copy whose watch states of [ids] are [states], an id with none in them dropped. */
    fun watching(ids: Set<String>, states: List<WatchState>): Catalog =
        copy(watch = (watch - ids + states.associateBy { it.itemId }).values)

    fun with(item: Item): Catalog = copy(items = items.values.filter { it.id != item.id } + item)

    /** A copy whose kids' titles of [kinds] are [found], those of other kinds kept. */
    fun holding(kinds: Collection<ItemKind>, found: List<Item>): Catalog =
        copy(kids = kids.values.filter { it.kind !in kinds } + found)

    fun item(id: String): Item? = items[id] ?: kids[id]

    /** [item] as the catalog now holds it, else as given. */
    fun current(item: Item): Item = item(item.id) ?: item

    fun watchState(id: String): WatchState? = watch[id]

    fun children(id: String): List<Item> = childIds[id].orEmpty().mapNotNull { item(it) }

    fun parent(item: Item): Item? = item.parentId?.let { item(it) }

    fun show(item: Item): Item? =
        generateSequence(item) { parent(it) }.firstOrNull { it.kind == ItemKind.show }

    /** The movie or show whose audience [item]'s For sets: a season's or episode's show. */
    fun audienceOwner(item: Item): Item? = if (item.kind == ItemKind.movie) item else show(item)

    /** Every episode under a show or season, in viewing order with specials last. */
    fun episodes(id: String): List<Item> {
        val item = item(id) ?: return emptyList()
        return when (item.kind) {
            ItemKind.episode -> listOf(item)
            ItemKind.movie -> emptyList()
            else ->
                children(id).flatMap {
                    if (it.kind == ItemKind.episode) listOf(it) else episodes(it.id)
                }
        }
    }

    fun isWatched(id: String) = watch[id]?.watched == true

    /** A movie or episode by its own state, a show or season by its episodes'. */
    fun status(item: Item): WatchStatus {
        val titles =
            if (item.kind == ItemKind.movie || item.kind == ItemKind.episode) listOf(item)
            else episodes(item.id)
        return watchStatus(
            titles.size,
            titles.count { isWatched(it.id) },
            titles.count { !isWatched(it.id) && isInProgress(it.id) },
        )
    }

    fun isInProgress(id: String) = watch[id]?.let { it.positionMs > 0 } == true

    fun unwatchedCount(id: String): Int {
        val item = item(id) ?: return 0
        if (item.kind == ItemKind.movie || item.kind == ItemKind.episode)
            return if (isWatched(id)) 0 else 1
        return episodes(id).count { !isWatched(it.id) }
    }

    fun durationMs(id: String): Long? = item(id)?.metadata?.runtimeMinutes?.let { it * 60_000L }

    fun progress(id: String): Double? {
        if (!isInProgress(id)) return null
        val duration = durationMs(id)?.takeIf { it > 0 } ?: return null
        return minOf(1.0, watch[id]!!.positionMs.toDouble() / duration)
    }

    fun remainingMs(id: String): Long? {
        if (!isInProgress(id)) return null
        val duration = durationMs(id) ?: return null
        return maxOf(0, duration - watch[id]!!.positionMs)
    }

    /** The episode Play or Resume starts for a show or season. */
    fun resumeTarget(id: String): Item? {
        val all = episodes(id)
        val episodes = all.filter { it.seasonNumber != 0 }.ifEmpty { all }
        latestPlayed(episodes.filter { isInProgress(it.id) })?.let {
            return it
        }
        latestPlayed(episodes.filter { isWatched(it.id) })?.let { latest ->
            episodes
                .drop(episodes.indexOf(latest) + 1)
                .firstOrNull { !isWatched(it.id) }
                ?.let {
                    return it
                }
        }
        return episodes.firstOrNull { !isWatched(it.id) } ?: episodes.firstOrNull()
    }

    /** [resumeTarget] as the show or season page's button names it. */
    fun playTarget(id: String): PlayTarget? =
        resumeTarget(id)?.let { PlayTarget(it, isInProgress(it.id)) }

    /** A season's year: its own, else its first episode's. */
    fun seasonYear(season: Item): Int? =
        year(season) ?: children(season.id).firstNotNullOfOrNull { year(it) }

    /**
     * What Play or Resume starts for [item]: a movie or episode itself, a show or season its
     * [resumeTarget]; null for a show without episodes.
     */
    fun start(item: Item): Start? {
        val target =
            if (item.kind == ItemKind.movie || item.kind == ItemKind.episode) item
            else resumeTarget(item.id) ?: return null
        val watch = watchState(target.id)?.takeIf { isInProgress(target.id) }
        return Start(target.id, watch?.positionMs ?: 0, watch?.editionId)
    }

    /**
     * The watched fraction a tile of [item] shows: its own for a movie or episode, null otherwise
     * (a show or season is a container and never shows one).
     */
    fun resumeProgress(item: Item): Double? =
        if (item.kind == ItemKind.movie || item.kind == ItemKind.episode) progress(item.id)
        else null

    /** [filters]' pick is a genre id, and its audience keeps the titles shown for it. */
    fun grid(
        kind: ItemKind,
        filters: Filters = Filters(),
        sort: GridSort = GridSort.RecentlyAdded,
        /** The profile's favorites, which [ListFilter.Favorites] keeps: those starred directly. */
        favorites: Set<String> = emptySet(),
        /** When set, keeps only the titles in it: [OfflineLibrary.playableIds]. */
        downloaded: Set<String>? = null,
        reversed: Boolean = false,
    ): List<Item> {
        val on = filters.on
        val genre = filters.pick
        val audience = filters.audience
        return (if (audience == Audience.kids) items.values + kids.values else items.values)
            .distinctBy { it.id }
            .filter { it.kind == kind }
            .filter { downloaded == null || it.id in downloaded }
            .filter { audience == null || it.shownAudience == audience }
            .filter { item -> genre == null || item.genres.orEmpty().any { it.id == genre } }
            .filter { ListFilter.Unwatched !in on || unwatchedCount(it.id) > 0 }
            .filter { ListFilter.InProgress !in on || isInProgress(it.id) || showStarted(it) }
            .filter { ListFilter.Favorites !in on || it.id in favorites }
            .sortedWith(
                ReplicaRows.ordered(
                    when (sort) {
                        GridSort.RecentlyAdded -> compareByDescending { it.addedAt }
                        GridSort.Title -> compareBy(String.CASE_INSENSITIVE_ORDER) { sortTitle(it) }
                        GridSort.Year -> compareByDescending { year(it) ?: 0 }
                        GridSort.LastWatched -> compareByDescending { lastWatched(it) ?: EPOCH }
                    },
                    reversed,
                ) {
                    when (sort) {
                        GridSort.Year -> year(it) == null
                        GridSort.LastWatched -> lastWatched(it) == null
                        else -> false
                    }
                },
            )
    }

    /** When a movie last played, or a show's latest episode. */
    private fun lastWatched(item: Item): OffsetDateTime? =
        (if (item.kind == ItemKind.show) episodes(item.id) else listOf(item))
            .mapNotNull { watch[it.id]?.lastPlayedAt }
            .maxOrNull()

    fun genres(kind: ItemKind): List<Genre> =
        items.values
            .filter { it.kind == kind }
            .flatMap { it.genres.orEmpty() }
            .distinctBy { it.id }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })

    /**
     * The [Subline] of a tile or row; an episode [inContext], on its own show's or season's page,
     * reads with its air date, elsewhere with its show's name.
     */
    fun caption(item: Item, inContext: Boolean = false): String {
        val minutes = item.metadata?.runtimeMinutes
        return when (item.kind) {
            ItemKind.movie -> Subline.movie(minutes, year(item))
            ItemKind.show -> Subline.show(minutes, seasons(item.id).size)
            ItemKind.season -> {
                val episodes = children(item.id).filter { it.kind == ItemKind.episode }
                Subline.season(minutes, episodes.size, seasonYear(item))
            }
            ItemKind.episode ->
                if (inContext) Subline.episodeIn(minutes, item.metadata?.releaseDate)
                else Subline.episodeOut(minutes, show(item)?.let(::title))
            ItemKind.unknown_default_open_api -> ""
        }
    }

    /** `Season 2`, or the title of the specials. */
    fun seasonName(season: Item): String =
        if (season.seasonNumber == 0) title(season) else "Season ${season.seasonNumber ?: 0}"

    /** The details page's title: `Dune (2024)`, `Season 2 (2022)`, `3. Hello`. */
    fun detailTitle(item: Item): String =
        when (item.kind) {
            ItemKind.season ->
                seasonName(item).let { name -> seasonYear(item)?.let { "$name ($it)" } ?: name }
            ItemKind.episode -> Format.numberedEpisode(item)
            else -> year(item)?.let { "${title(item)} ($it)" } ?: title(item)
        }

    /** The rating a details page badges: a season's and an episode's are their show's. */
    fun rating(item: Item): String? =
        (if (item.kind == ItemKind.season || item.kind == ItemKind.episode) show(item) else item)
            ?.metadata
            ?.contentRating
            ?.takeIf { it.isNotBlank() }

    /** The details header's first line: runtime, then what the kind adds. */
    fun facts(item: Item): String {
        val minutes = item.metadata?.runtimeMinutes
        val genres = item.genres.orEmpty().joinToString(", ") { it.name }
        return when (item.kind) {
            ItemKind.movie -> Subline.join(Subline.duration(minutes), genres)
            ItemKind.show -> Subline.join(Subline.show(minutes, seasons(item.id).size), genres)
            ItemKind.season ->
                Subline.season(
                    minutes,
                    children(item.id).count { it.kind == ItemKind.episode },
                    null,
                )
            ItemKind.episode -> Subline.episodeIn(minutes, item.metadata?.releaseDate)
            ItemKind.unknown_default_open_api -> ""
        }
    }

    /** The name a tile shows: the show's for an episode. */
    fun heading(item: Item): String =
        title(if (item.kind == ItemKind.episode) show(item) ?: item else item)

    /** `1h 12m left`, or `S3 E2 · 18m left` for an episode; [named] adds the episode's title. */
    fun leftCaption(item: Item, named: Boolean = false): String =
        listOfNotNull(
                if (item.kind != ItemKind.episode) null
                else if (named) Format.episodeLine(item) else Format.episodeCode(item),
                remainingMs(item.id)?.let(Format::remaining),
            )
            .joinToString(" · ")

    /** What a screen reader says of a tile that plays at once: `Play Severance, S4 E1`. */
    fun playLabel(item: Item): String =
        "Play ${heading(item)}" +
            if (item.kind == ItemKind.episode) ", ${Format.episodeCode(item)}" else ""

    /** A show's seasons without specials. */
    fun seasons(showId: String): List<Item> =
        children(showId).filter { it.kind == ItemKind.season && it.seasonNumber != 0 }

    private fun showStarted(item: Item): Boolean {
        if (item.kind != ItemKind.show) return false
        val episodes = episodes(item.id)
        return episodes.any { isInProgress(it.id) } ||
            (episodes.any { isWatched(it.id) } && episodes.any { !isWatched(it.id) })
    }

    private fun latestPlayed(items: List<Item>): Item? =
        items.filter { watch[it.id] != null }.maxByOrNull { watch[it.id]?.lastPlayedAt ?: EPOCH }

    companion object {
        private val EPOCH: OffsetDateTime = OffsetDateTime.parse("1970-01-01T00:00:00Z")

        fun title(item: Item): String = item.metadata?.title ?: item.parsedTitle

        /**
         * What a movie or show sorts by: the server's sort title, else the title shown. Articles
         * are the server's to drop, never this client's.
         */
        fun sortTitle(item: Item): String = item.sortTitle ?: title(item)

        fun year(item: Item): Int? = item.parsedYear ?: item.metadata?.releaseDate?.year

        /** A movie's collection rows, in the server's order, each holding at least one film. */
        fun related(answer: ItemRelated?): List<RelatedCollection> =
            answer?.collections.orEmpty().filter { it.items.isNotEmpty() }

        /** Seasons and episodes by number with specials (season 0) last, then title. */
        private val numberOrder: Comparator<Item> =
            compareBy<Item>(
                    {
                        if (it.kind == ItemKind.season && it.seasonNumber == 0) Int.MAX_VALUE
                        else it.seasonNumber ?: 0
                    },
                    { if (it.kind == ItemKind.episode) it.episodeNumber ?: 0 else 0 },
                )
                .thenBy { title(it) }
    }
}

/** A details page's bottom sections, next first, one title each; none for a side with no title. */
fun <T> neighborSections(kind: String, previous: T?, next: T?): List<Pair<String, T>> =
    listOfNotNull(next?.let { "Next $kind" to it }, previous?.let { "Previous $kind" to it })
