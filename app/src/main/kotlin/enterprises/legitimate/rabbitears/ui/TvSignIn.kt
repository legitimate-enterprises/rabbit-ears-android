package enterprises.legitimate.rabbitears.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import enterprises.legitimate.rabbitears.R
import enterprises.legitimate.rabbitears.kit.AppError
import enterprises.legitimate.rabbitears.kit.AppModel
import enterprises.legitimate.rabbitears.kit.ServerCheck
import enterprises.legitimate.rabbitears.kit.ServerEndpoint
import enterprises.legitimate.rabbitears.ui.theme.Palette
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private enum class Step {
    Choose,
    Link,
    Password,
}

/** Sign in on a television: choose the server, then link by code, or a password instead. */
@Composable
internal fun TvSignIn(app: AppModel) {
    var step by rememberSaveable { mutableStateOf(Step.Choose) }
    var server by rememberSaveable { mutableStateOf("") }
    when (step) {
        Step.Choose ->
            TvChooseServer(app) {
                server = it
                step = Step.Link
            }
        Step.Link -> TvLink(app, server, { step = Step.Password }) { step = Step.Choose }
        Step.Password -> TvPassword(app, server, { step = Step.Link }) { step = Step.Choose }
    }
}

/** A focusable control: it lifts and fills light when focused, and is [Palette.tonal] at rest. */
@Composable
internal fun TvControl(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: RoundedCornerShape = RoundedCornerShape(50),
    enabled: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    Box(
        modifier
            .focusLift(Tv.LIFT, shape, fills = true)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                onClick = onClick,
            )
            .background(if (focused) Color.Transparent else Palette.tonal, shape),
    ) {
        CompositionLocalProvider(
            LocalContentColor provides if (focused) Palette.ground else Palette.text,
        ) {
            content()
        }
    }
}

@Composable
internal fun TvButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    TvControl(onClick, modifier, enabled = enabled) {
        Text(
            text,
            Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
        )
    }
}

/** The signed-out screens' page: the logo and [name] over [content], inside the safe area. */
@Composable
internal fun TvPage(
    name: String,
    plain: Boolean = false,
    content: @Composable () -> Unit,
) {
    Column(
        Modifier.fillMaxSize().padding(Tv.safeArea).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        TvBrand(name, plain = plain)
        content()
    }
}

/** The logo and the server's [name], atop a signed-out screen. */
@Composable
internal fun TvBrand(name: String, modifier: Modifier = Modifier, plain: Boolean = false) {
    Row(
        modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(painterResource(R.drawable.ic_logo), null, Modifier.size(24.dp), tint = Palette.accent)
        Text(name, fontWeight = FontWeight.Bold, maxLines = 1)
        if (plain) NotEncryptedTag()
    }
}

