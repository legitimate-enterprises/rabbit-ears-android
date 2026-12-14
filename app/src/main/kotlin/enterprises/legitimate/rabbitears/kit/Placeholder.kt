package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.ItemKind

/** What a tile shows over its color while its image loads, and for good when it has none. */
enum class PlaceholderKind {
    Movie,
    Show,
    Album,
    Artist,
    Song,
    Channel,
    Video,
    Playlist,
    Station,
    Collection,
    Person,
}

/** The placeholder of an item of this kind; a season and an episode show their show's. */
fun placeholderKind(itemKind: ItemKind): PlaceholderKind =
    when (itemKind) {
        ItemKind.movie,
        ItemKind.unknown_default_open_api -> PlaceholderKind.Movie
        ItemKind.show,
        ItemKind.season,
        ItemKind.episode -> PlaceholderKind.Show
    }
