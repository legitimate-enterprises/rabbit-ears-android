package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.infrastructure.Serializer
import enterprises.legitimate.rabbitears.api.models.Playlist
import enterprises.legitimate.rabbitears.api.models.PlaylistKind
import enterprises.legitimate.rabbitears.api.models.SmartCondition
import enterprises.legitimate.rabbitears.api.models.SmartField
import enterprises.legitimate.rabbitears.api.models.SmartGroup
import enterprises.legitimate.rabbitears.api.models.SmartMatch
import enterprises.legitimate.rabbitears.api.models.SmartOperator
import enterprises.legitimate.rabbitears.api.models.SmartOrder
import enterprises.legitimate.rabbitears.api.models.SmartRules
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SmartRulesTest {
    private lateinit var synced: SyncedReplica
    private val server
        get() = synced.server

    private lateinit var playlists: PlaylistsModel

    /** How the server answers a playlist's rules put, whatever its id. */
    private var rules = 200 to RULES

    /** The profile is uid(1); the server accepts each replayed action. */
    @Before
    fun setUp() = runBlocking {
        synced = SyncedReplica.open { db -> db.account(1, "Avery") }
        playlists = synced.playlists()
        server.respond = { request ->
            val path = request.url.encodedPath
            when {
                path.endsWith("/sync/actions") ->
                    ActionQueueCase.answer(
                        ActionQueueCase.decode(
                            Buffer().also { request.body!!.writeTo(it) }.readUtf8(),
                        ),
                    )
                request.method == "PUT" && path.endsWith("/rules") && "/playlists/" in path -> rules
                else -> null
            }
        }
    }

    @After fun tearDown() = runBlocking { synced.remove() }

    /** The actions replayed, in order, as `operationId path` and their bodies. */
    private fun replayed() =
        server.called("POST /sync/actions").flatMap { ActionQueueCase.decode(it.body).actions }

    private fun playlist(json: String) =
        Serializer.kotlinxSerializationJson.decodeFromString(Playlist.serializer(), json)

    /** "Rainy" titles from before 1990, or any unwatched one. */
    private fun rainy(kind: PlaylistKind = PlaylistKind.movies) =
        SmartDraft(kind).apply {
            name = " Rainy "
            match = SmartMatch.any
            setValue(0, 0, " Rain ")
            setOperator(0, 0, SmartOperator.contains)
            addCondition(0)
            setField(0, 1, SmartField.year)
            setOperator(0, 1, SmartOperator.lt)
            setValue(0, 1, "1990")
            setMatch(0, SmartMatch.all)
        }

    @Test
    fun eachKindOffersItsOwnFields() {
        val movies = SmartCatalog.fields(PlaylistKind.movies)
        assertTrue(SmartField.director in movies && SmartField.watched in movies)
        assertFalse(SmartField.show in movies || SmartField.artist in movies)
        val tv = SmartCatalog.fields(PlaylistKind.tv)
        assertTrue(SmartField.show in tv && SmartField.season in tv && SmartField.episode in tv)
        assertFalse(SmartField.director in tv)
        val music = SmartCatalog.fields(PlaylistKind.music)
        assertTrue(SmartField.album in music && SmartField.lossless in music)
        assertFalse(SmartField.watched in music || SmartField.contentRating in music)
    }

    @Test
    fun eachTypeOffersItsOperatorsWithTheirLabels() {
        assertEquals(
            listOf("is", "is not", "contains", "does not contain", "starts with", "ends with"),
            SmartCatalog.operators(SmartField.title).map {
                SmartCatalog.label(it, SmartField.title)
            },
        )
        assertEquals(
            listOf("=", "≠", "less than", "at most", "more than", "at least"),
            SmartCatalog.operators(SmartField.year).map { SmartCatalog.label(it, SmartField.year) },
        )
        assertEquals(
            listOf("Yes", "No"),
            SmartCatalog.operators(SmartField.hdr).map { SmartCatalog.label(it, SmartField.hdr) },
        )
        assertEquals("min", SmartCatalog.unit(SmartField.runtime))
        assertEquals("s", SmartCatalog.unit(SmartField.duration))
        assertNull(SmartCatalog.unit(SmartField.year))
    }

    @Test
    fun changingAFieldResetsTheOperatorAndClearsAValueOfTheWrongType() {
        val draft = SmartDraft(PlaylistKind.movies)
        draft.setOperator(0, 0, SmartOperator.endsWith)
        draft.setValue(0, 0, "Harbor")
        draft.setField(0, 0, SmartField.cast)
        assertEquals(SmartOperator.`is`, draft.groups[0].conditions[0].operator)
        assertEquals("Harbor", draft.groups[0].conditions[0].value)
        draft.setField(0, 0, SmartField.runtime)
        assertEquals(SmartOperator.`is`, draft.groups[0].conditions[0].operator)
        assertEquals("", draft.groups[0].conditions[0].value)
        draft.setValue(0, 0, "90")
        draft.setOperator(0, 0, SmartOperator.ge)
        draft.setField(0, 0, SmartField.year)
        assertEquals(SmartOperator.`is`, draft.groups[0].conditions[0].operator)
        assertEquals("90", draft.groups[0].conditions[0].value)
        draft.setField(0, 0, SmartField.uhd)
        assertEquals(SmartOperator.isTrue, draft.groups[0].conditions[0].operator)
        assertEquals("", draft.groups[0].conditions[0].value)
    }

    @Test
    fun anotherKindReplacesTheFieldsItLacks() {
        val draft = SmartDraft(PlaylistKind.movies)
        draft.setField(0, 0, SmartField.director)
        draft.setValue(0, 0, "Varda")
        draft.addCondition(0)
        draft.setField(0, 1, SmartField.year)
        draft.choose(PlaylistKind.music)
        assertEquals(SmartField.title, draft.groups[0].conditions[0].field)
        assertEquals("Varda", draft.groups[0].conditions[0].value)
        assertEquals(SmartField.year, draft.groups[0].conditions[1].field)
    }

    @Test
    fun conditionsAndGroupsComeAndGoAndTheLastStays() {
        val draft = SmartDraft(PlaylistKind.tv)
        draft.addGroup()
        draft.addCondition(1)
        assertEquals(listOf(1, 2), draft.groups.map { it.conditions.size })
        draft.remove(1, 0)
        draft.remove(1, 0)
        assertEquals(1, draft.groups.size)
        assertFalse(draft.removable)
        draft.remove(0, 0)
        assertEquals(1, draft.groups.single().conditions.size)
    }

    @Test
    fun theFootnoteShowsOnlyWithAPersonalField() {
        val draft = SmartDraft(PlaylistKind.music)
        assertFalse(draft.personal)
        draft.setField(0, 0, SmartField.playCount)
        assertTrue(draft.personal)
    }

    @Test
    fun blankTextAndAFractionAreRefusedOnTheirRows() {
        val draft = rainy()
        draft.setValue(0, 0, "  ")
        draft.setValue(0, 1, "19.5")
        draft.addCondition(0)
        draft.setField(0, 2, SmartField.hdr)
        assertFalse(draft.validate())
        assertEquals(setOf(0 to 0, 0 to 1), draft.errors.keys)
        draft.setValue(0, 0, "Rain")
        draft.setValue(0, 1, "-3")
        draft.name = " "
        assertFalse(draft.validate())
        assertTrue(draft.errors.isEmpty())
        assertTrue(draft.nameError != null)
    }

    @Test
    fun theBodyCarriesTrimmedTextIntegersAndNoValueForBooleans() {
        val draft = rainy()
        draft.addGroup()
        draft.setField(1, 0, SmartField.watched)
        draft.setOperator(1, 0, SmartOperator.isFalse)
        assertTrue(draft.validate())
        assertEquals(
            SmartRules(
                SmartMatch.any,
                listOf(
                    SmartGroup(
                        SmartMatch.all,
                        listOf(
                            SmartCondition(SmartField.title, SmartOperator.contains, text = "Rain"),
                            SmartCondition(SmartField.year, SmartOperator.lt, number = 1990),
                        ),
                    ),
                    SmartGroup(
                        SmartMatch.all,
                        listOf(SmartCondition(SmartField.watched, SmartOperator.isFalse)),
                    ),
                ),
                SmartOrder(null, false, null, null),
            ),
            draft.rules(),
        )
    }

    @Test
    fun savedRulesReadBackIntoTheDraft() = runBlocking {
        server.on(
            "GET /profiles/${uid(1)}/playlists/5/rules",
            body =
                """{"match":"all","groups":[{"match":"any","conditions":[""" +
                    """{"field":"runtime","operator":"le","number":95},""" +
                    """{"field":"hdr","operator":"isTrue"}]}]}""",
        )
        val draft = playlists.draft("5", PlaylistKind.movies, "Short")!!
        assertEquals("Short", draft.name)
        assertEquals(PlaylistKind.movies, draft.kind)
        assertEquals(SmartMatch.any, draft.groups[0].match)
        assertEquals("95", draft.groups[0].conditions[0].value)
        assertEquals(SmartOperator.isTrue, draft.groups[0].conditions[1].operator)
    }

    @Test
    fun theServersDayCountingMusicRulesSaveBackAsNumbers() = runBlocking {
        server.on(
            "GET /profiles/${uid(1)}/playlists/5/rules",
            body =
                """{"match":"all","groups":[{"match":"all","conditions":[""" +
                    """{"field":"added","operator":"le","number":30}]}],""" +
                    """"order":{"field":"added","limit":100}}""",
        )
        val draft = playlists.draft("5", PlaylistKind.music, "New to the library")!!
        assertEquals("Added", SmartCatalog.label(SmartField.added))
        assertEquals("days", SmartCatalog.unit(SmartField.added))
        assertTrue(draft.validate())
        assertEquals(
            SmartCondition(SmartField.added, SmartOperator.le, number = 30),
            draft.rules().groups[0].conditions[0],
        )
        assertEquals(SmartOrder(SmartField.added, false, 100), draft.rules().order)
    }

    @Test
    fun theOrderOffersTheKindsNumberFieldsAndSendsTheUsualOrderByDefault() {
        val draft = SmartDraft(PlaylistKind.movies, "Any").apply { setValue(0, 0, "x") }
        assertEquals(
            listOf(SmartField.year, SmartField.runtime, SmartField.playCount),
            draft.orderFields,
        )
        assertTrue(SmartField.added in SmartDraft(PlaylistKind.music).orderFields)
        assertTrue(draft.validate())
        assertEquals(SmartOrder(null, false, null, null), draft.rules().order)
    }

    @Test
    fun aChosenFieldSendsItsDirectionAndTheLimit() {
        val draft = SmartDraft(PlaylistKind.movies, "Any").apply { setValue(0, 0, "x") }
        draft.sortBy(SmartField.year)
        draft.descending = true
        draft.limit = " 25 "
        assertTrue(draft.validate())
        assertEquals(SmartOrder(SmartField.year, true, 25, null), draft.rules().order)
        draft.sortBy(null)
        assertEquals(SmartOrder(null, false, 25, null), draft.rules().order)
    }

    @Test
    fun directionsReadByWhetherTheFieldCountsDaysAgo() {
        val draft = SmartDraft(PlaylistKind.music)
        draft.sortBy(SmartField.year)
        assertEquals("lowest first" to "highest first", draft.directions)
        draft.sortBy(SmartField.added)
        assertEquals("most recent first" to "least recent first", draft.directions)
    }

    @Test
    fun theLimitIsBlankOrAWholeNumberFromOneTo1000() {
        val draft = SmartDraft(PlaylistKind.movies, "Any").apply { setValue(0, 0, "x") }
        for (bad in listOf("0", "1001", "2.5", "-3", "abc")) {
            draft.limit = bad
            assertFalse(bad, draft.validate())
            assertEquals(
                "Enter a whole number from 1 to 1000, or leave it blank.",
                draft.orderError,
            )
        }
        for (good in listOf("", " ", "1", "1000")) {
            draft.limit = good
            assertTrue(good, draft.validate())
            assertNull(draft.orderError)
        }
    }

    @Test
    fun aKindWithoutTheOrderFieldClearsItAndTheServersOrderIsSentBack() {
        val read =
            SmartRules(
                SmartMatch.all,
                listOf(
                    SmartGroup(
                        SmartMatch.all,
                        listOf(SmartCondition(SmartField.title, SmartOperator.`is`, text = "x")),
                    ),
                ),
                SmartOrder(SmartField.season, true, 10, 90),
            )
        val draft = SmartDraft(PlaylistKind.tv, "t", read)
        assertEquals(SmartOrder(SmartField.season, true, 10, 90), draft.rules().order)
        draft.choose(PlaylistKind.movies)
        assertNull(draft.orderField)
        assertEquals(SmartOrder(null, false, 10, 90), draft.rules().order)
    }

    @Test
    fun anOrderRefusalLandsOnTheOrder() = runBlocking {
        val draft = SmartDraft(PlaylistKind.movies)
        draft.submit {
            throw ApiError(400, "invalid", "Bad.", fields = mapOf("order.limit" to "Too many."))
        }
        assertEquals("Too many.", draft.orderError)
    }

    @Test
    fun rulesHoldAtMostTwentyGroupsAndFiftyConditions() {
        val draft = SmartDraft(PlaylistKind.movies)
        repeat(19) { draft.addGroup() }
        assertFalse(draft.canAddGroup)
        draft.addGroup()
        assertEquals(20, draft.groups.size)
        repeat(30) { draft.addCondition(0) }
        assertFalse(draft.canAddCondition)
        draft.addCondition(1)
        assertEquals(50, draft.groups.sumOf { it.conditions.size })
    }

    @Test
    fun theNewListDialogsSmartSwitchCarriesTheNameIntoTheRulesOnlineOnly() = runBlocking {
        assertNull(SmartDraft.next("Rainy", PlaylistKind.tv, smart = false, offline = false))
        assertNull(SmartDraft.next("Rainy", PlaylistKind.tv, smart = true, offline = true))
        val draft = SmartDraft.next("Rainy", PlaylistKind.tv, smart = true, offline = false)!!
        assertEquals("Rainy", draft.name)
        assertEquals(PlaylistKind.tv, draft.kind)
        draft.setValue(0, 0, "Rain")
        val made = playlists.create(draft)!!
        val sent = replayed().single()
        assertEquals("createPlaylist", sent.operationId)
        val body = sent.body as JsonObject
        assertEquals(made.id, body["id"]?.jsonPrimitive?.content)
        assertEquals("Rainy", body["name"]?.jsonPrimitive?.content)
        assertEquals("tv", body["kind"]?.jsonPrimitive?.content)
    }

    @Test
    fun creatingSendsTheQueuedListThenPutsItsRules() = runBlocking {
        val made = playlists.create(rainy())!!
        assertEquals("Rainy", made.name)
        assertEquals(listOf(made.id), playlists.playlists.map { it.id })
        assertEquals(
            "the list is sent first, so the rules have one to land on",
            listOf("POST /sync/actions", "PUT /profiles/${uid(1)}/playlists/${made.id}/rules"),
            server.calls.map { it.route },
        )
        assertEquals(
            "movies",
            (replayed().single().body as JsonObject)["kind"]?.jsonPrimitive?.content,
        )
        assertTrue(server.calls.last().body.contains("\"Rain\""))
        assertEquals(emptyList<String>(), synced.queued())
    }

    @Test
    fun aListTheServerCannotTakeNowIsNotMadeAndPutsNoRules() = runBlocking {
        server.respond = { request ->
            if (request.url.encodedPath.endsWith("/sync/actions")) 503 to "" else null
        }
        val draft = rainy()
        assertNull(playlists.create(draft))
        assertTrue(playlists.playlists.isEmpty())
        assertTrue(server.calls.none { it.route.endsWith("/rules") })
        assertTrue(draft.error != null)
    }

    @Test
    fun refusedRulesDeleteTheListJustMadeAndLandOnTheirRows() = runBlocking {
        rules =
            400 to
                Json.refusal(
                    "groups.0.conditions.1.number" to "Too far back.",
                    "match" to "Pick all or any.",
                )
        val draft = rainy()
        assertNull(playlists.create(draft))
        val (made, deleted) = replayed()
        assertEquals(
            listOf("createPlaylist", "deletePlaylist"),
            listOf(made, deleted).map { it.operationId },
        )
        val id = (made.body as JsonObject)["id"]?.jsonPrimitive?.content
        assertEquals("the list just made", "${made.path}/$id", deleted.path)
        assertTrue(playlists.playlists.isEmpty())
        assertEquals(emptyList<String>(), synced.queued())
        assertEquals(mapOf((0 to 1) to "Too far back."), draft.errors)
        assertEquals("Pick all or any.", draft.error)
    }

    @Test
    fun aDraftThatFailsItsChecksSendsNothing() = runBlocking {
        val draft = rainy()
        draft.setValue(0, 1, "soon")
        assertNull(playlists.create(draft))
        assertTrue(server.calls.isEmpty())
    }

    @Test
    fun editingPutsTheRulesAndQueuesTheRename() = runBlocking {
        synced.replica.write { db ->
            db.playlist(5, "Rain")
            db.execute(
                "INSERT INTO smart_list(id, playlist_id, created_at) VALUES (?, ?, 0)",
                idBytes(90),
                idBytes(5),
            )
        }
        playlists.load()
        assertTrue(playlists.saveRules(uid(5), rainy()))
        assertEquals(
            listOf("PUT /profiles/${uid(1)}/playlists/${uid(5)}/rules"),
            server.calls.map { it.route },
        )
        assertEquals(
            listOf("replacePlaylist PUT /profiles/${uid(1)}/playlists/${uid(5)}"),
            synced.queued(),
        )
        assertEquals("Rainy", synced.lastBody()?.get("name")?.jsonPrimitive?.content)
        assertEquals("Rainy", playlists.playlists.single().name)
    }

    @Test
    fun aStationsUnlistedPlaylistTakesRulesAlone() = runBlocking {
        assertTrue(playlists.saveRules("12", rainy()))
        assertEquals(
            listOf("PUT /profiles/${uid(1)}/playlists/12/rules"),
            server.calls.map { it.route },
        )
        assertEquals(emptyList<String>(), synced.queued())
    }

    @Test
    fun aSmartPlaylistIsNotEditableAndNoPickerOffersIt() = runBlocking {
        synced.replica.write { db ->
            db.playlist(1, "A")
            db.playlist(2, "B")
            db.execute(
                "INSERT INTO smart_list(id, playlist_id, created_at) VALUES (?, ?, 0)",
                idBytes(90),
                idBytes(2),
            )
        }
        playlists.load()
        assertFalse(playlists.playlists[1].isEditable)
        assertTrue(playlists.playlists[1].editsRules)
        assertFalse(playlists.playlists[0].editsRules)
        assertEquals(listOf(uid(1)), playlists.editable(PlaylistKind.movies).map { it.id })
        val shared = playlist(Json.playlist("3", access = "write", smart = true))
        assertFalse(shared.isEditable || shared.editsRules)
    }

    @Test
    fun aKidMakesNoSmartPlaylist() = runBlocking {
        val kid = synced.playlists(adult = false)
        assertNull(kid.create(rainy()))
        assertTrue(server.calls.isEmpty())
    }

    private companion object {
        const val RULES =
            """{"match":"all","groups":[{"match":"all","conditions":[""" +
                """{"field":"title","operator":"contains","text":"Rain"}]}]}"""

        /**
         * What a newer server holds: a field, an operator, a match and an order this build lacks.
         */
        const val NEWER_RULES =
            """{"match":"most","groups":[{"match":"all","conditions":[""" +
                """{"field":"title","operator":"contains","text":"Rain"},""" +
                """{"field":"mood","operator":"vibes","text":"calm"}]}],""" +
                """"order":{"field":"mood","descending":false}}"""
    }

    @Test
    fun rulesHoldingWhatThisBuildLacksAreKeptAsLoadedAndNeverSaved() = runBlocking {
        server.on("GET /profiles/${uid(1)}/playlists/${uid(5)}/rules", body = NEWER_RULES)
        val draft = playlists.draft(uid(5), PlaylistKind.movies, "Rain")!!
        val unknown = SmartField.unknown_default_open_api
        assertEquals(SmartMatch.unknown_default_open_api, draft.match)
        assertEquals(unknown, draft.groups[0].conditions[1].field)
        assertEquals(SmartOperator.unknown_default_open_api, draft.groups[0].conditions[1].operator)
        assertEquals(unknown, draft.orderField)
        assertEquals(SmartDraft.UNSUPPORTED, draft.unsupported)

        draft.choose(PlaylistKind.tv)
        assertEquals(
            "a kind change does not replace it",
            unknown,
            draft.groups[0].conditions[1].field,
        )
        assertEquals(unknown, draft.orderField)

        assertFalse(playlists.saveRules(uid(5), draft))
        assertEquals(SmartDraft.UNSUPPORTED, draft.error)
        assertTrue("nothing is sent", server.calls.none { it.route.startsWith("PUT") })
        assertEquals(emptyList<String>(), synced.queued())
        try {
            draft.rules()
            org.junit.Assert.fail("built")
        } catch (_: IllegalStateException) {}
    }

    @Test
    fun aFieldThisBuildLacksHasNoLabelOperatorsOrRatingSuggestions() {
        val unknown = SmartField.unknown_default_open_api
        assertEquals("", SmartCatalog.label(unknown))
        assertEquals("", SmartCatalog.label(SmartOperator.unknown_default_open_api, unknown))
        assertEquals(emptyList<SmartOperator>(), SmartCatalog.operators(unknown))
        assertEquals(
            emptyList<SmartField>(),
            SmartCatalog.fields(PlaylistKind.unknown_default_open_api),
        )
        for (kind in listOf(PlaylistKind.tv, PlaylistKind.movies)) assertFalse(
            SmartCatalog.suggestions(SmartField.contentRating, kind)
                .contains("unknown_default_open_api"),
        )
    }
}