@Composable
private fun TvChooseServer(app: AppModel, chosen: (String) -> Unit) {
    val nearby = rememberNearbyServers()
    val scope = rememberCoroutineScope()
    var typing by rememberSaveable { mutableStateOf(false) }
    var text by rememberSaveable {
        mutableStateOf(ServerEndpoint.parse(app.lastServer)?.typed.orEmpty())
    }
    var error by remember { mutableStateOf<AppError?>(null) }
    var checking by remember { mutableStateOf<Job?>(null) }
    var asking by remember { mutableStateOf<ServerCheck?>(null) }
    val field = remember { FocusRequester() }
    val first = remember { FocusRequester() }

    fun check(address: String) {
        if (checking != null || address.isBlank()) return
        error = null
        checking = scope.launch {
            try {
                val at = app.check(address)
                if (at.allowed) chosen(at.endpoint.typed) else asking = at
            } catch (e: AppError) {
                error = e
            }
            checking = null
        }
    }

    asking?.let { at ->
        TvNotEncrypted(app, at, { asking = null }) {
            app.connectUnencrypted(at)
            asking = null
            chosen(at.endpoint.typed)
        }
        return
    }
    val listed = nearby.servers.listed
    LaunchedEffect(listed.isNotEmpty()) { if (listed.isNotEmpty()) first.requestFocus() }
    TvPage(app.placeName("")) {
        Column(Modifier.widthIn(max = 480.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Choose your server", style = MaterialTheme.typography.displayLarge)
            Text(
                if (listed.isNotEmpty()) "Rabbit Ears servers found on this network."
                else if (!nearby.allowed)
                    "This TV can't search the network. Enter your server's address."
                else "Searching this network for Rabbit Ears servers.",
                color = Palette.secondary,
            )
            listed.forEachIndexed { i, s ->
                // Discovery reorders the list as servers come and go; focus stays on its server.
                key(s.endpoint) {
                    TvControl(
                        {
                            text = s.endpoint.typed
                            check(s.endpoint.typed)
                        },
                        Modifier.fillMaxWidth()
                            .then(if (i == 0) Modifier.focusRequester(first) else Modifier),
                        RoundedCornerShape(10.dp),
                    ) {
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                            Text(s.name.ifBlank { "Rabbit Ears" }, fontWeight = FontWeight.Bold)
                            Text(
                                "${s.endpoint.typed} · on this network",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }
            if (typing) {
                LaunchedEffect(Unit) { field.requestFocus() }
                ServerField(
                    text,
                    {
                        text = it
                        error = null
                    },
                    null,
                    checking != null,
                    error?.takeIf { it.aboutServer },
                    Modifier.focusRequester(field).tvFieldExits(),
                    onLeave = { check(text) },
                )
            }
            error?.takeIf { !it.aboutServer }?.let { Text(it.message, color = Palette.bad) }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (typing) TvButton("Check address", { check(text) }, enabled = checking == null)
                else TvButton("Enter an address", { typing = true })
                if (error?.offersTryAgain == true) TvButton("Try again", { check(text) })
            }
        }
    }
}

/** The warning a server answering only plain http waits behind; Back declines it. */
@Composable
private fun TvNotEncrypted(app: AppModel, at: ServerCheck, back: () -> Unit, connect: () -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { first.requestFocus() }
    BackHandler(onBack = back)
    TvPage(app.placeName(at.endpoint.typed), plain = true) {
        Column(Modifier.widthIn(max = 600.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("This connection isn't encrypted", style = MaterialTheme.typography.displayLarge)
            Text(
                "${at.name ?: "The server"} at ${at.endpoint.typed} answers only over plain " +
                    "HTTP. Anyone on this network could read your password and see what you watch.",
                color = Palette.secondary,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TvButton("Go back", back, Modifier.focusRequester(first))
                TvButton("Connect without encryption", connect)
            }
        }
    }
}

@Composable
private fun TvPassword(app: AppModel, server: String, useCode: () -> Unit, back: () -> Unit) {
    var email by rememberSaveable { mutableStateOf("") }
    // Saved instance state may be written to disk by the system; a password stays in memory.
    var password by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val emailFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { emailFocus.requestFocus() }
    BackHandler(onBack = back)

    fun submit() {
        if (busy || email.isBlank() || password.isEmpty()) return
        busy = true
        scope.launch {
            try {
                error = null
                app.signIn(server, email, password)
            } catch (e: AppError) {
                error = e.message
            }
            busy = false
        }
    }
    TvPage(app.placeName(server)) {
        Column(Modifier.widthIn(max = 480.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                "Sign in to ${app.placeName(server)}",
                style = MaterialTheme.typography.headlineMedium,
                maxLines = 1,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Server", color = Palette.dim)
                Text(server, fontWeight = FontWeight.Bold)
            }
            OutlinedTextField(
                email,
                { email = it },
                Modifier.fillMaxWidth().focusRequester(emailFocus).tvFieldExits(),
                label = { Text("Email") },
                singleLine = true,
                keyboardOptions =
                    KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
            )
            OutlinedTextField(
                password,
                { password = it },
                Modifier.fillMaxWidth().tvFieldExits(),
                label = { Text("Password") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions =
                    KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { submit() }),
            )
            error?.let { Text(it, color = Palette.bad) }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TvButton(if (busy) "Signing in…" else "Sign in", ::submit, enabled = !busy)
                TvButton("Use a code instead", useCode)
            }
        }
    }
}
