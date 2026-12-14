package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.Audience
import enterprises.legitimate.rabbitears.api.models.FavoriteKind
import enterprises.legitimate.rabbitears.api.models.ItemKind
import enterprises.legitimate.rabbitears.api.models.PlaylistKind
import enterprises.legitimate.rabbitears.kit.Control.Favorite
import enterprises.legitimate.rabbitears.kit.Control.More
import enterprises.legitimate.rabbitears.kit.Control.Play
import enterprises.legitimate.rabbitears.kit.Control.Shuffle
import enterprises.legitimate.rabbitears.kit.Control.Watched
import enterprises.legitimate.rabbitears.kit.MenuId.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ControlsTest {
    private fun ids(menu: List<List<MenuEntry>>) = menu.map { section ->
        section.map {
            when (it) {
                is MenuEntry.Action -> it.id.name
                is MenuEntry.For -> "For"
            }
        }
    }

    private fun menu(
        subject: Subject,
        context: MenuContext,
        mark: Audience? = null,
    ) = ids(moreMenu(subject, context, mark))

    @Test
    fun anItemPageHasPlayWatchedFavoriteAndMoreAndNoShuffle() {
        listOf(Subject.Movie, Subject.Episode, Subject.Video).forEach {
            assertEquals(listOf(Play, Watched, Favorite, More), controls(it))
        }
    }

    @Test
    fun aVideoContainerAddsAShuffleIconAfterPlayAndKeepsWatched() {
        listOf(
                Subject.Show,
                Subject.Season,
                Subject.Channel,
                Subject.Collection,
                Subject.VideoPlaylist,
            )
            .forEach { assertEquals(listOf(Play, Shuffle, Watched, Favorite, More), controls(it)) }
    }

    @Test
    fun aMusicContainerHasNoWatched() {
        listOf(Subject.Artist, Subject.Album, Subject.MusicPlaylist).forEach {
            assertEquals(listOf(Play, Shuffle, Favorite, More), controls(it))
        }
    }

    @Test
    fun aPhoneGivesPlayARowAndEverythingAfterItTheNextAndATabletOneRow() {
        val all = controls(Subject.Show)
        assertEquals(
            listOf(listOf(Play), listOf(Shuffle, Watched, Favorite, More)),
            controlRows(all, true),
        )
        assertEquals(listOf(all), controlRows(all, false))
        assertEquals(
            listOf(listOf(Play), listOf(Watched, Favorite, More)),
            controlRows(controls(Subject.Movie), true),
        )
        assertEquals(listOf(listOf(Play)), controlRows(listOf(Play), true))
        assertEquals(
            "with no Play, the icons stay on one row",
            listOf(listOf(Watched, Favorite, More)),
            controlRows(listOf(Watched, Favorite, More), true),
        )
    }

    @Test
    fun theLabelIsOnlyPlayOrResume() {
        assertEquals("Play", playLabel(false))
        assertEquals("Resume", playLabel(true))
    }

    @Test
    fun spansNameTheRowAPlayPlays() {
        assertEquals("4 of 27 · Captain Marvel", rowSpan(3, 27, "Captain Marvel"))
        assertEquals("4 of 27 in MCU Chronological", placeIn(3, 27, "MCU Chronological"))
    }

    @Test
    fun aMovieInProgressStartsOverDismissesAndTogethersThenFilesThenIsFor() {
        assertEquals(
            listOf(
                listOf("StartOver", "Dismiss", "WatchTogether", "Download"),
                listOf("AddToPlaylist", "AddToStation"),
                listOf("For"),
            ),
            menu(
                Subject.Movie,
                MenuContext(adult = true, downloads = true, inProgress = true, together = true),
            ),
        )
    }

    @Test
    fun aMovieNotInProgressHasNoStartOverOrDismiss() {
        assertEquals(
            listOf(listOf("WatchTogether"), listOf("AddToPlaylist", "AddToStation"), listOf("For")),
            menu(Subject.Movie, MenuContext(adult = true, together = true)),
        )
    }

    @Test
    fun aKidHasNoFilingNoForAndNoSectionLeftEmpty() {
        assertEquals(
            listOf(listOf("StartOver", "Dismiss", "Download")),
            menu(
                Subject.Episode,
                MenuContext(adult = false, downloads = true, inProgress = true),
            ),
        )
        assertEquals(emptyList<List<String>>(), menu(Subject.Movie, MenuContext(adult = false)))
    }

    @Test
    fun anEpisodeGoesToItsShowThenItsSeasonBeforeFiling() {
        val context =
            MenuContext(
                adult = true,
                downloads = true,
                together = true,
                goTo = listOf(GoTo(GoToShow, "show"), GoTo(GoToSeason, "season")),
            )
        assertEquals(
            listOf(
                listOf("WatchTogether", "Download"),
                listOf("GoToShow", "GoToSeason", "AddToPlaylist", "AddToStation"),
                listOf("For"),
            ),
            menu(Subject.Episode, context),
        )
    }

    @Test
    fun aGoToIsHiddenOnItsTargetsOwnPage() {
        val context =
            MenuContext(
                adult = true,
                goTo = listOf(GoTo(GoToShow, "show"), GoTo(GoToSeason, "season")),
                page = "season",
            )
        assertEquals(
            listOf(listOf("GoToShow", "AddToPlaylist", "AddToStation"), listOf("For")),
            menu(Subject.Episode, context),
        )
    }

    @Test
    fun aSongHasOnlyDownloadItsArtistAndAlbumAndFiling() {
        val context =
            MenuContext(
                adult = true,
                downloads = true,
                together = true,
                inProgress = true,
                goTo = listOf(GoTo(GoToArtist, "artist"), GoTo(GoToAlbum, "album")),
            )
        assertEquals(
            listOf(
                listOf("Download"),
                listOf("GoToArtist", "GoToAlbum", "AddToPlaylist", "AddToStation"),
            ),
            menu(Subject.Song, context),
        )
    }

    @Test
    fun musicContainersNeverWatchTogetherOrHaveFor() {
        listOf(Subject.Album, Subject.Artist, Subject.MusicPlaylist).forEach {
            assertEquals(
                listOf(listOf("Download"), listOf("AddToPlaylist", "AddToStation")),
                menu(it, MenuContext(adult = true, downloads = true, together = true)),
            )
        }
    }

    @Test
    fun aTelevisionHasNoDownloadAndNoOwnerActionsButKeepsPlaceFilingAndFor() {
        val context =
            MenuContext(
                adult = true,
                downloads = true,
                hasProgress = true,
                together = true,
                owner = listOf(Share, EditRules, EditOrder, Rename, SetImage, RemoveImage, Delete),
                tv = true,
            )
        assertEquals(
            listOf(
                listOf("StartOver", "SkipToNext", "ClearProgress"),
                listOf("WatchTogether"),
                listOf("AddToPlaylist", "AddToStation"),
            ),
            menu(Subject.VideoPlaylist, context),
        )
        assertEquals(
            listOf(listOf("AddToPlaylist", "AddToStation")),
            menu(Subject.Song, MenuContext(adult = true, downloads = true, tv = true)),
        )
    }

    @Test
    fun aPlaylistWithAPlaceLeadsWithItAndEndsWithItsOwnerActionsAndNoFor() {
        val context =
            MenuContext(
                adult = true,
                downloads = true,
                hasProgress = true,
                together = true,
                owner = listOf(Share, EditRules, EditOrder, Rename, SetImage, RemoveImage, Delete),
            )
        assertEquals(
            listOf(
                listOf("StartOver", "SkipToNext", "ClearProgress"),
                listOf("WatchTogether", "Download"),
                listOf("AddToPlaylist", "AddToStation"),
                listOf(
                    "Share",
                    "EditRules",
                    "EditOrder",
                    "Rename",
                    "SetImage",
                    "RemoveImage",
                    "Delete",
                ),
            ),
            menu(Subject.VideoPlaylist, context),
        )
    }

    @Test
    fun aPlaylistOrCollectionWithoutAPlaceHasNoProgressSection() {
        assertEquals(
            listOf(listOf("WatchTogether"), listOf("AddToPlaylist", "AddToStation")),
            menu(Subject.Collection, MenuContext(adult = true, together = true)),
        )
    }

    @Test
    fun aShowOrSeasonNeverHasAPlaceSection() {
        assertEquals(
            listOf(listOf("AddToPlaylist", "AddToStation"), listOf("For")),
            menu(Subject.Show, MenuContext(adult = true, hasProgress = true)),
        )
    }

    @Test
    fun aSeasonGoesToItsShowAndAnAlbumToItsArtist() {
        assertEquals(
            listOf(listOf("GoToShow", "AddToPlaylist", "AddToStation"), listOf("For")),
            menu(Subject.Season, MenuContext(adult = true, goTo = listOf(GoTo(GoToShow, "s")))),
        )
        assertEquals(
            listOf(listOf("GoToArtist", "AddToPlaylist", "AddToStation")),
            menu(Subject.Album, MenuContext(adult = true, goTo = listOf(GoTo(GoToArtist, "a")))),
        )
    }

    @Test
    fun aVideoGoesToItsChannelAndAChannelIsForAdultsUntilMarked() {
        val video =
            MenuContext(adult = true, inProgress = true, goTo = listOf(GoTo(GoToChannel, "c")))
        assertEquals(
            listOf(
                listOf("StartOver", "Dismiss"),
                listOf("GoToChannel", "AddToPlaylist", "AddToStation"),
                listOf("For"),
            ),
            menu(Subject.Video, video),
        )
        val options = forOptions(Subject.Channel, null)
        assertEquals(listOf("Adults", "Everyone", "Kids"), options.map { it.label })
        assertEquals(listOf(true, false, false), options.map { it.checked })
    }

    @Test
    fun aTitleUnmarkedChecksByRatingAndChoosingItClearsTheMark() {
        val options = forOptions(Subject.Movie, null)
        assertEquals(listOf("Adults", "Everyone", "Kids", "By rating"), options.map { it.label })
        assertEquals(listOf(false, false, false, true), options.map { it.checked })
        assertNull(options.last().audience)
        val marked = forOptions(Subject.Show, Audience.kids)
        assertEquals(listOf(false, false, true, false), marked.map { it.checked })
    }

    @Test
    fun aLongPressLeadsWithPlayOrResumeThenWatchedThenFavorite() {
        assertEquals(
            listOf(HoldId.Play, HoldId.MarkWatched, HoldId.Favorite),
            holdSection(Subject.Movie, false, false, false, false),
        )
        assertEquals(
            listOf(HoldId.Select, HoldId.Resume, HoldId.MarkUnwatched, HoldId.Unfavorite),
            holdSection(Subject.Show, true, true, true, true),
        )
        assertEquals(
            listOf(HoldId.Play, HoldId.Favorite),
            holdSection(Subject.Album, false, false, false, false),
        )
    }

    @Test
    fun aPlaylistOfEachKindIsWatchedOnlyWhenItHoldsVideo() {
        assertEquals(Subject.VideoPlaylist, Subject.ofPlaylist(PlaylistKind.youtube))
        assertEquals(Subject.VideoPlaylist, Subject.ofPlaylist(PlaylistKind.movies))
        assertEquals(Subject.MusicPlaylist, Subject.ofPlaylist(PlaylistKind.music))
    }

    @Test
    fun eachSubjectStarsAsItsOwnKind() {
        assertEquals(
            listOf(
                FavoriteKind.movie,
                FavoriteKind.episode,
                FavoriteKind.video,
                FavoriteKind.song,
                FavoriteKind.show,
                FavoriteKind.season,
                FavoriteKind.artist,
                FavoriteKind.album,
                FavoriteKind.collection,
                FavoriteKind.channel,
                FavoriteKind.playlist,
                FavoriteKind.playlist,
            ),
            Subject.entries.map { it.favoriteKind },
        )
    }

    @Test
    fun aTitleKindIsItsSubject() {
        assertEquals(Subject.Movie, Subject.of(ItemKind.movie))
        assertEquals(Subject.Show, Subject.of(ItemKind.show))
        assertEquals(Subject.Season, Subject.of(ItemKind.season))
        assertEquals(Subject.Episode, Subject.of(ItemKind.episode))
    }
}
