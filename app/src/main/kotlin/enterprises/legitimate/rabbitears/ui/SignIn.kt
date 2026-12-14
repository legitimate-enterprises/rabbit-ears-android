package enterprises.legitimate.rabbitears.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import enterprises.legitimate.rabbitears.Discovery
import enterprises.legitimate.rabbitears.R
import enterprises.legitimate.rabbitears.kit.AppError
import enterprises.legitimate.rabbitears.kit.AppModel
import enterprises.legitimate.rabbitears.kit.FoundServers
import enterprises.legitimate.rabbitears.kit.ServerAddress
import enterprises.legitimate.rabbitears.kit.ServerCheck
import enterprises.legitimate.rabbitears.kit.ServerEndpoint
import enterprises.legitimate.rabbitears.ui.theme.Palette
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Sign in, or join with the invite the owner of the household gave. */
@Composable
fun SignIn(app: AppModel) {
    if (LocalTv.current) return TvSignIn(app)
    var joining by rememberSaveable { mutableStateOf(false) }
    if (joining) return Join(app) { joining = false }
    var server by rememberSaveable {
        mutableStateOf(ServerEndpoint.parse(app.lastServer)?.typed.orEmpty())
    }
    var email by rememberSaveable { mutableStateOf("") }
    // Saved instance state may be written to disk by the system; a password stays in memory.
    var password by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<AppError?>(null) }
    var busy by remember { mutableStateOf(false) }
    // The server a check found at what the field shows, once this device may use it.
    var chosen by remember { mutableStateOf<ServerCheck?>(null) }
    var checking by remember { mutableStateOf<Job?>(null) }
    var asking by remember { mutableStateOf<ServerCheck?>(null) }
    val scope = rememberCoroutineScope()
    val nearby = rememberNearbyServers()
    val found = nearby.servers
    val allowed = nearby.allowed

    /** Tidies the field and checks its address; null leaves an error or the opt-in to show. */
    suspend fun look(): ServerCheck? {
        error = null
        ServerAddress.parse(server)?.let { server = it.text }
        return try {
            val at = app.check(server)
            server = at.endpoint.typed
            if (at.allowed) chosen = at else asking = at
            chosen
        } catch (e: AppError) {
            error = e
            null
        }
    }

    fun check() {
        if (busy || chosen != null || server.isBlank()) return
        checking?.cancel()
        checking = scope.launch {
            look()
            checking = null
        }
    }

    fun edit(text: String) {
        server = text
        chosen = null
        checking?.cancel()
        checking = null
        if (error?.aboutServer == true) error = null
    }

    // Leaving the field starts the check, and a field never left is checked here.
    fun submit() {
        if (busy || checking != null) return
        busy = true
        scope.launch {
            if ((chosen ?: look()) != null)
                try {
                    error = null
                    app.signIn(server, email, password)
                } catch (e: AppError) {
                    error = e
                }
            busy = false
        }
    }

    // The address kept from the last sign-in is checked once the local network may be asked.
    LaunchedEffect(allowed) { if (allowed) check() }

    asking?.let { at ->
        NotEncryptedDialog(at, { asking = null }) {
            chosen = app.connectUnencrypted(at)
            asking = null
        }
    }
    val failed = error.let { it is AppError.NoServer || it === AppError.BadServer }
    AccountPage(app.placeName(server), chosen?.endpoint?.encrypted == false) {
        Text(
            "Sign in to ${app.placeName(server)}",
            style = MaterialTheme.typography.headlineMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        ServerField(
            server,
            ::edit,
            chosen,
            checking != null,
            error?.takeIf { it.aboutServer },
            onLeave = ::check,
        )
        if (error?.offersTryAgain == true)
            TextButton(::check) { Text("Try again", color = Palette.accent) }
        val listed = found.listed
        if (listed.isNotEmpty())
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listed.forEach { s ->
                    Chip(s.name, chosen?.endpoint == s.endpoint) {
                        edit(s.endpoint.typed)
                        check()
                    }
                }
            }
        OutlinedTextField(
            email,
            { email = it },
            Modifier.fillMaxWidth(),
            label = { Text("Email") },
            singleLine = true,
            keyboardOptions =
                KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
        )
        OutlinedTextField(
            password,
            { password = it },
            Modifier.fillMaxWidth(),
            label = { Text("Password") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions =
                KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Go),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onGo = { submit() }),
        )
        error?.takeIf { !it.aboutServer }?.let { Text(it.message, color = Palette.accent) }
        Pill(
            if (busy) "Signing in…" else "Sign in",
            ::submit,
            Modifier.fillMaxWidth().height(48.dp),
            primary = true,
            enabled =
                !busy &&
                    checking == null &&
                    !failed &&
                    server.isNotBlank() &&
                    email.isNotBlank() &&
                    password.isNotEmpty(),
        )
        if (!LocalTv.current)
            TextButton({ joining = true }, Modifier.fillMaxWidth()) {
                Text("Have an invite code?", color = Palette.accent)
            }
        Text(
            "The owner of your household adds you. Sign in with the email and password you chose.",
            Modifier.fillMaxWidth(),
            color = Palette.secondary,
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center,
        )
    }
}

