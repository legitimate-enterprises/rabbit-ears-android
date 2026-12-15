package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import enterprises.legitimate.rabbitears.api.models.AudioDelivered
import enterprises.legitimate.rabbitears.api.models.AudioDetails
import enterprises.legitimate.rabbitears.api.models.AudioSource
import enterprises.legitimate.rabbitears.api.models.Genre
import enterprises.legitimate.rabbitears.api.models.MusicAlbum
import enterprises.legitimate.rabbitears.api.models.MusicAlbumSort
import enterprises.legitimate.rabbitears.api.models.MusicSong
import enterprises.legitimate.rabbitears.api.models.Verdict
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

object MusicJson {
    fun song(id: String, album: Long = 50, title: String = "Song $id", track: Int = id.toInt()) =
        """{"id":$id,"libraryId":"1","albumId":$album,"albumTitle":"In Rainbows","albumArtistId":"40",""" +
            """"artistId":"40","artistName":"Radiohead","title":"$title","lossless":true,""" +
            """"trackNumber":$track,"durationMs":200000,"codec":"flac"}"""

    fun album(id: String, title: String = "Album $id", year: Int = 2007) =
        """{"id":$id,"libraryId":"1","artistId":"40","artistName":"Radiohead","title":"$title",""" +
            """"songCount":10,"durationMs":2520000,"lossless":true,"genres":[],"addedAt":"${Json.T}",""" +
            """"year":$year}"""

    fun artist(id: String) =
        """{"id":$id,"libraryId":"1","name":"Radiohead","sortName":"Radiohead","albumCount":9,""" +
            """"songCount":112,"genres":[],"addedAt":"${Json.T}"}"""

    fun stream(session: Long, verdict: String = "direct_play") =
        """{"sessionId":$session,"entry":{"position":0,"verdict":"$verdict","videoAction":"copy",""" +
            """"audioAction":"copy","subtitleAction":"none","bad":false},""" +
            """"streamUrl":"/api/v2/streams/a$session/file","mediaFileId":"1","streamKind":"file","positionMs":0,""" +
            """"negotiated":{"verdict":"$verdict","width":0,"height":0,"bitrate":900000,""" +
            """"audioCodec":"flac","lossless":true},"rungs":[],"sidecars":[],""" +
            """"audio":{"source":{"codec":"flac","bitrate":2116000,"lossless":true},""" +
            """"delivered":{"verdict":"$verdict","codec":"flac","lossless":true}}}"""
}

class MusicPlayerTest {
    class Output : AudioOutput {
        val loads = mutableListOf<Pair<String, String>>()
        val arts = mutableListOf<String?>()
        var stopped = 0
        override var positionMs = 0L
        override var isPaused = true
        override var onFailure: ((String) -> Unit)? = null
        override var onEnd: (() -> Unit)? = null

        override fun load(url: String, hls: Boolean, song: MusicSong, artUrl: String?) {
            loads += url to song.id
            arts += artUrl
        }

        override fun play() {
            isPaused = false
        }

        override fun pause() {
            isPaused = true
        }

        override fun seek(ms: Long) {
            positionMs = ms
        }

        override fun stop() {
            stopped++
            isPaused = true
        }
    }

    private val server = FakeServer()
    private val output = Output()
    private val scope = CoroutineScope(Job())
    private val capabilities =
        PlayerModelTest.Capabilities(
            DeviceFacts(emptyList(), ScreenFacts(2400, 1080, 60.0), emptyList(), PathFacts()),
        )
    private val player = MusicPlayer(server.api(), "1", output, capabilities, scope, retryMs = 0)
    private val songs = (1..4).map { song("$it") }

    @After fun cancel() = scope.cancel()

    private fun answers(session: Long) {
        server.on("POST /playback/sessions", 201, MusicJson.stream(session))
        server.on("DELETE /playback/sessions/$session", 204)
        server.on("PUT /playback/sessions/$session/position", 204)
    }

    /** The details panel's Playback row for the stream now playing. */
    private fun MusicPlayer.playback() =
        stream?.audio?.let { Format.audioDetails(it) }?.last()?.second?.first()?.value

