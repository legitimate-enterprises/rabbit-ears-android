package enterprises.legitimate.rabbitears.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import enterprises.legitimate.rabbitears.R
import enterprises.legitimate.rabbitears.api.models.Account
import enterprises.legitimate.rabbitears.kit.FriendsModel
import enterprises.legitimate.rabbitears.kit.householdMembers
import enterprises.legitimate.rabbitears.kit.householdWebUrl
import enterprises.legitimate.rabbitears.kit.renameHousehold
import enterprises.legitimate.rabbitears.kit.visiting
import enterprises.legitimate.rabbitears.ui.theme.Palette
import kotlinx.coroutines.launch

/** Preferences' Household row, for an adult only: the household's name, and offers received. */
@Composable
fun HouseholdEntry() {
    val nav = LocalNav.current
    val model = nav.friends
    val tv = LocalTv.current
    if (!tv) FriendsLoad(model)
    LinkRow(
        PreferenceSection.Household.title,
        nav.app.householdName,
        { if (!nav.app.visiting && !tv) ToAnswer(model.offerBadge) },
    ) {
        nav.open(PreferenceSection.Household.route)
    }
}

/**
 * The household's name, adults and kids as Me holds them, so offline too; for an adult whose own
 * household it is, also its rename, its profile offers both ways and its page on the web. A
 * visiting adult only sees who is in it.
 */
@Composable
internal fun HouseholdPage() {
    val nav = LocalNav.current
    val app = nav.app
    if (app.isKid) return
    val model = nav.friends
    val scope = rememberCoroutineScope()
    val uri = LocalUriHandler.current
    var error by remember { mutableStateOf<String?>(null) }
    var sharing by remember { mutableStateOf(false) }
    val members = app.householdMembers
    val tv = LocalTv.current
    val owns = !app.visiting && !tv
    if (!tv) FriendsLoad(model)
    Page(PreferenceSection.Household.title, error ?: model.error.takeIf { owns }) {
        if (owns)
            HouseholdName(app.householdName.orEmpty(), !app.offline) { name ->
                error = runCatching { app.renameHousehold(name) }.exceptionOrNull()?.message
            }
        else Text(app.householdName.orEmpty(), style = MaterialTheme.typography.titleMedium)
        Heading("Adults")
        members.adults.forEach { adult -> Member(adult, if (adult.pending) "Invited" else null) }
        Heading("Kids")
        if (members.kids.isEmpty()) Text("No kids yet.", color = Palette.dim)
        members.kids.forEach { Member(it, null) }
        if (tv)
            Text("Renamed and managed on a phone, a tablet or the web.", color = Palette.secondary)
        if (!owns) return@Page
        Heading("Pending offers")
        model.notice?.let { Text(it, color = Palette.secondary) }
        if (model.offersReceived.isEmpty() && model.offersSent.isEmpty())
            Text("No pending offers.", color = Palette.dim)
        model.offersReceived.forEach { offer ->
            RequestRow(
                offer.fromName,
                offer.fromColor,
                offer.fromAvatarUrl,
                offer.profileName,
                "${offer.fromName} offers to share ${offer.profileName} with your household",
                !app.offline,
            ) { accept ->
                scope.launch { if (accept) model.acceptOffer(offer) else model.declineOffer(offer) }
            }
        }
        model.offersSent.forEach { offer ->
            SentRow(offer.email, FriendsModel.sentLine(offer)) {
                scope.launch { model.withdrawOffer(offer) }
            }
        }
        if (model.offerable.isNotEmpty())
            Pill("Share a profile…", { sharing = true }, enabled = !app.offline)
        app.householdWebUrl?.let { url ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Manage your household ", color = Palette.secondary)
                Row(
                    Modifier.clickable(role = Role.Button) { runCatching { uri.openUri(url) } },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        "on the web",
                        color = Palette.accent,
                        textDecoration = TextDecoration.Underline,
                    )
                    Icon(
                        painterResource(R.drawable.ic_open_in_new),
                        "Opens in the browser",
                        Modifier.size(16.dp),
                        tint = Palette.accent,
                    )
                }
            }
        }
    }
    if (sharing) ShareProfile(model) { sharing = false }
}

/** The name, and a Save live once [online] and the name, trimmed, is another and not blank. */
@Composable
private fun HouseholdName(current: String, online: Boolean, save: suspend (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var name by remember(current) { mutableStateOf(current) }
    var busy by remember { mutableStateOf(false) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedTextField(
            name,
            { name = it },
            Modifier.weight(1f),
            label = { Text("Name") },
            singleLine = true,
            enabled = online,
        )
        Pill(
            "Save",
            {
                busy = true
                scope.launch {
                    save(name)
                    busy = false
                }
            },
            primary = true,
            enabled = online && !busy && name.trim().let { it.isNotEmpty() && it != current },
        )
    }
    if (!online) Text("Rename once you’re connected.", color = Palette.dim)
}

@Composable
private fun Member(profile: Account, note: String?) {
    val tv = LocalTv.current
    var focused by remember { mutableStateOf(false) }
    // A television's page has nothing else to focus, so each row takes it, to scroll by and leave.
    val lit = tv && focused
    Row(
        Modifier.fillMaxWidth()
            .then(
                if (tv)
                    Modifier.onFocusChanged { focused = it.isFocused }
                        .tvLift(true, row = true)
                        .focusable()
                        .padding(vertical = 6.dp, horizontal = 14.dp)
                else Modifier,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Avatar(profile, 40.dp)
        CompositionLocalProvider(
            LocalContentColor provides if (lit) Palette.ground else LocalContentColor.current,
        ) {
            Column(Modifier.weight(1f)) {
                Text(profile.name, style = MaterialTheme.typography.titleMedium)
                note?.let {
                    Text(
                        it,
                        color = if (lit) Palette.ground.copy(alpha = 0.7f) else Palette.secondary,
                    )
                }
            }
        }
    }
}
