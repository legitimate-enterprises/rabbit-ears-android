package enterprises.legitimate.rabbitears.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import enterprises.legitimate.rabbitears.BuildConfig
import enterprises.legitimate.rabbitears.R
import enterprises.legitimate.rabbitears.api.models.HomeRowSetting
import enterprises.legitimate.rabbitears.api.models.SkipSeconds
import enterprises.legitimate.rabbitears.kit.AppError
import enterprises.legitimate.rabbitears.kit.Changelog
import enterprises.legitimate.rabbitears.kit.Format
import enterprises.legitimate.rabbitears.kit.HomeRows
import enterprises.legitimate.rabbitears.kit.Languages
import enterprises.legitimate.rabbitears.kit.ProfileColors
import enterprises.legitimate.rabbitears.kit.UP_NEXT_SECONDS
import enterprises.legitimate.rabbitears.kit.adminUrl
import enterprises.legitimate.rabbitears.kit.downloadExpansion
import enterprises.legitimate.rabbitears.kit.languageChoices
import enterprises.legitimate.rabbitears.kit.listLanguages
import enterprises.legitimate.rabbitears.kit.visiting
import enterprises.legitimate.rabbitears.ui.theme.Palette
import kotlinx.coroutines.launch

/** Preferences' sections, in the order the list shows them. */
enum class PreferenceSection(val title: String) {
    Browsing("Browsing"),
    Playback("Playback"),
    Downloads("Downloads"),
    ThisPhone("This phone"),
    ThisTv("This TV"),
    Household("Household"),
    Friends("Friends"),
    Account("Account");

    /** Friends is a route of its own; the rest are pages of Preferences. */
    val route: Route
        get() = if (this == Friends) Route.Friends else Route.Preferences(this)

    companion object {
        /**
         * A kid sets only their own playback; Downloads shows where the device keeps them. A
         * television has This TV in place of This phone, and neither Downloads, Friends nor
         * Account.
         */
        fun shown(downloads: Boolean, kid: Boolean, tv: Boolean = false) =
            when {
                kid -> listOf(Playback)
                tv -> listOf(Browsing, Playback, ThisTv, Household)
                else -> entries.filter { (it != Downloads || downloads) && it != ThisTv }
            }
    }
}

/** Account's rows, in the order the page shows them. */
enum class AccountRow(val title: String) {
    Password("Password"),
    Pin("PIN"),
    Leave("Leave this household"),
    Admin("Admin"),
    Delete("Delete account");

    companion object {
        /** A visiting adult may leave in place of setting a PIN; only an admin has Admin. */
        fun shown(visiting: Boolean, admin: Boolean) =
            listOfNotNull(Password, if (visiting) Leave else Pin, Admin.takeIf { admin }, Delete)

        fun summary(rows: List<AccountRow>) = rows.joinToString(", ") { it.title }
    }
}

/** The rows after the sections, in the order the list shows them; a kid has none. */
enum class FooterRow(val title: String) {
    WhatsNew("What’s new"),
    Troubleshooting("Troubleshooting");

    companion object {
        fun shown(kid: Boolean) = if (kid) emptyList() else entries
    }
}

/** A profile that never chose has Autoplay on and each skip at the server's default, 10. */
internal fun playbackSummary(autoplay: Boolean?, forward: SkipSeconds?, back: SkipSeconds?) =
    "Autoplay ${if (autoplay != false) "on" else "off"} · " +
        "${Format.skip(forward)} s ahead, ${Format.skip(back)} s back"

/** [homeRows] counts the rows shown. */
internal fun browsingSummary(hidden: Boolean, homeRows: Int) =
    "${if (hidden) "Kids’ content hidden" else "Kids’ content shown"} · " +
        Format.plural(homeRows, "Home row")

/** The list of sections, or one section's page. */
@Composable
fun Preferences(section: PreferenceSection?) {
    when (section) {
        null -> Sections()
        PreferenceSection.Browsing -> BrowsingPage()
        PreferenceSection.Playback -> PlaybackPage()
        PreferenceSection.Downloads -> DownloadsPage()
        PreferenceSection.ThisPhone,
        PreferenceSection.ThisTv -> ThisDevicePage(section)
        PreferenceSection.Household -> HouseholdPage()
        PreferenceSection.Friends -> Friends()
        PreferenceSection.Account -> AccountPage()
    }
}

