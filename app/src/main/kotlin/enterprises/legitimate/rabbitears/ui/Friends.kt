package enterprises.legitimate.rabbitears.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import enterprises.legitimate.rabbitears.R
import enterprises.legitimate.rabbitears.kit.Format
import enterprises.legitimate.rabbitears.kit.FriendCard
import enterprises.legitimate.rabbitears.kit.FriendsModel
import enterprises.legitimate.rabbitears.kit.ProfileColors
import enterprises.legitimate.rabbitears.ui.theme.Palette
import kotlinx.coroutines.launch

/** Reads friends from the replica on open and again on each change to its household rows. */
@Composable
private fun FriendsLoad(model: FriendsModel) {
    LaunchedEffect(model, LocalNav.current.app.live.household) { model.load() }
}

/**
 * Preferences' Friends row, for an adult only: the friend count, and requests and offers received.
 */
@Composable
fun FriendsEntry() {
    val nav = LocalNav.current
    val model = nav.friends
    FriendsLoad(model)
    LinkRow(
        PreferenceSection.Friends.title,
        Format.plural(model.friends.size, "friend"),
        {
            if (model.badge > 0)
                Text(
                    "${model.badge}",
                    Modifier.background(Palette.accent, RoundedCornerShape(10.dp))
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                        .semantics { contentDescription = "${model.badge} to answer" },
                    color = Palette.onAccent,
                    fontWeight = FontWeight.Bold,
                )
        },
    ) {
        nav.open(PreferenceSection.Friends.route)
    }
}

/**
 * Requests and profile offers received, the friends, and the requests and offers sent, collapsed. A
 * sent row never says what became of it; it only goes once withdrawn, accepted or expired.
 */
