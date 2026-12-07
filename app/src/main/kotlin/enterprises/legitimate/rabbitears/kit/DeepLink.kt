package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.Account
import enterprises.legitimate.rabbitears.api.models.ItemKind
import enterprises.legitimate.rabbitears.kit.AppModel.Phase
import java.net.URI

/**
 * A `rabbit-ears://item/<id>` or `rabbit-ears://play/<id>` link, with `?profile=<id>` naming the
 * profile it is meant for. Any app or web page can send one, so it names a title and a profile and
 * nothing else.
 */
data class DeepLink(val itemId: String, val play: Boolean, val profileId: String? = null) {
    /** What to do with a held link as the app now stands. */
    sealed interface Step {
        /** Keep it until a profile is active and that profile's catalog has loaded. */
        data object Wait : Step

        /** Make [profile], the one the link is for, active in place of Who's watching. */
        data class Choose(val profile: Account) : Step

        data class Open(val itemId: String) : Step

        data class Play(val start: Start) : Step

        data object NotAvailable : Step
    }

    /**
     * [profiles] are Who's watching's; [catalog] is the active profile's once loaded, the titles it
     * may see. A link that says play but names a show or season opens it, as one that cannot play
     * now does.
     */
    fun step(
        phase: Phase,
        profiles: List<Account>,
        catalog: Catalog?,
        canPlay: (String) -> Boolean,
    ): Step {
        if (phase == Phase.ChoosingProfile)
            return profiles
                .firstOrNull { it.id == profileId && !it.hasPin }
                ?.let { Step.Choose(it) } ?: Step.Wait
        if (phase != Phase.Browsing || catalog == null) return Step.Wait
        val item = catalog.item(itemId) ?: return Step.NotAvailable
        if (!play || (item.kind != ItemKind.movie && item.kind != ItemKind.episode))
            return Step.Open(item.id)
        val start = catalog.start(item) ?: return Step.Open(item.id)
        return if (canPlay(start.itemId)) Step.Play(start) else Step.Open(item.id)
    }

    companion object {
        const val SCHEME = "rabbit-ears"

        private val ID = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

        /** The link [url] is, or null for anything else, malformed or not. */
        fun parse(url: String?): DeepLink? {
            val uri = runCatching { URI(url ?: return null) }.getOrNull() ?: return null
            if (!SCHEME.equals(uri.scheme, ignoreCase = true)) return null
            if (uri.rawUserInfo != null || uri.port != -1) return null
            val play =
                when (uri.host?.lowercase()) {
                    "item" -> false
                    "play" -> true
                    else -> return null
                }
            val itemId = id(uri.rawPath?.removePrefix("/")) ?: return null
            val profiles =
                uri.rawQuery?.split('&')?.filter { it.substringBefore('=') == "profile" }.orEmpty()
            if (profiles.size > 1) return null
            val profileId =
                profiles.firstOrNull()?.let { id(it.substringAfter('=')) ?: return null }
            return DeepLink(itemId, play, profileId)
        }

        private fun id(text: String?) = text?.lowercase()?.takeIf(ID::matches)
    }
}