/** The servers discovery found, and whether this device may browse the network yet. */
internal class NearbyServers(val servers: FoundServers, val allowed: Boolean)

/** Browses for servers; from Android 17 the local network is a permission, asked for first. */
@Composable
internal fun rememberNearbyServers(): NearbyServers {
    val scope = rememberCoroutineScope()
    val found = remember { FoundServers(scope) }
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(Build.VERSION.SDK_INT < 37) }
    val ask =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            allowed = true
        }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 37) ask.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
    }
    if (allowed)
        DisposableEffect(Unit) {
            val discovery = Discovery(context, { found.found(it) }, found::lost)
            discovery.start()
            onDispose { discovery.stop() }
        }
    return NearbyServers(found, allowed)
}

/**
 * The Server field: a host behind a scheme the person cannot edit, which reads http only for a
 * server [found] over plain http. A closed lock marks an encrypted server and an open one a server
 * that is not. [onLeave] runs when focus leaves the field.
 */
@Composable
internal fun ServerField(
    value: String,
    onChange: (String) -> Unit,
    found: ServerCheck?,
    checking: Boolean,
    error: AppError?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onLeave: () -> Unit = {},
) {
    val plain = found?.endpoint?.encrypted == false
    var focused by remember { mutableStateOf(false) }
    OutlinedTextField(
        value,
        onChange,
        modifier.fillMaxWidth().onFocusChanged {
            if (focused && !it.isFocused) onLeave()
            focused = it.isFocused
        },
        enabled = enabled,
        label = { Text("Server") },
        placeholder = { Text("media.example.com", color = Palette.dim) },
        prefix = {
            Text(
                if (plain) "http://" else "https://",
                color = if (plain) Palette.bad else Palette.dim,
            )
        },
        trailingIcon =
            when {
                checking -> {
                    {
                        CircularProgressIndicator(
                            Modifier.size(20.dp).semantics { contentDescription = "Checking" },
                            strokeWidth = 2.5.dp,
                        )
                    }
                }
                found == null -> null
                plain -> {
                    {
                        Icon(
                            painterResource(R.drawable.ic_lock_open),
                            "Not encrypted",
                            Modifier.size(20.dp),
                            tint = Palette.bad,
                        )
                    }
                }
                else -> {
                    {
                        Icon(
                            painterResource(R.drawable.ic_lock),
                            "Encrypted",
                            Modifier.size(20.dp),
                            tint = Palette.ok,
                        )
                    }
                }
            },
        isError = error != null,
        supportingText =
            when {
                error != null -> {
                    { Text(error.message) }
                }
                checking -> {
                    { Text("Checking $value…") }
                }
                plain -> {
                    {
                        Text(
                            "Not encrypted. Use it only on a network you trust.",
                            color = Palette.bad,
                        )
                    }
                }
                else -> null
            },
        singleLine = true,
        keyboardOptions =
            KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Next,
            ),
        colors =
            OutlinedTextFieldDefaults.colors(
                errorBorderColor = Palette.bad,
                errorLabelColor = Palette.bad,
                errorSupportingTextColor = Palette.bad,
                errorCursorColor = Palette.bad,
            ),
    )
}

/** Marks a server reached over plain http, wherever its address shows. */
@Composable
internal fun NotEncryptedTag() {
    Row(
        Modifier.background(Palette.bad.copy(alpha = 0.12f), MaterialTheme.shapes.extraSmall)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(
            painterResource(R.drawable.ic_lock_open),
            null,
            Modifier.size(12.dp),
            tint = Palette.bad,
        )
        Text("Not encrypted", color = Palette.bad, style = MaterialTheme.typography.labelSmall)
    }
}

/**
 * Asks before any credential goes to the server [at], which answers only over plain http. Cancel is
 * the prominent choice; [connect] is the person's opt-in.
 */
@Composable
internal fun NotEncryptedDialog(at: ServerCheck, cancel: () -> Unit, connect: () -> Unit) {
    AlertDialog(
        cancel,
        {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill("Cancel", cancel, Modifier.fillMaxWidth().height(48.dp), primary = true)
                TextButton(connect, Modifier.fillMaxWidth()) {
                    Text("Connect without encryption", color = Palette.bad)
                }
            }
        },
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Icon(
                    painterResource(R.drawable.ic_lock_open),
                    null,
                    Modifier.size(28.dp),
                    tint = Palette.bad,
                )
                Text("This connection isn't encrypted")
            }
        },
        text = {
            Text(
                "${at.name ?: "The server"} at ${at.endpoint.typed} answers only over plain " +
                    "HTTP. Anyone on the network between this device and it could read your password and see what you watch.",
            )
        },
        containerColor = Palette.raised,
    )
}

/**
 * The sign-in screens' column: the place's name under the logo, marked when [plain] http reaches
 * it, then [content].
 */
@Composable
internal fun AccountPage(
    name: String,
    plain: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        Modifier.fillMaxSize()
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            Modifier.widthIn(max = 480.dp).fillMaxWidth().padding(top = 48.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    painterResource(R.drawable.ic_logo),
                    null,
                    Modifier.size(24.dp),
                    tint = Palette.accent,
                )
                Text(
                    name,
                    Modifier.weight(1f, fill = false),
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (plain) NotEncryptedTag()
            }
            content()
        }
    }
}