/** The message of what [block] threw, or null once it succeeds. */
private suspend fun failure(block: suspend () -> Unit): String? = runCatching {
    block()
}
    .exceptionOrNull()
    ?.let { AppError.from(it).message }

@Composable
internal fun Page(title: String, error: String?, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        BackBar("Back")
        Text(title, style = MaterialTheme.typography.headlineMedium)
        error?.let { Text(it, color = Palette.accent) }
        content()
    }
}

@Composable
private fun Sections() {
    val nav = LocalNav.current
    val app = nav.app
    val profile = app.activeProfile ?: return
    val tv = LocalTv.current
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    val open = { s: PreferenceSection -> nav.open(s.route) }
    Page("Preferences", error) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Avatar(profile, 56.dp)
            Column {
                Text(profile.name, style = MaterialTheme.typography.titleMedium)
                if (profile.avatarUrl == null && !app.isKid && !tv)
                    Text("Color", color = Palette.secondary)
            }
        }
        // A Gravatar stands in for the color, which stays stored as it is.
        if (profile.avatarUrl == null && !app.isKid && !tv)
            Swatches(profile.color) {
                scope.launch { error = failure { app.setPreferences(profile, it, null) } }
            }
        Column {
            PreferenceSection.shown(nav.downloads != null, app.isKid, tv).forEach { s ->
                when (s) {
                    PreferenceSection.Browsing -> {
                        val rows = nav.homeRows
                        LaunchedEffect(rows, app.live.household) { rows.load() }
                        LinkRow(
                            s.title,
                            browsingSummary(
                                profile.hideKidsContent == true,
                                rows.rows.count {
                                    it.enabled &&
                                        it.kind != HomeRowSetting.Kind.unknown_default_open_api
                                },
                            ),
                        ) {
                            open(s)
                        }
                    }
                    PreferenceSection.Playback ->
                        LinkRow(
                            s.title,
                            playbackSummary(
                                profile.autoplay,
                                profile.skipForwardSeconds,
                                profile.skipBackSeconds,
                            ),
                        ) {
                            open(s)
                        }
                    PreferenceSection.Downloads ->
                        nav.downloads?.store?.let { store ->
                            val titles =
                                store.requests(profile.id).flatMap { it.titles }.distinct().size
                            LinkRow(
                                s.title,
                                "${Format.plural(titles, "title")} · " +
                                    "${Format.bytes(store.usedBytes)} used",
                            ) {
                                open(s)
                            }
                        }
                    PreferenceSection.ThisPhone,
                    PreferenceSection.ThisTv ->
                        LinkRow(
                            s.title,
                            "Remember profile ${if (app.profileMemory.remember) "on" else "off"}",
                        ) {
                            open(s)
                        }
                    PreferenceSection.Household -> HouseholdEntry()
                    PreferenceSection.Friends -> FriendsEntry()
                    PreferenceSection.Account ->
                        LinkRow(
                            s.title,
                            AccountRow.summary(
                                AccountRow.shown(app.visiting, app.adminUrl != null),
                            ),
                        ) {
                            open(s)
                        }
                }
            }
        }
        FooterRow.shown(app.isKid)
            .takeIf { it.isNotEmpty() }
            ?.let { rows ->
                Column {
                    rows.forEach { row ->
                        when (row) {
                            FooterRow.WhatsNew ->
                                LinkRow(
                                    row.title,
                                    null,
                                    { Text(BuildConfig.VERSION_NAME, color = Palette.secondary) },
                                ) {
                                    nav.open(Route.WhatsNew)
                                }
                            FooterRow.Troubleshooting ->
                                LinkRow(row.title, null) { nav.open(Route.Troubleshooting) }
                        }
                    }
                }
            }
    }
}

/** The bundled changelog, newest first; the newest entry is brighter than the rest. */
@Composable
fun WhatsNew() {
    val context = LocalContext.current
    val entries = remember { Changelog.read { context.assets.open(Changelog.ASSET) } }
    Page("What’s new", null) {
        if (entries.isEmpty()) Text("Nothing here yet.", color = Palette.secondary)
        entries.forEachIndexed { index, entry ->
            val color = if (index == 0) Palette.text else Palette.secondary
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    Changelog.day(entry.date),
                    color = Palette.secondary,
                    style = MaterialTheme.typography.bodyMedium,
                )
                entry.changes.forEach {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("•", color = color)
                        Text(it, color = color)
                    }
                }
            }
        }
    }
}

