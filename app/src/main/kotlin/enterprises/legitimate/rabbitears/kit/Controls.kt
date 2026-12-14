package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.Audience
import enterprises.legitimate.rabbitears.api.models.FavoriteKind
import enterprises.legitimate.rabbitears.api.models.Item
import enterprises.legitimate.rabbitears.api.models.ItemKind
import enterprises.legitimate.rabbitears.api.models.PlaylistKind

/** What a page, tile or row stands for, as its controls and menus see it. */
enum class Subject(val favoriteKind: FavoriteKind?) {
    Movie(FavoriteKind.movie),
    Episode(FavoriteKind.episode),
    Video(FavoriteKind.video),
    Song(FavoriteKind.song),
    Show(FavoriteKind.show),
    Season(FavoriteKind.season),
    Artist(FavoriteKind.artist),
    Album(FavoriteKind.album),
    Collection(FavoriteKind.collection),
    Channel(FavoriteKind.channel),

    /** A movies, tv or YouTube playlist, whose items are watched. */
    VideoPlaylist(FavoriteKind.playlist),
    MusicPlaylist(FavoriteKind.playlist);

    /** Whether it stands for several items, as a show or a playlist. */
    val isContainer: Boolean
        get() = this !in ITEMS

    /** Whether it is watched, as video is: not music. */
    val isWatchable: Boolean
        get() = this !in MUSIC

    /** Whether it is something a Watch together plays. */
    val together: Boolean
        get() = this !in MUSIC

    /** Whether For sets who it is for: a movie or show, its parts, a channel and its videos. */
    val hasAudience: Boolean
        get() = this in AUDIENCE

    /** Whether it keeps a place per profile, as a playlist or a collection does. */
    val keepsProgress: Boolean
        get() = this == Collection || this == VideoPlaylist

    companion object {
        private val ITEMS = setOf(Movie, Episode, Video, Song)
        private val MUSIC = setOf(Song, Artist, Album, MusicPlaylist)
        private val AUDIENCE = setOf(Movie, Show, Season, Episode, Video, Channel)

        /** Null for a kind this app does not know, which has no page controls. */
        fun of(kind: ItemKind): Subject? =
            when (kind) {
                ItemKind.movie -> Movie
                ItemKind.show -> Show
                ItemKind.season -> Season
                ItemKind.episode -> Episode
                ItemKind.unknown_default_open_api -> null
            }

        fun ofPlaylist(kind: PlaylistKind) =
            if (kind == PlaylistKind.music) MusicPlaylist else VideoPlaylist
    }
}

/** The buttons of a page's control row, in order. */
enum class Control {
    Play,
    Shuffle,
    Watched,
    Favorite,
    More,
}

/**
 * The controls of [subject]'s page: Play, then for a container Shuffle, Watched unless it is music,
 * Favorite and More.
 */
fun controls(subject: Subject): List<Control> = buildList {
    add(Control.Play)
    if (subject.isContainer) add(Control.Shuffle)
    if (subject.isWatchable) add(Control.Watched)
    add(Control.Favorite)
    add(Control.More)
}

/**
 * [controls] in rows: on a phone Play has a row of its own, as does everything else after it; on a
 * tablet they sit on one.
 */
fun controlRows(controls: List<Control>, phone: Boolean): List<List<Control>> =
    if (phone && controls.size > 1 && controls.first() == Control.Play)
        listOf(controls.take(1), controls.drop(1))
    else listOf(controls)

/** The Play button's label, only ever Play or Resume. */
fun playLabel(resuming: Boolean) = if (resuming) "Resume" else "Play"

/** `S4 E7 · The One-Eyed Man`: what a show's or season's Play plays. */
fun episodeSpan(episode: Item) = Format.episodeLine(episode)

/** `4 of 27 · Captain Marvel`: what a playlist's or collection's Play plays; [index] from 0. */
fun rowSpan(index: Int, count: Int, title: String) = "${index + 1} of $count · $title"

/** `4 of 27 in MCU Chronological`: where Home puts a container's place. */
fun placeIn(index: Int, count: Int, name: String) = "${index + 1} of $count in $name"

/** What the For group offers a [subject]: its marks, with By rating clearing the mark. */
class ForOption(val label: String, val audience: Audience?, val checked: Boolean)

/**
 * The options of For for a movie, show, season or episode ([mark] its show's or its own, null when
 * unmarked), or for a channel or a video ([mark] its channel's; unmarked, a channel is adults).
 */
fun forOptions(subject: Subject, mark: Audience?): List<ForOption> {
    val channel = channelOf(subject)
    val current = mark ?: Audience.adults.takeIf { channel }
    val marks =
        Audience.entries
            .filter { it != Audience.unknown_default_open_api }
            .map { ForOption(it.value.replaceFirstChar(Char::uppercase), it, it == current) }
    return if (channel) marks else marks + ForOption("By rating", null, mark == null)
}

