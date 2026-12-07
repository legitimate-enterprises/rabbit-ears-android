package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.infrastructure.Serializer
import enterprises.legitimate.rabbitears.api.models.Account
import enterprises.legitimate.rabbitears.api.models.Item
import enterprises.legitimate.rabbitears.api.models.WatchState
import enterprises.legitimate.rabbitears.kit.AppModel.Phase
import enterprises.legitimate.rabbitears.kit.DeepLink.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeepLinkTest {
    private val id = "0192f3a4-5b6c-7d8e-9f01-23456789abcd"
    private val other = "0192f3a4-5b6c-7d8e-9f01-23456789abce"

    @Test
    fun parsesItemAndPlayWithAnOptionalProfile() {
        val cases =
            mapOf(
                "rabbit-ears://item/$id" to DeepLink(id, play = false),
                "rabbit-ears://play/$id" to DeepLink(id, play = true),
                "rabbit-ears://item/${id.uppercase()}" to DeepLink(id, play = false),
                "rabbit-ears://Play/$id" to DeepLink(id, play = true),
                "rabbit-ears://play/$id?profile=$other" to DeepLink(id, true, other),
                "rabbit-ears://item/$id?profile=${other.uppercase()}" to DeepLink(id, false, other),
                "rabbit-ears://item/$id?from=web&profile=$other" to DeepLink(id, false, other),
                "rabbit-ears://item/$id?server=http://evil.example.com&token=x" to
                    DeepLink(id, play = false),
                "rabbit-ears://item/$id#top" to DeepLink(id, play = false),
            )
        cases.forEach { (url, link) -> assertEquals(url, link, DeepLink.parse(url)) }
    }

    @Test
    fun ignoresAnythingElse() {
        listOf(
                null,
                "",
                "::::",
                "rabbit-ears:",
                "rabbit-ears://",
                "rabbit-ears://item",
                "rabbit-ears://item/",
                "rabbit-ears://item/not-an-id",
                "rabbit-ears://item/${id}0",
                "rabbit-ears://item/$id/",
                "rabbit-ears://item/$id/extra",
                "rabbit-ears://item//$id",
                "rabbit-ears://item/%30192f3a4-5b6c-7d8e-9f01-23456789abcd",
                "rabbit-ears://item/../$id",
                "rabbit-ears://settings/$id",
                "rabbit-ears://preferences",
                "rabbit-ears:item/$id",
                "rabbit-ears:///item/$id",
                "rabbit-ears://user@item/$id",
                "rabbit-ears://item:80/$id",
                "rabbit-ears://item/$id?profile=",
                "rabbit-ears://item/$id?profile=bad",
                "rabbit-ears://item/$id?profile=$other&profile=$id",
                "https://item/$id",
                "rabbitears://item/$id",
                "intent://item/$id#Intent;scheme=rabbit-ears;end",
            )
            .forEach { assertNull(it, DeepLink.parse(it)) }
    }

    private fun item(json: String) =
        Serializer.kotlinxSerializationJson.decodeFromString(Item.serializer(), json)

    private fun account(json: String) =
        Serializer.kotlinxSerializationJson.decodeFromString(Account.serializer(), json)

    private fun watch(json: String) =
        Serializer.kotlinxSerializationJson.decodeFromString(WatchState.serializer(), json)

    private val catalog =
        Catalog(
            listOf(
                    Json.item("1", "movie"),
                    Json.item("10", "show"),
                    Json.item("11", "season", parent = 10, season = 1),
                    Json.item("101", "episode", parent = 11, season = 1, episode = 1),
                )
                .map(::item),
            listOf(watch(Json.watch(1, position = 60_000))),
            kids = listOf(item(Json.item("2", "movie", kids = true))),
        )

    private val avery = account(Json.account("\"a\"", "Avery"))
    private val robin = account(Json.account("\"r\"", "Robin", kind = "kid", hasPin = true))
    private val profiles = listOf(avery, robin)

    private fun step(
        link: DeepLink,
        phase: Phase = Phase.Browsing,
        catalog: Catalog? = this.catalog,
        canPlay: (String) -> Boolean = { true },
    ) = link.step(phase, profiles, catalog, canPlay)

    @Test
    fun waitsUntilAProfileIsActive() {
        listOf(
                Phase.Starting,
                Phase.Unreachable,
                Phase.SignedOut,
                Phase.ChoosingHousehold,
                Phase.ChoosingProfile,
            )
            .forEach { assertEquals(it.name, Step.Wait, step(DeepLink("1", true, "r"), it)) }
    }

    @Test
    fun choosesTheLinksProfileAtWhosWatchingOnlyWhenItHasNoPin() {
        val choosing = Phase.ChoosingProfile
        assertEquals(Step.Choose(avery), step(DeepLink("1", false, "a"), choosing))
        assertEquals(Step.Wait, step(DeepLink("1", false, "r"), choosing))
        assertEquals(Step.Wait, step(DeepLink("1", false, "elsewhere"), choosing))
        assertEquals(Step.Wait, step(DeepLink("1", false), choosing))
    }

    @Test
    fun waitsForTheProfilesCatalog() {
        assertEquals(Step.Wait, step(DeepLink("1", false), catalog = null))
    }

    @Test
    fun opensWhatTheProfileSeesUnderTheProfileActiveWhateverTheLinkNames() {
        listOf("1", "2", "10", "11", "101").forEach {
            assertEquals(Step.Open(it), step(DeepLink(it, false, "r")))
        }
    }

    @Test
    fun aTitleTheProfileDoesNotSeeIsNotAvailable() {
        assertEquals(Step.NotAvailable, step(DeepLink("3", false)))
        assertEquals(Step.NotAvailable, step(DeepLink("3", true)))
        assertEquals(Step.NotAvailable, step(DeepLink("1", true), catalog = Catalog()))
    }

    @Test
    fun theItemDecidesWhetherPlayPlays() {
        assertEquals(Step.Play(Start("1", 60_000)), step(DeepLink("1", true)))
        assertEquals(Step.Play(Start("101", 0)), step(DeepLink("101", true)))
        assertEquals(Step.Open("10"), step(DeepLink("10", true)))
        assertEquals(Step.Open("11"), step(DeepLink("11", true)))
    }

    @Test
    fun whatCannotPlayNowOpensItsDetails() {
        assertEquals(Step.Open("1"), step(DeepLink("1", true), canPlay = { it != "1" }))
    }
}
