package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.infrastructure.Serializer
import enterprises.legitimate.rabbitears.api.models.Credit
import enterprises.legitimate.rabbitears.api.models.MediaFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DetailHeaderTest {
    private fun media(vararg tracks: String) =
        MediaSummary(
            Serializer.kotlinxSerializationJson.decodeFromString(
                MediaFile.serializer(),
                """{"id":"1","itemId":"7","path":"/m/x.mkv","sizeBytes":1,
                "fileModifiedAt":"${Json.T}","createdAt":"${Json.T}","modifiedAt":"${Json.T}","chapters":[],
                "tracks":[${tracks.joinToString(",")}]}""",
            ),
        )

    private fun video(height: Int, hdr: String? = null) =
        """{"id":"v","streamIndex":0,"kind":"video","codec":"hevc","isDefault":true,"isForced":false,"width":${height * 16 / 9},"height":$height${hdr?.let { ""","hdrFormat":"$it"""" } ?: ""}}"""

    private fun audio(
        language: String?,
        channels: Int,
        profile: String? = null,
        codec: String = "eac3",
    ) =
        """{"id":"a","streamIndex":1,"kind":"audio","codec":"$codec","isDefault":true,"isForced":false,${language?.let { """"language":"$it",""" } ?: ""}"channels":$channels${profile?.let { ""","profile":"$it"""" } ?: ""}}"""

    private fun subtitle(language: String, index: Int) =
        """{"id":"s$index","streamIndex":${index + 2},"kind":"subtitle","codec":"subrip","isDefault":false,"isForced":false,"language":"$language"}"""

    private fun line(media: MediaSummary) = media.formatLine().map { it.icon to it.text }

    @Test
    fun formatLineHasEveryPartInOrder() {
        val m =
            media(
                video(2160, "dolby_vision"),
                audio("en", 8, "Dolby TrueHD + Dolby Atmos"),
                subtitle("en", 0),
                subtitle("es", 1),
                subtitle("en", 2),
            )
        assertEquals(
            listOf(
                FormatIcon.Resolution to "4K",
                FormatIcon.Hdr to "Dolby Vision",
                FormatIcon.Audio to "English · 7.1 · Atmos",
                FormatIcon.Subtitles to "English, Spanish",
            ),
            line(m),
        )
    }

    @Test
    fun formatLineDropsMissingParts() {
        assertEquals(
            listOf(FormatIcon.Resolution to "720p", FormatIcon.Audio to "French · Stereo"),
            line(media(video(720), audio("fr", 2))),
        )
        assertEquals(listOf(FormatIcon.Audio to "English · 5.1"), line(media(audio("en", 6))))
        assertTrue(line(media()).isEmpty())
    }

    @Test
    fun audioWithNoLanguageIsNamedByItsCodecNotUnknown() {
        assertEquals(
            listOf(FormatIcon.Audio to "AAC · Stereo"),
            line(media(audio("und", 2, codec = "aac"))),
        )
        assertEquals(
            listOf(FormatIcon.Audio to "AC3 · 5.1"),
            line(media(audio(null, 6, codec = "ac3"))),
        )
        val m = media(audio("und", 2, codec = "aac"))
        assertEquals("AAC · Stereo", m.label(m.defaultAudio!!))
    }

    private fun credit(person: String, name: String, job: String?) =
        Serializer.kotlinxSerializationJson.decodeFromString(
            Credit.serializer(),
            """{"personId":"$person","name":"$name"${job?.let { ""","job":"$it"""" } ?: ""}}""",
        )

    @Test
    fun crewMergesAPersonsJobsAtTheirFirstCredit() {
        val crew =
            mergeCrew(
                listOf(
                    credit("1", "Ann", "Director"),
                    credit("2", "Bo", "Producer"),
                    credit("1", "Ann", "Writer"),
                    credit("3", "Cy", null),
                    credit("2", "Bo", "Producer"),
                    credit("2", "Bo", "Editor"),
                ),
            )
        assertEquals(listOf("Ann", "Bo", "Cy"), crew.map { it.name })
        assertEquals(listOf("Director, Writer", "Producer, Editor", ""), crew.map { it.jobs })
        assertTrue(mergeCrew(emptyList()).isEmpty())
    }
}