private fun channelOf(subject: Subject) = subject == Subject.Channel || subject == Subject.Video

/** Each More entry, by what it does. */
enum class MenuId(val label: String) {
    StartOver("Start over"),
    SkipToNext("Skip to next"),
    ClearProgress("Clear progress"),
    Dismiss("Dismiss"),
    WatchTogether("Watch Together"),
    Download("Download"),
    GoToShow("Go to show"),
    GoToSeason("Go to season"),
    GoToArtist("Go to artist"),
    GoToAlbum("Go to album"),
    GoToChannel("Go to channel"),
    AddToPlaylist("Add to playlist…"),
    AddToStation("Add to station…"),
    Share("Share"),
    EditRules("Edit rules…"),
    EditOrder("Edit order"),
    Rename("Rename"),
    SetImage("Set image"),
    RemoveImage("Remove image"),
    Delete("Delete"),
}

/** A Go to entry: [id] opens [target], and is left out on the page of [target] itself. */
class GoTo(val id: MenuId, val target: String)

/** What a More menu may offer in the situation it opens in. */
class MenuContext(
    val adult: Boolean,
    val downloads: Boolean = false,
    /** An item: it has a resume position; a container: nothing. */
    val inProgress: Boolean = false,
    /** A playlist or collection: the profile has a place in it. */
    val hasProgress: Boolean = false,
    /** Watch together has something to play. */
    val together: Boolean = false,
    val goTo: List<GoTo> = emptyList(),
    /** The page the menu opens on, whose own Go to is left out. */
    val page: String? = null,
    /** The owner actions a playlist's menu ends with, before For. */
    val owner: List<MenuId> = emptyList(),
    /** A television offers no Download and no owner actions. */
    val tv: Boolean = false,
)

/** A row of a More menu. */
sealed interface MenuEntry {
    class Action(val id: MenuId) : MenuEntry {
        val label: String
            get() = id.label
    }

    /** A heading with the people icon, over [options] indented beneath it. */
    class For(val options: List<ForOption>) : MenuEntry
}

/**
 * The More menu of [subject]: sections for a divider each, with none empty.
 * 1. A playlist's or collection's place: Start over, Skip to next, Clear progress, while it has
 *    one.
 * 2. Start over and Dismiss while an item is in progress, Watch together, Download.
 * 3. Go to entries, Add to playlist and Add to station.
 * 4. A playlist's owner actions.
 * 5. For, for an adult, of a [subject] that has one.
 */
fun moreMenu(
    subject: Subject,
    context: MenuContext,
    mark: Audience? = null,
): List<List<MenuEntry>> {
    fun actions(vararg ids: MenuId?) = ids.filterNotNull().map(MenuEntry::Action)
    val adult = context.adult
    val place =
        if (subject.keepsProgress && context.hasProgress)
            actions(MenuId.StartOver, MenuId.SkipToNext, MenuId.ClearProgress)
        else emptyList()
    val item = !subject.isContainer && subject != Subject.Song
    val own =
        actions(
            MenuId.StartOver.takeIf { item && context.inProgress },
            MenuId.Dismiss.takeIf { item && context.inProgress },
            MenuId.WatchTogether.takeIf { subject.together && context.together },
            MenuId.Download.takeIf { context.downloads && !context.tv },
        )
    val filing =
        context.goTo.filter { it.target != context.page }.map { MenuEntry.Action(it.id) } +
            actions(
                MenuId.AddToPlaylist.takeIf { adult },
                MenuId.AddToStation.takeIf { adult },
            )
    val owner = context.owner.takeIf { !context.tv }.orEmpty().map(MenuEntry::Action)
    val audience =
        if (adult && subject.hasAudience) listOf(MenuEntry.For(forOptions(subject, mark)))
        else emptyList()
    return listOf(place, own, filing, owner, audience).filter { it.isNotEmpty() }
}

/**
 * The top of a tile's or row's long-press menu: Play or Resume, Mark watched or unwatched, and
 * Favorite or Unfavorite, as their own section ahead of [moreMenu].
 */
enum class HoldId(val label: String) {
    Select("Select"),
    Play("Play"),
    Resume("Resume"),
    MarkWatched("Mark as watched"),
    MarkUnwatched("Mark as unwatched"),
    Favorite("Favorite"),
    Unfavorite("Unfavorite"),
}

/** The long-press section of [subject]; [watched] and [starred] pick each toggle's side. */
fun holdSection(
    subject: Subject,
    resuming: Boolean,
    watched: Boolean,
    starred: Boolean,
    selectable: Boolean,
): List<HoldId> =
    listOfNotNull(
        HoldId.Select.takeIf { selectable },
        if (resuming) HoldId.Resume else HoldId.Play,
        (if (watched) HoldId.MarkUnwatched else HoldId.MarkWatched).takeIf { subject.isWatchable },
        if (starred) HoldId.Unfavorite else HoldId.Favorite,
    )
