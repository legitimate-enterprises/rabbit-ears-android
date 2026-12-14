package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.DownloadTarget
import enterprises.legitimate.rabbitears.api.models.DownloadTitle
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/** What a target stands for on the device, in the order the server's expansion plays it. */
class DownloadRowsTest {
    private lateinit var synced: SyncedReplica

    /**
     * Avery (1) an adult, Kit (2) a kid under PG and TV-PG, Ann (9) of another household. Grim (18)
     * is TV-MA, with episode 21 under season 19.
     *
     * Alpha (10): season 1 (11) holds episodes 3 (13) and 1 (12) added in that order, season 2 (14)
     * one episode (15), and specials (16, season 0) one (17). Dune (20) has a tagged cut (120).
     * Radiohead (30) has In Rainbows (31, 2007) with track 2 (33) before track 1 (34), and Kid A
     * (32, 2000) with one song (35); Nude (36) is Radiohead's on Others' album (38, 2010). Shop
     * (50) has a 2026-02 video (52), a 2026-01 video (51), and an undated one (53). Saga (60) holds
     * a 2005 movie (61), a 2001 one (62) and an undated one (63).
     */
    @Before
    fun setUp() = runBlocking {
        synced = SyncedReplica.open { db ->
            db.account(1, "Avery")
            db.account(2, "Kit", kind = "kid", movies = "PG", tv = "TV-PG")
            db.card(9, "Ann")
            db.library(3, "music")
            db.library(4, "youtube")
            db.item(10, "show", "Alpha", rating = "TV-PG")
            db.item(11, "season", "Season 1", parent = 10, season = 1, rating = "TV-PG")
            db.item(13, "episode", "Third", parent = 11, season = 1, episode = 3, rating = "TV-PG")
            db.item(12, "episode", "First", parent = 11, season = 1, episode = 1, rating = "TV-PG")
            db.item(14, "season", "Season 2", parent = 10, season = 2, rating = "TV-PG")
            db.item(15, "episode", "Later", parent = 14, season = 2, episode = 1, rating = "TV-PG")
            db.item(16, "season", "Specials", parent = 10, season = 0, rating = "TV-PG")
            db.item(17, "episode", "Extra", parent = 16, season = 0, episode = 1, rating = "TV-PG")
            db.item(18, "show", "Grim", rating = "TV-MA")
            db.item(19, "season", "Season 1", parent = 18, season = 1, rating = "TV-MA")
            db.item(21, "episode", "Dark", parent = 19, season = 1, episode = 1, rating = "TV-MA")
            db.item(20, "movie", "Dune", rating = "PG-13")
            db.edition(120, of = 20, tag = "Extended")
            db.file(220, edition = 120)
            db.artist(30, "Radiohead")
            db.album(31, "In Rainbows", artist = 30, year = 2007)
            db.song(33, "Nude", album = 31, track = 2)
            db.song(34, "Reckoner", album = 31, track = 1)
            db.album(32, "Kid A", artist = 30, year = 2000)
            db.song(35, "Everything", album = 32, track = 1)
            db.artist(37, "Others")
            db.album(38, "Covers", artist = 37, year = 2010)
            db.song(36, "Nude (live)", album = 38, track = 1, performer = 30)
            db.channel(50, "Shop", audience = "everyone")
            db.video(52, "B", channel = 50, published = "2026-02-01T00:00:00Z")
            db.video(51, "A", channel = 50, published = "2026-01-01T00:00:00Z")
            db.video(53, "C", channel = 50)
            db.collection(60, "Saga")
            db.item(61, "movie", "Second", rating = "PG", year = 2005)
            db.item(62, "movie", "First", rating = "PG", year = 2001)
            db.item(63, "movie", "Undated", rating = "PG")
            db.collect(61, 60)
            db.collect(62, 60)
            db.collect(63, 60)
            db.playlist(70, "Mix")
            db.entry(71, playlist = 70, item = 20, rank = "a1", edition = 120)
            db.entry(72, playlist = 70, item = 10, rank = "a2")
            db.playlist(73, "Channel", station = true)
            db.playlist(74, "Ann's", owner = 9)
        }
    }

