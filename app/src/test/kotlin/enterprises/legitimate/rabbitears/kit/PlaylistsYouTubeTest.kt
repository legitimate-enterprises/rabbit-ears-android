package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.infrastructure.Serializer
import enterprises.legitimate.rabbitears.api.models.YouTubeVideo
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeTest {
    private val server = FakeServer()
    private val model = YouTubeModel(server.api(), "1")

    private fun video(id: String) =
        """{"id":$id,"libraryId":"2","channelId":"30","channelTitle":"Workbench Weekly",""" +
            """"title":"Video $id","watched":false,"positionMs":0,"addedAt":"${Json.T}",""" +
            """"durationMs":2520000,"publishedOn":"2026-11-05"}"""

    private val channel =
        """{"id":"30","libraryId":"2","title":"Workbench Weekly","videoCount":214,""" +
            """"unwatchedCount":12,"addedAt":"${Json.T}","lastVideoOn":"2026-11-14"}"""

    @Test
    fun unwatchedNewestAsksTheServerForBoth() = runBlocking {
        server.on("GET /youtube/videos", body = Json.page(video("1")))
        assertEquals(1, model.videos(VideoSort.Newest, unwatched = true).size)
        val query = server.calls.single().query!!
        assertTrue(query.contains("unwatched=true") && query.contains("sort=newest"))
    }

    @Test
    fun inProgressAChannelAndRecentlyPlayedAskTheServer() = runBlocking {
        server.on("GET /youtube/videos", body = Json.page(video("1")))
        model.videos(VideoSort.Played, inProgress = true, channelId = "30")
        val query = server.calls.single().query!!
        assertTrue(
            query,
            query.contains("inProgress=true") &&
                query.contains("channelId=30") &&
                query.contains("sort=played") &&
                !query.contains("unwatched"),
        )
    }

    @Test
    fun channelsSortByTitleOrTheirLatestVideo() = runBlocking {
        server.on("GET /youtube/channels", body = Json.page(channel))
        model.loadChannels(ChannelSort.Latest)
        model.loadChannels()
        val sorts = server.calls.map { it.query!! }
        assertTrue(
            sorts.toString(),
            sorts[0].contains("sort=latest") && sorts[1].contains("sort=title"),
        )
    }

    @Test
    fun aSearchAsksTheServerForTitlesNewestFirst() = runBlocking {
        server.on("GET /youtube/videos", body = Json.page(video("1")))
        assertEquals(emptyList<String>(), model.search("   ").map { it.id })
        assertTrue("a blank search asks nothing", server.calls.isEmpty())
        assertEquals(listOf("1"), model.search("  lathe tools ").map { it.id })
        val query = server.calls.single().query!!
        assertTrue(query, query.contains("q=lathe tools") && query.contains("sort=newest"))
        model.search("x".repeat(250))
        assertTrue(server.calls.last().query!!.contains("q=" + "x".repeat(200) + "&"))
    }

    @Test
    fun newFromChannelsIsTheTwentyNewestUnwatched() = runBlocking {
        server.on("GET /youtube/videos", body = Json.page(video("1")))
        assertEquals(1, model.newFromChannels().size)
        val query = server.calls.single().query!!
        assertTrue(
            query.contains("unwatched=true") &&
                query.contains("sort=newest") &&
                query.contains("limit=20"),
        )
    }

    @Test
    fun inProgressAsksTheServerForLatestPlayed() = runBlocking {
        server.on("GET /youtube/videos", body = Json.page(video("1")))
        assertEquals(1, model.inProgress().size)
        val query = server.calls.single().query!!
        assertTrue(query.contains("inProgress=true") && query.contains("sort=played"))
    }

    @Test
    fun aChannelReadsItsVideos() = runBlocking {
        server.on("GET /youtube/channels/30", body = channel)
        server.on("GET /youtube/videos", body = Json.page(video("1"), video("2")))
        val detail = model.channel("30")!!
        assertEquals(2, detail.videos.size)
        assertEquals(
            listOf("214 videos", "12 unwatched", "Last video today"),
            Format.channelParts(detail.channel, LocalDate.of(2026, 11, 14)),
        )
    }

    @Test
    fun markAllWatchedWritesTheChannelsState() = runBlocking {
        server.on("PUT /profiles/1/youtube/channels/30/watch-state", 204)
        assertTrue(model.setWatched("30", true))
        assertTrue(server.calls.single().body.contains(""""watched":true"""))
    }

    @Test
    fun dismissForgetsWhereAVideoResumes() = runBlocking {
        val started =
            Serializer.kotlinxSerializationJson.decodeFromString(
                YouTubeVideo.serializer(),
                video("1").replace(""""positionMs":0""", """"positionMs":630000"""),
            )
        server.on("DELETE /profiles/1/watch-state/1/position", 204)
        assertTrue(model.dismiss(started))
        assertEquals("DELETE /profiles/1/watch-state/1/position", server.calls.single().route)
        server.error("DELETE /profiles/1/watch-state/1/position", 404, "not_found")
        assertFalse(model.dismiss(started))
    }

    @Test
    fun forKidsIsSetOnTheChannel() = runBlocking {
        server.on(
            "PUT /youtube/channels/30/for-kids",
            body = channel.dropLast(1) + ""","forKids":true}""",
        )
        assertTrue(model.setForKids("30", true))
        assertTrue(server.calls.single().body.contains(""""forKids":true"""))
        server.error("PUT /youtube/channels/30/for-kids", 403, "forbidden")
        assertFalse(model.setForKids("30", false))
        assertEquals("forbidden", model.error)
    }

    @Test
    fun aVideoBarIsItsWatchedFractionOnlyWhilePlayResumes() {
        fun decoded(json: String) =
            Serializer.kotlinxSerializationJson.decodeFromString(YouTubeVideo.serializer(), json)
        val unstarted = decoded(video("1"))
        val started = decoded(video("1").replace(""""positionMs":0""", """"positionMs":630000"""))
        val unknownLength = decoded(video("1").replace(""","durationMs":2520000""", ""))
        assertNull(unstarted.resumeProgress())
        assertEquals(0.25, started.resumeProgress()!!, 1e-9)
        assertNull(unknownLength.resumeProgress())
    }

    @Test
    fun publishedReadsAsTheBoardsSayIt() {
        val today = LocalDate.of(2026, 11, 14)
        assertEquals("today", Format.published(today, today))
        assertEquals("yesterday", Format.published(today.minusDays(1), today))
        assertEquals("2 weeks ago", Format.published(today.minusDays(14), today))
        assertEquals("last month", Format.published(today.minusDays(40), today))
        assertEquals("42m", Format.minutes(2_520_000))
    }
}