/**
 * The title of the [LinkRow] a television last opened a screen from, for each screen the rows are
 * on, so the row takes focus back when its screen shows again.
 */
internal class OpenedLinks {
    private val titles = mutableMapOf<Route?, String>()

    fun opened(screen: Route?, title: String) {
        titles[screen] = title
    }

    /** Whether [title] is the row [screen] opened a screen from; asking forgets it. */
    fun takes(screen: Route?, title: String) =
        titles[screen] == title && titles.remove(screen) != null
}

private val tvOpenedLinks = OpenedLinks()

/** A row that opens a page or a link: its [title], a [detail] under it, and [trailing] after. */
@Composable
internal fun LinkRow(
    title: String,
    detail: String?,
    trailing: @Composable RowScope.() -> Unit = {},
    enabled: Boolean = true,
    callout: String? = null,
    onClick: () -> Unit,
) {
    val tv = LocalTv.current
    val screen = LocalNav.current.stack.lastOrNull()
    var focused by remember { mutableStateOf(false) }
    // On a television the focused row fills light, under dark text.
    val lit = tv && focused
    val back = remember { FocusRequester() }
    if (remember { tv && tvOpenedLinks.takes(screen, title) })
        LaunchedEffect(Unit) { runCatching { back.requestFocus() } }
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 72.dp)
            .alpha(if (enabled) 1f else 0.5f)
            .focusRequester(back)
            .onFocusChanged { focused = it.isFocused }
            .tvLift(tv, row = true)
            .clickable(
                null,
                tvIndication(tv),
                enabled = enabled,
                role = Role.Button,
            ) {
                if (tv) tvOpenedLinks.opened(screen, title)
                onClick()
            }
            .padding(vertical = 8.dp, horizontal = if (tv) 14.dp else 0.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        CompositionLocalProvider(
            LocalContentColor provides if (lit) Palette.ground else LocalContentColor.current,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                detail?.let {
                    Text(
                        it,
                        color = if (lit) Palette.ground.copy(alpha = 0.7f) else Palette.secondary,
                    )
                }
                callout?.let { Text(it, color = Palette.warn) }
            }
            trailing()
        }
    }
    HorizontalDivider(color = Palette.divider)
}

/** A group's heading within a section's page. */
@Composable
internal fun Heading(text: String) {
    Text(text, color = Palette.accent, style = MaterialTheme.typography.titleSmall)
}

@Composable
private fun BrowsingPage() {
    val nav = LocalNav.current
    val app = nav.app
    val profile = app.activeProfile ?: return
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    Page(PreferenceSection.Browsing.title, error) {
        if (!app.isKid)
            Toggle(
                "Hide kids’ content",
                "Leaves kids’ movies, shows and channels out of what you browse.",
                profile.hideKidsContent == true,
            ) { hide ->
                scope.launch {
                    error = failure { app.setPreferences(profile, null, hide) }
                    // What is hidden changes what the catalog and YouTube list.
                    if (error == null) {
                        nav.catalog.hideKids(hide)
                        nav.youtube.loadChannels()
                    }
                }
            }
        HomeRowsPreferences()
    }
}

@Composable
private fun PlaybackPage() {
    val nav = LocalNav.current
    val app = nav.app
    val profile = app.activeProfile ?: return
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    Page(PreferenceSection.Playback.title, error) {
        Toggle(
            "Autoplay",
            "Plays what’s up next $UP_NEXT_SECONDS seconds after a title ends.",
            profile.autoplay != false,
        ) {
            scope.launch { error = failure { app.setPreferences(profile, autoplay = it) } }
        }
        SkipPicker("Skip forward", profile.skipForwardSeconds) {
            scope.launch { error = failure { app.setPreferences(profile, skipForward = it) } }
        }
        SkipPicker("Skip back", profile.skipBackSeconds) {
            scope.launch { error = failure { app.setPreferences(profile, skipBack = it) } }
        }
        val languages by
            produceState<Languages>(Languages.Unread, app.offline) {
                value = if (app.offline) Languages.Unread else listLanguages(nav.catalog.api)
            }
        val listed = languages as? Languages.Listed
        if (languages != Languages.Absent) {
            LanguagePicker("Audio language", profile.audioLanguage, listed?.audio.orEmpty()) {
                scope.launch { error = failure { app.setPreferences(profile, audioLanguage = it) } }
            }
            LanguagePicker(
                "Subtitle language",
                profile.subtitleLanguage,
                listed?.subtitle.orEmpty(),
            ) {
                scope.launch {
                    error = failure { app.setPreferences(profile, subtitleLanguage = it) }
                }
            }
        }
    }
}