    @After fun tearDown() = runBlocking { synced.remove() }

    private fun expand(target: DownloadTarget, profile: Int = 1) = runBlocking {
        synced.replica.read { DownloadRows.expand(it, uid(profile), target) }
    }

    private fun ids(target: DownloadTarget, profile: Int = 1) =
        expand(target, profile).map { it.itemId }

    private fun item(n: Int) = DownloadTarget(itemId = uid(n))

    @Test
    fun aTitleStandsForItselfPlayingTheEditionNamed() {
        assertEquals(
            listOf(DownloadSeed(uid(20), DownloadTitle.Kind.movie, uid(1))),
            expand(item(20)),
        )
        assertEquals(
            uid(120),
            expand(DownloadTarget(itemId = uid(20), editionId = uid(120))).single().editionId,
        )
    }

    @Test
    fun aShowStandsForItsEpisodesBySeasonWithSpecialsLast() {
        assertEquals(listOf(12, 13, 15, 17).map(::uid), ids(item(10)))
    }

    @Test
    fun aSeasonStandsForItsEpisodesByNumber() {
        assertEquals(listOf(12, 13).map(::uid), ids(item(11)))
    }

    @Test
    fun anAlbumStandsForItsSongsByTrack() {
        assertEquals(listOf(34, 33).map(::uid), ids(item(31)))
    }

    @Test
    fun anArtistStandsForItsAlbumsNewestFirstWithWhatItPerformsElsewhere() {
        assertEquals(listOf(36, 34, 33, 35).map(::uid), ids(item(30)))
    }

    @Test
    fun aChannelStandsForItsVideosOldestFirstTheUndatedLast() {
        assertEquals(listOf(51, 52, 53).map(::uid), ids(item(50)))
    }

    @Test
    fun aCollectionStandsForItsMoviesByReleaseTheUndatedLast() {
        assertEquals(listOf(62, 61, 63).map(::uid), ids(DownloadTarget(collectionId = uid(60))))
    }

    @Test
    fun aPlaylistStandsForItsPlayOrderEachRowPlayingItsEdition() {
        val rows = expand(DownloadTarget(playlistId = uid(70)))
        assertEquals(listOf(20, 12, 13, 15, 17).map(::uid), rows.map { it.itemId })
        assertEquals(listOf(uid(120)) + List(4) { null }, rows.map { it.editionId })
    }

    @Test
    fun aKidIsGivenOnlyWhatItsCeilingsAllow() {
        assertEquals(listOf(21).map(::uid), ids(item(18)))
        assertEquals(listOf(12, 13, 15, 17).map(::uid), ids(item(10), profile = 2))
        assertNotFound(item(18), profile = 2)
        assertNotFound(item(21), profile = 2)
        assertNotFound(item(20), profile = 2)
    }

    @Test
    fun aTargetTheProfileMayNotOpenIsNotFound() {
        assertNotFound(item(999))
        assertNotFound(DownloadTarget(collectionId = uid(999)))
        assertNotFound(DownloadTarget(playlistId = uid(999)))
        assertNotFound(DownloadTarget(playlistId = uid(73)))
        assertNotFound(DownloadTarget(playlistId = uid(74)))
        assertNotFound(DownloadTarget(playlistId = uid(70)), profile = 2)
    }

    private fun assertNotFound(target: DownloadTarget, profile: Int = 1) {
        try {
            expand(target, profile)
            fail("expanded $target for $profile")
        } catch (e: ApiError) {
            assertEquals(target.toString(), "not_found", e.code)
        }
    }

    @Test
    fun aMovieOfAKindThisBuildLacksIsLeftOutNotACrash() = runBlocking {
        synced.replica.write { db ->
            db.item(64, "hologram", "Odd", rating = "PG")
            db.collect(64, 60)
        }
        assertEquals(
            listOf(62, 61, 63).map(::uid),
            ids(DownloadTarget(collectionId = uid(60))),
        )
    }
}