    @Test
    fun playStartsASessionForTheSongWithItsPlaylist() = runBlocking {
        answers(7)
        player.play(songs, start = 1, source = "In Rainbows", playlistId = "12")
        val body = server.called("POST /playback/sessions").single().body
        assertTrue(body.contains(""""itemId":"2""""))
        assertTrue(body.contains(""""playlistId":"12""""))
        assertEquals("http://media.example.com:8477/api/v2/streams/a7/file" to "2", output.loads[0])
        assertTrue(player.playing)
        assertEquals("Direct play", player.playback())
        assertEquals("In Rainbows", player.queue.source)
    }

    @Test
    fun theEndOfASongEndsItsSessionAndPlaysTheNext() = runBlocking {
        answers(7)
        player.play(songs, source = "x")
        output.positionMs = 200_000
        answers(8)
        player.songEnded()
        assertTrue(server.called("DELETE /playback/sessions/7").single().query!!.contains("200000"))
        assertEquals("2", player.current?.id)
        assertEquals("8", player.stream?.sessionId)
    }

    @Test
    fun theLastSongEndingStopsTheOutputAndClearsTheQueue() = runBlocking {
        answers(7)
        player.play(songs, start = 3, source = "x")
        player.songEnded()
        assertNull(player.stream)
        assertFalse(player.playing)
        assertEquals(1, output.stopped)
        assertNull(player.current)
        assertFalse(player.showing)
    }

    @Test
    fun stopEndsTheSessionClearsTheQueueAndHidesThePlayer() = runBlocking {
        answers(7)
        player.play(songs, start = 1, source = "x")
        assertTrue(player.showing)
        player.stop()
        assertEquals(1, server.called("DELETE /playback/sessions/7").size)
        assertEquals(1, output.stopped)
        assertTrue(player.queue.upNext.isEmpty())
        assertNull(player.current)
        assertFalse(player.showing)
    }

    @Test
    fun aChosenSongThatCannotStartAlertsAndLeavesTheCurrentOnePlaying() = runBlocking {
        answers(7)
        player.play(songs, source = "x")
        server.error("POST /playback/sessions", 404, "not_found")
        player.next()
        assertEquals("“Song 2” can’t be played", player.alert)
        assertEquals("1", player.current?.id)
        assertTrue(player.playing)
    }

    @Test
    fun aCancelledStartIsNoFailure() = runBlocking {
        answers(7)
        launch {
            coroutineContext.cancel()
            player.play(songs, source = "x")
        }
            .join()
        assertNull(player.alert)
    }

    @Test
    fun threeQueuedFailuresInARowStopWithOneAlert() = runBlocking {
        answers(7)
        player.play((1..6).map { song("$it") }, source = "x")
        server.error("POST /playback/sessions", 500, "internal")
        player.songEnded()
        assertEquals("These songs can’t be played", player.alert)
        assertEquals(4, server.called("POST /playback/sessions").size)
        assertNull(player.stream)
    }

    @Test
    fun aLostConnectionAtASongBoundaryIsWaitedOutNotCountedAgainstTheSong() = runBlocking {
        answers(7)
        player.play(songs, source = "x")
        answers(8)
        var refusals = 3
        server.before = { route ->
            if (route == "POST /playback/sessions" && refusals-- > 0) throw IOException("refused")
        }
        player.songEnded()
        assertEquals("2", player.current?.id)
        assertEquals("8", player.stream?.sessionId)
        assertEquals(5, server.called("POST /playback/sessions").size)
        assertNull(player.alert)
    }

    @Test
    fun aServerThatStaysDownStillStopsTheMusicAfterThreeSongs() = runBlocking {
        answers(7)
        player.play((1..6).map { song("$it") }, source = "x")
        server.before = { route ->
            if (route == "POST /playback/sessions") throw IOException("refused")
        }
        player.songEnded()
        assertEquals("These songs can’t be played", player.alert)
        assertEquals(1 + 3 * 4, server.called("POST /playback/sessions").size)
        assertNull(player.stream)
    }

    @Test
    fun previousRestartsASongPastThreeSeconds() = runBlocking {
        answers(7)
        player.play(songs, start = 2, source = "x")
        output.positionMs = 10_000
        player.previous()
        assertEquals(0L, output.positionMs)
        assertEquals(1, server.called("POST /playback/sessions").size)
        answers(8)
        player.previous()
        assertEquals("2", player.current?.id)
    }

    @Test
    fun pauseReportsThePositionAndStopEmptiesTheQueue() = runBlocking {
        answers(7)
        player.play(songs, source = "x")
        output.positionMs = 5_000
        player.pause()
        assertFalse(player.playing)
        assertTrue(
            server.called("PUT /playback/sessions/7/position").single().body.contains("5000"),
        )
        player.stop()
        assertNull(player.current)
        assertEquals(1, server.called("DELETE /playback/sessions/7").size)
    }

    private fun positions() =
        server.called("PUT /playback/sessions/7/position").map { it.body.contains("true") }

    @Test
    fun pausedTheTenSecondReportSendsNothingAfterThePauseReport() = runBlocking {
        answers(7)
        player.play(songs, source = "x")
        player.tick()
        assertEquals(listOf(false), positions())
        player.pause()
        repeat(3) { player.tick() }
        assertEquals(listOf(false, true), positions())

        player.resume()
        player.tick()
        assertEquals(listOf(false, true, true, false), positions())
    }

    @Test
    fun aPauseTheSystemMadeIsReportedOnceAtTheNextTick() = runBlocking {
        answers(7)
        player.play(songs, source = "x")
        output.pause()
        repeat(3) { player.tick() }
        assertEquals(listOf(true), positions())
    }

    @Test
    fun aVideoEndsTheSongsSessionAndPlayStartsItAgainWhereItStopped() = runBlocking {
        answers(7)
        player.play(songs, start = 1, source = "x")
        output.positionMs = 42_000
        player.yieldToVideo()
        assertTrue(server.called("DELETE /playback/sessions/7").single().query!!.contains("42000"))
        assertNull(player.stream)
        assertEquals(1, output.stopped)
        assertEquals("2", player.current?.id)
        answers(8)
        player.resume()
        val body = server.called("POST /playback/sessions").last().body
        assertTrue(body.contains(""""itemId":"2"""") && body.contains(""""positionMs":42000"""))
        assertEquals("8", player.stream?.sessionId)
    }

    @Test
    fun playFindingItsSessionGoneStartsTheSongAgainWhereItStopped() = runBlocking {
        answers(7)
        player.play(songs, start = 1, source = "x")
        player.pause()
        player.resume()
        assertTrue(player.playing)
        assertEquals(1, server.called("POST /playback/sessions").size)

        output.positionMs = 42_000
        player.pause()
        // The server ends a session that reports nothing for 30 minutes.
        server.error("PUT /playback/sessions/7/position", 404, "not_found")
        server.on("POST /playback/sessions", 201, MusicJson.stream(8))
        player.resume()
        val body = server.called("POST /playback/sessions").last().body
        assertTrue(body.contains(""""itemId":"2"""") && body.contains(""""positionMs":42000"""))
        assertEquals("8", player.stream?.sessionId)
        assertTrue(player.playing)
        assertNull(player.alert)
    }

    @Test
    fun aRefusedStreamMovesToTheNextEntry() = runBlocking {
        answers(7)
        player.play(songs, source = "x")
        server.on(
            "POST /playback/sessions/7/events",
            body = """{"action":"restart","stream":${MusicJson.stream(7, "audio_transcode")}}""",
        )
        player.outputFailed("unsupported")
        assertEquals(2, output.loads.size)
        assertEquals("Audio transcode", player.playback())
    }

    @Test
    fun theLockScreenShowsTheSongsArtAtItsAddressAndNoneWithout() = runBlocking {
        answers(7)
        val songs = listOf(song("1").copy(posterUrl = "/api/v2/artwork/caa/a1.jpg"), song("2"))
        player.play(songs, source = "x")
        answers(8)
        player.songEnded()
        assertEquals(
            listOf(
                "http://media.example.com:8477/api/v2/artwork/caa/a1.jpg",
                null,
            ),
            output.arts,
        )
    }
}

/**
 * Avery an adult (1) and Kit a kid (3). Radiohead (40) has In Rainbows (50, 2007), OK Computer (51,
 * 1997) and Undated (54); The Beatles (41, filed as Beatles) have Abbey Road (52, 1969) and Rude
 *       (53), which holds only an explicit song; Guest (42) performs a song on In Rainbows.
 */
class MusicModelTest {
    private val server = FakeServer()
    private val fixture = ReplicaFixture()

    @After fun tearDown() = runBlocking { fixture.remove() }

    private suspend fun library(rows: (SQLiteConnection) -> Unit = {}): Replica = fixture.v1 { db ->
        db.account(1, "Avery")
        db.account(3, "Kit", kind = "kid", movies = "PG", tv = "TV-Y")
        db.library(3, "music")
        db.artist(40, "Radiohead")
        db.artist(41, "The Beatles", sort = "Beatles")
        db.artist(42, "Guest")
        db.album(50, "In Rainbows", artist = 40, year = 2007, added = "2026-02-01T00:00:00Z")
        db.album(51, "OK Computer", artist = 40, year = 1997, added = "2026-03-01T00:00:00Z")
        db.album(54, "Undated", artist = 40, added = "2026-01-15T00:00:00Z")
        db.album(52, "Abbey Road", artist = 41, year = 1969, added = "2026-01-10T00:00:00Z")
        db.album(53, "Rude", artist = 41, year = 2001, added = "2026-04-01T00:00:00Z")
        db.song(3, "Nude", album = 50, track = 3, durationMs = 255_000)
        db.song(1, "15 Step", album = 50, track = 1, durationMs = 237_000, codec = "pcm_s16le")
        db.song(
            2,
            "Weird Fishes",
            album = 50,
            disc = 2,
            track = 1,
            performer = 42,
            explicit = true,
            codec = "mp3",
        )
        db.song(4, "Airbag", album = 51, track = 1, year = 1996, missing = true)
        db.song(5, "Come Together", album = 52, track = 1)
        db.song(6, "Swear", album = 53, track = 1, explicit = true)
        db.song(7, "Undated Song", album = 54, codec = null)
        db.described(50, overview = "Seventh album.", mbid = "mb-50")
        db.described(51, overview = "Third album.", mbid = "mb-51", status = "unmatched")
        db.genre(6, "Rock", on = 50)
        db.genre(5, "Alternative", on = 50)
        db.genre(5, "Alternative", on = 41)
        rows(db)
    }

    private fun model(replica: Replica, profile: Int = 1) =
        MusicModel(server.api(), replica, uid(profile))

    private fun ids(vararg n: Int) = n.map(::uid)

    private suspend fun <T> rows(
        replica: Replica,
        profile: Int = 1,
        read: (SQLiteConnection, String) -> T,
    ) = replica.read { read(it, uid(profile)) }

    @Test
    fun anAlbumHasItsSongsByDiscThenTrackAndMoreByTheArtistNewestFirst() = runBlocking {
        val detail = model(library()).album(uid(50))!!
        assertEquals(
            MusicAlbum(
                id = uid(50),
                libraryId = uid(3),
                artistId = uid(40),
                artistName = "Radiohead",
                title = "In Rainbows",
                year = 2007,
                songCount = 3,
                durationMs = 692_000,
                lossless = false,
                overview = "Seventh album.",
                genres = listOf(Genre(uid(5), "Alternative"), Genre(uid(6), "Rock")),
                musicBrainzId = "mb-50",
                addedAt = ReplicaRows.instant(ms("2026-02-01T00:00:00Z")),
            ),
            detail.album,
        )
        assertEquals(ids(1, 3, 2), detail.songs.map { it.id })
        assertEquals(
            MusicSong(
                id = uid(2),
                libraryId = uid(3),
                albumId = uid(50),
                albumTitle = "In Rainbows",
                albumArtistId = uid(40),
                artistId = uid(42),
                artistName = "Guest",
                title = "Weird Fishes",
                lossless = false,
                discNumber = 2,
                trackNumber = 1,
                durationMs = 200_000,
                year = 2007,
                codec = "mp3",
            ),
            detail.songs[2],
        )
        assertEquals("pcm_s16le", detail.songs[0].codec)
        assertTrue(detail.songs[0].lossless)
        assertEquals(
            "by year, the undated last, without itself",
            ids(51, 54),
            detail.moreByArtist.map { it.id },
        )
        assertTrue("read from the replica", server.calls.isEmpty())
    }

    @Test
    fun aKidHearsNoExplicitSongAndCountsOnlyTheOthers() = runBlocking {
        val kid = model(library(), profile = 3)
        val album = kid.album(uid(50))!!
        assertEquals(ids(1, 3), album.songs.map { it.id })
        assertEquals(2, album.album.songCount)
        assertEquals(492_000L, album.album.durationMs)
        assertNull("an album of only explicit songs is not found", kid.album(uid(53)))
        assertEquals("not found", kid.error)
        kid.loadAlbums()
        assertEquals(
            ids(51, 50, 54, 52),
            MusicModel.sorted(kid.albums!!, AlbumSort.Added).map { it.id },
        )
        assertEquals(
            "reversed, the undated still last",
            ids(52, 51, 50, 54),
            MusicModel.sorted(kid.albums!!, AlbumSort.Year, reversed = true).map { it.id },
        )
        assertEquals(4, kid.albumTotal)
        kid.loadArtists()
        assertEquals(
            "Guest performs only an explicit song",
            ids(41, 40),
            kid.artists!!.map { it.id },
        )
        assertEquals(listOf(1, 4), kid.artists!!.map { it.songCount })
    }

    @Test
    fun anArtistCountsItsAlbumsAndSongsWithPopularFromTheServerAndAlbumsNewestFirst() =
        runBlocking {
            server.on("GET /music/songs", body = Json.page(MusicJson.song("3")))
            val replica = library()
            val detail = model(replica).artist(uid(40))!!
            assertEquals("Radiohead", detail.artist.name)
            assertEquals("Radiohead", detail.artist.sortName)
            assertEquals(3, detail.artist.albumCount)
            assertEquals(5, detail.artist.songCount)
            assertEquals(listOf("3"), detail.popular.map { it.id })
            val query = server.called("GET /music/songs").single().query!!
            assertTrue(query, query.startsWith("artistId=${uid(40)}&sort=popular&limit=5"))
            assertEquals(ids(50, 51, 54), detail.albums.map { it.id })
            val guest = model(replica).artist(uid(42))!!
            assertEquals(
                "a performer on another's album",
                listOf(0, 1),
                listOf(guest.artist.albumCount, guest.artist.songCount),
            )
            val beatles = model(replica).artist(uid(41))!!
            assertEquals("Beatles", beatles.artist.sortName)
            assertEquals(listOf("Alternative"), beatles.artist.genres.map { it.name })
        }

    /** Nude played twice by Avery and three times by Kit, Weird Fishes four times by Avery. */
    private suspend fun played() = library { db ->
        db.watch(3, profile = 1, plays = 2)
        db.watch(3, profile = 3, plays = 3)
        db.watch(2, profile = 1, plays = 4)
    }

    @Test
    fun anArtistOpensWithPopularByThePlaysHeldHereWhenTheServerIsOut() = runBlocking {
        server.before = { throw IOException("no route to host") }
        val model = model(played())
        val detail = model.artist(uid(40))
        assertNotNull("the page opens from the replica", detail)
        assertEquals(
            "most played by every profile held here, then by title, five at most",
            ids(3, 2, 1, 4, 7),
            detail!!.popular.map { it.id },
        )
        assertEquals(ids(50, 51, 54), detail.albums.map { it.id })
        assertNull("a fallen-back Popular is no error", model.error)
    }

    @Test
    fun aServerSlowerThanTheWaitLeavesPopularToThePlaysHeldHere() = runBlocking {
        server.before = { if (it == "GET /music/songs") Thread.sleep(2_000) }
        server.on("GET /music/songs", body = Json.page(MusicJson.song("7")))
        val model = MusicModel(server.api(), played(), uid(1), popularWaitMs = 100)
        val started = System.nanoTime()
        val detail = model.artist(uid(40))!!
        val waitedMs = (System.nanoTime() - started) / 1_000_000
        assertTrue("waited $waitedMs ms", waitedMs < 1_500)
        assertEquals(ids(3, 2, 1, 4, 7), detail.popular.map { it.id })
    }

    @Test
    fun anArtistWithNoSongsHasNoPopularWhereverItIsRanked() = runBlocking {
        server.on("GET /music/songs", body = Json.page())
        val replica = library { db -> db.artist(43, "Silent") }
        assertEquals(emptyList<MusicSong>(), model(replica).artist(uid(43))!!.popular)
        server.before = { throw IOException("no route to host") }
        assertEquals(emptyList<MusicSong>(), model(replica).artist(uid(43))!!.popular)
    }

    @Test
    fun albumsSortPageAndFilterAsTheServerDoes() = runBlocking {
        val replica = library()
        suspend fun albums(filter: MusicRows.Filter) =
            rows(replica) { db, me -> MusicRows.albums(db, me, filter) }
        suspend fun sorted(sort: MusicAlbumSort?) =
            albums(MusicRows.Filter(albumSort = sort)).first.map { it.id }
        assertEquals(ids(52, 50, 51, 53, 54), sorted(MusicAlbumSort.title))
        assertEquals(
            "Beatles first, years rising",
            ids(52, 53, 54, 51, 50),
            sorted(MusicAlbumSort.artist),
        )
        assertEquals(ids(50, 53, 51, 52, 54), sorted(MusicAlbumSort.year))
        assertEquals(ids(53, 51, 50, 54, 52), sorted(MusicAlbumSort.added))
        val first = albums(MusicRows.Filter(limit = 2))
        assertEquals(ids(52, 50), first.first.map { it.id })
        assertEquals(2, first.second)
        assertEquals(
            5,
            rows(replica) { db, me -> MusicRows.countAlbums(db, me, MusicRows.Filter(limit = 2)) },
        )
        val last = albums(MusicRows.Filter(offset = 4, limit = 2))
        assertEquals(ids(54), last.first.map { it.id })
        assertNull(last.second)
        assertEquals(ids(50), albums(MusicRows.Filter(genreId = uid(5))).first.map { it.id })
        assertEquals(ids(51), albums(MusicRows.Filter(letter = "O")).first.map { it.id })
    }

    @Test
    fun anAlbumIsLastPlayedWhenTheProfileLastPlayedAnyOfItsSongs() = runBlocking {
        val replica = library { db ->
            db.watch(3, profile = 1, played = "2026-03-01T00:00:00Z")
            db.watch(2, profile = 1, played = "2026-05-01T00:00:00Z")
            db.watch(2, profile = 3, played = "2026-09-01T00:00:00Z")
            db.watch(5, profile = 3, played = "2026-09-02T00:00:00Z")
        }
        val played =
            rows(replica) { db, me -> MusicRows.albums(db, me, MusicRows.Filter()).first }
                .associate { it.id to it.lastPlayedAt?.toInstant() }
        assertEquals(java.time.Instant.parse("2026-05-01T00:00:00Z"), played[uid(50)])
        assertNull("another profile's play is not this one's", played[uid(52)])
        assertNull("never played", played[uid(51)])
    }

    @Test
    fun songsSortByTitleAndAnArtistsSongsGoAlbumByAlbum() = runBlocking {
        val model = model(library())
        model.loadSongs()
        val songs = model.songs!!
        assertEquals(ids(1, 4, 5, 3, 6, 7, 2), songs.map { it.id })
        assertEquals(true, songs[1].unavailable)
        assertEquals(1996, songs[1].year)
        assertNull(songs[5].durationMs)
        assertEquals(7, model.songTotal)
        model.loadSongs(genreId = uid(6))
        assertEquals("by their album's genre", ids(1, 3, 2), model.songs!!.map { it.id })
        assertEquals(ids(1, 3, 2, 4, 7), model.songsBy(uid(40)).map { it.id })
        assertEquals(ids(2), model.songsBy(uid(42)).map { it.id })
        assertTrue(server.calls.isEmpty())
    }

    @Test
    fun theDownloadedFilterKeepsWhatIsPlayableHereAlongsideGenre() = runBlocking {
        val replica = library()
        // Weird Fishes (2) is on the device, so In Rainbows, Radiohead and Guest are playable here.
        val here = ids(2, 50, 40, 42).toSet()
        suspend fun albums(filter: MusicRows.Filter) =
            rows(replica) { db, me -> MusicRows.albums(db, me, filter).first.map { it.id } }
        assertEquals(ids(50), albums(MusicRows.Filter(onDevice = here)))
        assertEquals(
            1,
            rows(replica) { db, me ->
                MusicRows.countAlbums(db, me, MusicRows.Filter(onDevice = here))
            },
        )
        assertEquals(
            ids(42, 40),
            rows(replica) { db, me ->
                MusicRows.artists(db, me, MusicRows.Filter(onDevice = here)).first.map { it.id }
            },
        )
        assertEquals(
            ids(2),
            rows(replica) { db, me ->
                MusicRows.songs(db, me, MusicRows.Filter(onDevice = here)).first.map { it.id }
            },
        )
        assertEquals(ids(50), albums(MusicRows.Filter(genreId = uid(6), onDevice = here)))
        assertEquals(
            emptyList<String>(),
            albums(MusicRows.Filter(genreId = uid(5), onDevice = setOf(uid(52)))),
        )
        assertEquals(emptyList<String>(), albums(MusicRows.Filter(onDevice = emptySet())))
        assertEquals("off, every album", 5, albums(MusicRows.Filter()).size)
    }

    /** In Rainbows (50), The Beatles (41) and Come Together (5, on Abbey Road) starred. */
    @Test
    fun favoritesKeepOnlyWhatWasStarredItselfAndTheTotalCountsBeforeAnyFilter() = runBlocking {
        val replica = library { db ->
            for (item in listOf(50, 41, 5)) db.execute(
                "INSERT INTO favorite VALUES (?, ?, ?)",
                idBytes(1),
                idBytes(item),
                1_800_000_000_000,
            )
        }
        val starred = MusicRows.Filter(favorites = true)
        assertEquals(
            "not Abbey Road for its starred song",
            ids(50),
            rows(replica) { db, me -> MusicRows.albums(db, me, starred).first.map { it.id } },
        )
        assertEquals(
            "not Radiohead for its starred album",
            ids(41),
            rows(replica) { db, me -> MusicRows.artists(db, me, starred).first.map { it.id } },
        )
        assertEquals(
            "not In Rainbows' songs",
            ids(5),
            rows(replica) { db, me -> MusicRows.songs(db, me, starred).first.map { it.id } },
        )
        assertEquals(
            ids(50),
            rows(replica) { db, me ->
                MusicRows.albums(db, me, starred.copy(genreId = uid(6))).first.map { it.id }
            },
        )
        val model = model(replica)
        model.loadAlbums()
        model.loadArtists()
        model.loadSongs()
        assertEquals(listOf(5, 3, 7), listOf(model.albumTotal, model.artistTotal, model.songTotal))
    }

    @Test
    fun aSearchFindsPrefixMatchesFirst() = runBlocking {
        val replica = library { it.album(55, "Rainbow Road", artist = 41, year = 2020) }
        assertEquals(
            ids(55, 50),
            rows(replica) { db, me ->
                MusicRows.albums(db, me, MusicRows.Filter(query = "rainbow", limit = 20))
                    .first
                    .map { it.id }
            },
        )
        assertEquals(
            emptyList<String>(),
            rows(replica) { db, me ->
                MusicRows.artists(db, me, MusicRows.Filter(query = "rainbow", limit = 20)).first
            },
        )
        assertEquals(
            "none starts with e; by title, to the limit",
            ids(1, 5),
            rows(replica) { db, me ->
                MusicRows.songs(db, me, MusicRows.Filter(query = "e", limit = 2)).first.map {
                    it.id
                }
            },
        )
    }

    @Test
    fun aLinkFindsOnlyAnAlbumTheProfileSees() = runBlocking {
        val replica = library()
        assertTrue(model(replica).hasAlbum(uid(50)))
        assertFalse(model(replica).hasAlbum(uid(9)))
        assertFalse(
            "a kid does not see one of only explicit songs",
            model(replica, profile = 3).hasAlbum(uid(53)),
        )
    }

    @Test
    fun anUnknownAlbumOrArtistIsNotFound() = runBlocking {
        val model = model(library())
        assertNull(model.album(uid(9)))
        assertEquals("not found", model.error)
        assertNull(model.artist(uid(50)))
        assertEquals("not found", model.error)
        assertTrue("found missing before asking for Popular", server.calls.isEmpty())
    }

    @Test
    fun albumsLoadOnceAndAnUnreadableReplicaIsNamed() = runBlocking {
        val replica = library()
        val model = model(replica)
        model.loadAlbums()
        replica.write { it.album(55, "Rainbow Road", artist = 41) }
        model.loadAlbums()
        assertEquals("kept", 5, model.albums!!.size)
        replica.write { it.execute("DROP VIEW music_artist") }
        model.loadArtists()
        assertNotNull(model.error)
        assertNull(model.artists)
    }

    @Test
    fun theGenresAreThoseOfMusicLibrariesOnceEachByName() = runBlocking {
        val replica = library { db ->
            db.library(1, "movies")
            db.item(20, "movie", "Dune", genres = listOf(9 to "Science Fiction"))
        }
        assertEquals(listOf("Alternative", "Rock"), model(replica).genres().map { it.name })
    }

    @Test
    fun aListIsReadAgainOnlyForAnotherGenreOrSortAndPopularAsksTheServer() = runBlocking {
        val replica = library()
        val model = model(replica)
        model.loadAlbums(genreId = uid(5))
        replica.write { it.genre(5, "Alternative", on = 52) }
        model.loadAlbums(genreId = uid(5))
        assertEquals(ids(50), model.albums!!.map { it.id })
        model.loadAlbums()
        assertEquals(5, model.albums!!.size)

        server.on("GET /music/songs", body = Json.page(MusicJson.song("1")))
        model.loadSongs(SongSort.Popular, genreId = uid(6))
        model.loadSongs(SongSort.Popular, genreId = uid(6))
        val query = server.called("GET /music/songs").single().query!!
        assertTrue(query, query.contains("sort=popular") && query.contains("genreId=${uid(6)}"))
        assertEquals(listOf("1"), model.songs!!.map { it.id })
        model.loadSongs(SongSort.Added, genreId = uid(6))
        assertEquals("newest first, then by id", ids(3, 2, 1), model.songs!!.map { it.id })
        assertEquals(1, server.called("GET /music/songs").size)
    }

    @Test
    fun aGenreCountsAgainstTheWholeListLastRead() = runBlocking {
        val model = model(library())
        model.loadAlbums()
        model.loadAlbums(genreId = uid(5))
        assertEquals(ids(50), model.albums?.map { it.id })
        assertEquals(5, model.albumTotal)
        model.loadSongs(genreId = uid(6))
        assertNull(model.songTotal)
    }

    @Test
    fun aWatchChangeElsewhereReadsEachListAgain() = runBlocking {
        val replica = library()
        val model = model(replica)
        for (watched in listOf(0, 0)) {
            model.loadAlbums(watched = watched)
            model.loadArtists(watched = watched)
            model.loadSongs(watched = watched)
        }
        replica.write { db ->
            db.artist(45, "Zoo")
            db.album(55, "Zoo Album", artist = 45)
            db.song(8, "Zoo Song", album = 55)
        }
        model.loadAlbums(watched = 1)
        model.loadArtists(watched = 1)
        model.loadSongs(watched = 1)
        assertEquals(
            listOf(6, 4, 8),
            listOf(model.albums!!.size, model.artists!!.size, model.songs!!.size),
        )
    }

    private val flac =
        AudioDetails(
            AudioSource(
                lossless = true,
                codec = "flac",
                bitrate = 2_116_000,
                sampleRateHz = 96_000,
                bitDepth = 24,
                channels = 2,
                sizeBytes = 67_400_000,
            ),
            AudioDelivered(Verdict.direct_play, "flac", lossless = true, bitrate = 2_116_000),
        )

    @Test
    fun theDetailsPanelReadsTheSourceThenWhatIsDelivered() {
        assertEquals(
            listOf(
                "Source" to
                    listOf(
                        DetailRow("Format", "FLAC", lossless = true),
                        DetailRow("Bitrate", "2.1 Mb/s"),
                        DetailRow("Sample rate", "96 kHz"),
                        DetailRow("Bit depth", "24-bit"),
                        DetailRow("Channels", "Stereo"),
                        DetailRow("Size", "67.4 MB"),
                    ),
                "Delivered" to
                    listOf(
                        DetailRow("Playback", "Direct play", success = true),
                        DetailRow("Codec", "FLAC"),
                        DetailRow("Bitrate", "2.1 Mb/s"),
                    ),
            ),
            Format.audioDetails(flac),
        )
        assertEquals("PCM", Format.codec("pcm_s16le"))
        assertEquals("3:48", Format.length(228_000))
    }

    @Test
    fun aRowWithNoValueIsLeftOut() {
        val bare =
            AudioDetails(
                AudioSource(lossless = false, codec = "mp3", sampleRateHz = 44_100, channels = 1),
                AudioDelivered(Verdict.remux, "mp3", lossless = false),
            )
        assertEquals(
            listOf(
                "Source" to
                    listOf(
                        DetailRow("Format", "MP3"),
                        DetailRow("Sample rate", "44.1 kHz"),
                        DetailRow("Channels", "Mono"),
                    ),
                "Delivered" to
                    listOf(
                        DetailRow("Playback", "Remux", success = true),
                        DetailRow("Codec", "MP3"),
                    ),
            ),
            Format.audioDetails(bare),
        )
    }

    @Test
    fun aTranscodeDeliversItsOwnCodecAndBitrateAsACaution() {
        val transcode =
            flac.copy(
                source = flac.source.copy(channels = 6),
                delivered = AudioDelivered(Verdict.audio_transcode, "aac", false, 256_000),
            )
        val (source, delivered) = Format.audioDetails(transcode).map { it.second }
        assertEquals(DetailRow("Channels", "6 channels"), source[4])
        assertEquals(
            listOf(
                DetailRow("Playback", "Audio transcode", success = false),
                DetailRow("Codec", "AAC"),
                DetailRow("Bitrate", "256 kb/s"),
            ),
            delivered,
        )
    }
}