/** A profile with no language set leaves the choice to each title: "Default". */
@Composable
private fun LanguagePicker(
    title: String,
    chosen: String?,
    listed: List<String>,
    onPick: (String) -> Unit,
) {
    Text(title, style = MaterialTheme.typography.titleMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Chip("Default", chosen.isNullOrEmpty()) { onPick("") }
        languageChoices(listed, chosen).forEach {
            Chip(Format.language(it), it.equals(chosen, ignoreCase = true)) { onPick(it) }
        }
    }
}

@Composable
private fun DownloadsPage() {
    val nav = LocalNav.current
    val app = nav.app
    val profile = app.activeProfile ?: return
    // The downloads listed here are brought up to what the server now says.
    val reload: suspend () -> Unit = {
        nav.downloads
            ?.takeIf { !app.offline }
            ?.sync(
                nav.catalog.api,
                profile.id,
                nav.catalog.replica.downloadExpansion(),
            )
    }
    Refreshable(reload) {
        Page(PreferenceSection.Downloads.title, null) { DownloadsPreferences(profile.name) }
    }
}

@Composable
private fun ThisDevicePage(section: PreferenceSection) {
    val nav = LocalNav.current
    val app = nav.app
    val memory = app.profileMemory
    val tv = LocalTv.current
    val device = if (tv) "TV" else "phone"
    Page(section.title, null) {
        Toggle(
            "Remember profile",
            "Opens this $device as the profile last watching, without Who’s watching.",
            memory.remember,
        ) {
            app.rememberProfiles(memory.copy(remember = it))
        }
        if (memory.remember)
            Toggle(
                "Skip PIN",
                "Opens a remembered profile that has a PIN without asking for it.",
                memory.skipPin,
            ) {
                app.rememberProfiles(memory.copy(skipPin = it))
            }
        if (!app.isKid && !tv)
            LinkRow("Link a TV", "Sign in a TV with the code it shows.") { nav.open(Route.LinkTV) }
    }
}

@Composable
private fun AccountPage() {
    val nav = LocalNav.current
    val app = nav.app
    val profile = app.activeProfile ?: return
    val uri = LocalUriHandler.current
    var error by remember { mutableStateOf<String?>(null) }
    val admin = app.adminUrl
    val chevron: @Composable RowScope.() -> Unit = {
        Icon(painterResource(R.drawable.ic_chevron_right), null, tint = Palette.secondary)
    }
    Page(PreferenceSection.Account.title, error) {
        Column {
            AccountRow.shown(app.visiting, admin != null).forEach { row ->
                when (row) {
                    AccountRow.Password ->
                        LinkRow(row.title, null, chevron) { nav.open(Route.Password) }
                    AccountRow.Pin ->
                        LinkRow(
                            row.title,
                            "Four digits, asked for when switching to ${profile.name} on any " +
                                "device.",
                            chevron,
                        ) {
                            nav.open(Route.Pin)
                        }
                    AccountRow.Leave -> LeaveHousehold { error = it }
                    AccountRow.Admin ->
                        LinkRow(
                            row.title,
                            null,
                            {
                                Icon(
                                    painterResource(R.drawable.ic_open_in_new),
                                    "Opens in the browser",
                                    tint = Palette.secondary,
                                )
                            },
                        ) {
                            admin?.let { runCatching { uri.openUri(it) } }
                        }
                    AccountRow.Delete -> Column(Modifier.padding(top = 16.dp)) { DeleteAccount() }
                }
            }
        }
    }
}