@Composable
fun Friends() {
    val nav = LocalNav.current
    val model = nav.friends
    val scope = rememberCoroutineScope()
    var adding by remember { mutableStateOf(false) }
    var sharing by remember { mutableStateOf(false) }
    var more by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<FriendCard?>(null) }
    var showSent by remember { mutableStateOf(false) }
    var showOffersSent by remember { mutableStateOf(false) }
    FriendsLoad(model)
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item { BackBar("Back") }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Friends",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.headlineMedium,
                )
                Pill("Add Friend", { adding = true }, primary = true)
                if (model.offerable.isNotEmpty())
                    Box {
                        IconButton({ more = true }) {
                            Icon(painterResource(R.drawable.ic_more), "More for Friends")
                        }
                        DropdownMenu(more, { more = false }) {
                            MenuAction("Share a Profile…") {
                                more = false
                                sharing = true
                            }
                        }
                    }
            }
        }
        model.notice?.let { item { Text(it, color = Palette.secondary) } }
        model.error?.let { item { Text(it, color = Palette.accent) } }
        if (model.received.isNotEmpty()) {
            item { SectionTitle("Requests") }
            items(model.received, key = { it.id }) { request ->
                RequestRow(
                    request.fromName,
                    request.fromColor,
                    request.fromName,
                    "Wants to be friends",
                    !nav.app.offline,
                ) { accept ->
                    scope.launch { if (accept) model.accept(request) else model.decline(request) }
                }
            }
        }
        if (model.offersReceived.isNotEmpty()) {
            item { SectionTitle("Offers") }
            items(model.offersReceived, key = { it.id }) { offer ->
                RequestRow(
                    offer.fromName,
                    offer.fromColor,
                    offer.profileName,
                    "${offer.fromName} offers to share ${offer.profileName} with your household",
                    !nav.app.offline,
                ) { accept ->
                    scope.launch {
                        if (accept) model.acceptOffer(offer) else model.declineOffer(offer)
                    }
                }
            }
        }
        item { SectionTitle("Friends") }
        if (model.friends.isEmpty())
            item {
                Text(
                    "No friends yet. Add someone by their email to share playlists and watch " +
                        "together.",
                    color = Palette.dim,
                )
            }
        items(model.friends, key = { it.id }) { friend -> FriendRow(friend) { removing = friend } }
        if (model.sent.isNotEmpty()) {
            item {
                Text(
                    "Sent (${model.sent.size})",
                    Modifier.fillMaxWidth().clickable { showSent = !showSent },
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            if (showSent)
                items(model.sent, key = { it.id }) { request ->
                    SentRow(request.email, FriendsModel.sentLine(request)) {
                        scope.launch { model.withdraw(request) }
                    }
                }
        }
        if (model.offersSent.isNotEmpty()) {
            item {
                Text(
                    "Offers sent (${model.offersSent.size})",
                    Modifier.fillMaxWidth().clickable { showOffersSent = !showOffersSent },
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            if (showOffersSent)
                items(model.offersSent, key = { it.id }) { offer ->
                    SentRow(offer.email, FriendsModel.sentLine(offer)) {
                        scope.launch { model.withdrawOffer(offer) }
                    }
                }
        }
    }
    if (adding) AddFriend(model) { adding = false }
    if (sharing) ShareProfile(model) { sharing = false }
    removing?.let { friend ->
        AlertDialog(
            { removing = null },
            {
                TextButton(
                    {
                        removing = null
                        scope.launch { model.remove(friend) }
                    },
                ) {
                    Text("Remove", color = Palette.accent)
                }
            },
            dismissButton = { TextButton({ removing = null }) { Text("Cancel") } },
            title = { Text("Remove ${friend.name}?") },
            text = {
                Text(
                    "They won't be told. Playlists you've shared stay shared until you stop " +
                        "sharing them.",
                )
            },
            containerColor = Palette.raised,
        )
    }
}

/**
 * A request or offer received, under its sender's initial and color; [answer] is true for Accept.
 */
@Composable
private fun RequestRow(
    fromName: String,
    fromColor: String,
    title: String,
    line: String,
    canAccept: Boolean,
    answer: (Boolean) -> Unit,
) {
    Column(
        Modifier.fillMaxWidth()
            .background(Palette.raised, MaterialTheme.shapes.medium)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Initial(fromName, fromColor)
            Column {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(line, color = Palette.secondary)
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(start = 52.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Pill("Decline", { answer(false) }, Modifier.weight(1f))
            Pill(
                "Accept",
                { answer(true) },
                Modifier.weight(1f),
                primary = true,
                enabled = canAccept,
            )
        }
    }
}

@Composable
private fun SentRow(email: String, line: String, withdraw: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(email, style = MaterialTheme.typography.titleMedium)
            Text(line, color = Palette.secondary)
        }
        TextButton(withdraw) { Text("Withdraw", color = Palette.accent) }
    }
}

@Composable
private fun Initial(name: String, color: String) {
    Box(
        Modifier.size(40.dp).background(Color(ProfileColors.argb(color)), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            name.take(1).uppercase(),
            color = Color.White,
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun FriendRow(friend: FriendCard, remove: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth()
            .background(Palette.raised, MaterialTheme.shapes.medium)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Initial(friend.name, friend.color)
        Column(Modifier.weight(1f)) {
            Text(friend.name, style = MaterialTheme.typography.titleMedium)
            friend.household?.let { Text(it, color = Palette.secondary) }
        }
        Box {
            IconButton({ open = true }) {
                Icon(painterResource(R.drawable.ic_more), "More for ${friend.name}")
            }
            DropdownMenu(open, { open = false }) {
                MenuAction("Remove Friend") {
                    open = false
                    remove()
                }
            }
        }
    }
}

/** Asks for an email and sends a request; whoever holds the email, it closes with one notice. */
@Composable
private fun AddFriend(model: FriendsModel, close: () -> Unit) =
    EmailSheet(
        "Add Friend",
        "Friends can share playlists and watch together with you. They don't join your household.",
        "Send Request",
        true,
        model::send,
        close,
    )

/** Asks for a profile of the household and an email, and offers it as [AddFriend] asks. */
@Composable
private fun ShareProfile(model: FriendsModel, close: () -> Unit) {
    var picked by remember { mutableStateOf(model.offerable.singleOrNull()) }
    val name = picked?.name
    EmailSheet(
        "Share a Profile",
        "Offer ${name ?: "a profile"} to an adult in another household by their email. Once " +
            "they accept, ${name ?: "it"} appears in Who's watching there with the same watch " +
            "history, playlists and limits, and the adults there can change " +
            "${name?.let { "$it's" } ?: "its"} settings as you can.",
        "Send Offer",
        picked != null,
        { email -> picked?.let { model.offer(it, email) } },
        close,
    ) {
        Column(Modifier.selectableGroup()) {
            model.offerable.forEach { profile ->
                ChoiceRow(profile.name, null, picked == profile, { picked = profile }) {
                    Initial(profile.name, profile.color)
                }
            }
        }
    }
}

/**
 * An email field under [above], sending once the email is shaped like one and [ready]; [send]
 * answers null to close, else the line under the field.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EmailSheet(
    title: String,
    note: String,
    confirm: String,
    ready: Boolean,
    send: suspend (String) -> String?,
    close: () -> Unit,
    above: @Composable () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    var email by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    ModalBottomSheet(close, containerColor = Palette.raised) {
        Column(
            Modifier.padding(horizontal = 16.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            above()
            OutlinedTextField(
                email,
                {
                    email = it
                    error = null
                },
                Modifier.fillMaxWidth(),
                label = { Text("Email") },
                placeholder = { Text("name@example.com") },
                singleLine = true,
                keyboardOptions =
                    KeyboardOptions(
                        capitalization = KeyboardCapitalization.None,
                        autoCorrectEnabled = false,
                        keyboardType = KeyboardType.Email,
                    ),
                isError = error != null,
                supportingText = error?.let { { Text(it) } },
            )
            Text(note, color = Palette.secondary)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill("Cancel", close, Modifier.weight(1f))
                Pill(
                    confirm,
                    {
                        busy = true
                        scope.launch {
                            error = send(email)
                            busy = false
                            if (error == null) close()
                        }
                    },
                    Modifier.weight(1f),
                    primary = true,
                    enabled = ready && FriendsModel.isEmail(email) && !busy,
                )
            }
        }
    }
}