/**
 * The profile's Home rows after Continue watching, which is always first and not offered: each
 * shown or not, in the order a drag or a screen reader's Move up and Move down puts them.
 */
@Composable
private fun HomeRowsPreferences() {
    val nav = LocalNav.current
    val model = nav.homeRows
    val tv = LocalTv.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(model, nav.app.live.household) { model.load() }
    if (model.rows.isEmpty()) return
    val order =
        rememberOrdering<HomeRowSetting>(
            { it.kind.value },
            { model.rows },
            model::arrange,
            {},
        ) { row, from ->
            if (model.rows.indexOfFirst { it.kind == row.kind } != from)
                scope.launch { model.save() }
        }
    Heading("Home rows")
    model.error?.let { Text(it, color = Palette.accent) }
    Column {
        model.rows.forEachIndexed rows@{ index, row ->
            if (row.kind == HomeRowSetting.Kind.unknown_default_open_api) return@rows
            // On a television, the focus on a Move button stays with its row as the row moves.
            key(if (tv) row.kind else index) {
                val name = HomeRows.name(row.kind)
                OrderRow(order, row, row.kind.value, index, model.rows.size, name) {
                    Text(name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    if (tv)
                        FocusLift(
                            { scope.launch { model.toggle(row.kind) } },
                            Modifier.semantics { contentDescription = "Show $name" },
                            shape = MaterialTheme.shapes.small,
                        ) {
                            Text(
                                if (row.enabled) "On" else "Off",
                                Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            )
                        }
                    else
                        Switch(
                            row.enabled,
                            { scope.launch { model.toggle(row.kind) } },
                            Modifier.semantics { contentDescription = "Show $name" },
                            colors = SwitchDefaults.colors(checkedTrackColor = Palette.accent),
                        )
                }
            }
        }
    }
    Text(
        (if (tv) "Move rows with the arrows." else "Drag to reorder.") +
            " Continue watching is always first.",
        color = Palette.secondary,
    )
}

@Composable
internal fun Toggle(
    title: String,
    detail: String?,
    checked: Boolean,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit,
) {
    val tv = LocalTv.current
    var focused by remember { mutableStateOf(false) }
    val lit = tv && focused
    // On a television the whole row takes focus and toggles, lifting as a list row does.
    Row(
        Modifier.fillMaxWidth()
            .then(
                if (!tv) Modifier
                else
                    Modifier.onFocusChanged { focused = it.isFocused }
                        .tvLift(true, row = true)
                        .toggleable(
                            checked,
                            null,
                            null,
                            enabled = enabled,
                            role = Role.Switch,
                            onValueChange = onChange,
                        )
                        .padding(horizontal = 14.dp, vertical = 8.dp),
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                color = if (lit) Palette.ground else Color.Unspecified,
                style = MaterialTheme.typography.titleMedium,
            )
            detail?.let {
                Text(it, color = if (lit) Palette.ground.copy(alpha = 0.7f) else Palette.secondary)
            }
        }
        Switch(
            checked,
            if (tv) null else onChange,
            enabled = enabled,
            colors = SwitchDefaults.colors(checkedTrackColor = Palette.accent),
        )
    }
}

/** A profile that never chose has the server's default, 10. */
@Composable
private fun SkipPicker(title: String, chosen: SkipSeconds?, onPick: (SkipSeconds) -> Unit) {
    Text(title, style = MaterialTheme.typography.titleMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SkipSeconds.entries
            .filter { it != SkipSeconds.unknown_default_open_api }
            .forEach { Chip("${it.value} s", it.value == Format.skip(chosen)) { onPick(it) } }
    }
}

@Composable
internal fun Swatches(selected: String?, onPick: (String) -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ProfileColors.PALETTE.forEach { hex ->
            val chosen = hex.equals(selected, ignoreCase = true)
            Row(
                Modifier.size(44.dp)
                    .background(Color(ProfileColors.argb(hex)), CircleShape)
                    .then(
                        if (chosen) Modifier.border(3.dp, Palette.accent, CircleShape)
                        else Modifier,
                    )
                    .semantics {
                        contentDescription = hex
                        role = Role.RadioButton
                        this.selected = chosen
                    }
                    .clickable { onPick(hex) },
            ) {}
        }
    }
}
