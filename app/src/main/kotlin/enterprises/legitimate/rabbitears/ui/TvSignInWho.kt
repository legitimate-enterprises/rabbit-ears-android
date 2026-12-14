package enterprises.legitimate.rabbitears.ui

import android.view.KeyEvent as AndroidKeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import enterprises.legitimate.rabbitears.R
import enterprises.legitimate.rabbitears.api.models.Account
import enterprises.legitimate.rabbitears.kit.AppError
import enterprises.legitimate.rabbitears.kit.AppModel
import enterprises.legitimate.rabbitears.kit.PinEntry
import enterprises.legitimate.rabbitears.ui.theme.Palette
import kotlinx.coroutines.launch

/** Who's watching on a television: the profiles in a row, each lifting under focus. */
@Composable
internal fun TvWho(app: AppModel) {
    // The profile whose PIN is asked for.
    var asking by remember { mutableStateOf(app.pinFor) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val first = remember { FocusRequester() }
    LaunchedEffect(asking) { if (asking == null) runCatching { first.requestFocus() } }

    fun pick(profile: Account) {
        if (profile.hasPin) asking = profile
        else
            scope.launch {
                // A PIN set since the list loaded is asked for.
                val refused = runCatching {
                    app.choose(profile)
                }
                    .exceptionOrNull()
                    ?.let { AppError.from(it) }
                if (refused == AppError.PinRequired) asking = profile else error = refused?.message
            }
    }

    asking?.let { profile ->
        TvPinPad(profile, { app.choose(profile, it) }) { asking = null }
        return
    }
    Box(Modifier.fillMaxSize()) {
        TvBrand(app.serverName ?: "Rabbit Ears", Modifier.padding(Tv.safeArea))
        Column(
            Modifier.fillMaxSize().padding(Tv.safeArea),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(28.dp, Alignment.CenterVertically),
        ) {
            Text("Who’s watching?", style = MaterialTheme.typography.displayLarge)
            Row(
                Modifier.padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(44.dp),
            ) {
                app.profiles.forEachIndexed { i, profile ->
                    FocusLift(
                        { pick(profile) },
                        Modifier.then(if (i == 0) Modifier.focusRequester(first) else Modifier)
                            .semantics {
                                contentDescription =
                                    if (profile.hasPin) "${profile.name}, PIN required"
                                    else profile.name
                            },
                        scale = 1.14f,
                        shape = AvatarAtop,
                        fills = false,
                    ) {
                        Column(
                            Modifier.padding(4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(20.dp),
                        ) {
                            Avatar(profile, 100.dp, profile.hasPin)
                            Text(profile.name, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        }
                    }
                }
            }
            error?.let { Text(it, color = Palette.accent) }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    "This ${deviceWord(true, true)} is in ${app.householdName ?: "your"}'s household.",
                    color = Palette.secondary,
                )
                TvButton("Sign in as someone else", { scope.launch { app.signOut() } })
            }
        }
    }
}

/**
 * A profile tile's avatar circle, under its padding, so only the avatar casts the lift's shadow.
 */
private val AvatarAtop =
    object : Shape {
        override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) =
            with(density) {
                val d = 108.dp.toPx()
                val left = (size.width - d) / 2
                Outline.Rounded(RoundRect(left, 0f, left + d, d, CornerRadius(d / 2)))
            }
    }

/** After a sign-in of an adult in several households: which one this TV shows. */
@Composable
internal fun TvWhichHousehold(app: AppModel) {
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { first.requestFocus() }
    Column(
        Modifier.fillMaxSize().padding(Tv.safeArea),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    ) {
        Text(
            "Which household is this ${deviceWord(true, true)} in?",
            style = MaterialTheme.typography.displayLarge,
            textAlign = TextAlign.Center,
        )
        Column(
            Modifier.widthIn(max = Layout.FORM_MAX),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            app.households.forEachIndexed { i, household ->
                TvButton(
                    {
                        busy = true
                        scope.launch {
                            error =
                                runCatching { app.chooseHousehold(household) }
                                    .exceptionOrNull()
                                    ?.let { AppError.from(it).message }
                            busy = false
                        }
                    },
                    Modifier.then(if (i == 0) Modifier.focusRequester(first) else Modifier),
                    enabled = !busy,
                    shape = RoundedCornerShape(10.dp),
                    padding = 0.dp,
                    height = 0.dp,
                ) {
                    Row(
                        Modifier.padding(horizontal = 17.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(17.dp),
                    ) {
                        Icon(painterResource(R.drawable.ic_home), null, Modifier.size(22.dp))
                        Column(Modifier.weight(1f)) {
                            Text("${household.name}’s household", fontWeight = FontWeight.Bold)
                            Text(
                                if (i == 0) "Yours" else "Visiting",
                                fontSize = 14.sp,
                                color = Palette.dim,
                            )
                        }
                    }
                }
            }
        }
        error?.let { Text(it, color = Palette.accent) }
        Text("Your choice will be remembered on this TV.", color = Palette.dim)
    }
}

/** The PIN keys in one row across the card, as a remote moves best; the number keys type too. */
@Composable
private fun TvPinPad(profile: Account, submit: suspend (String) -> Unit, close: () -> Unit) {
    val entry = remember { PinEntry() }
    var error by remember { mutableStateOf<AppError?>(null) }
    val scope = rememberCoroutineScope()
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { first.requestFocus() }
    BackHandler(onBack = close)

    fun type(c: Char) {
        if (error == AppError.PinLocked || !entry.type(c)) return
        val pin = entry.digits
        scope.launch {
            try {
                submit(pin)
                close()
            } catch (e: Exception) {
                error = AppError.from(e)
                entry.clear()
            }
        }
    }
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.75f)).onPreviewKeyEvent { event
            ->
            if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            val code = event.key.nativeKeyCode
            val digit = pinDigit(code)
            when {
                digit != null -> {
                    type(digit)
                    true
                }
                code == AndroidKeyEvent.KEYCODE_DEL -> {
                    entry.deleteBackward()
                    true
                }
                else -> false
            }
        },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.background(Palette.raised, RoundedCornerShape(18.dp))
                .padding(vertical = 26.dp, horizontal = 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(17.dp),
        ) {
            Avatar(profile, 60.dp)
            Text("Enter ${profile.name}'s PIN", style = MaterialTheme.typography.headlineMedium)
            Row(
                Modifier.semantics {
                    contentDescription =
                        "PIN, ${entry.digits.length} of ${PinEntry.LENGTH} digits entered"
                },
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                repeat(PinEntry.LENGTH) {
                    Box(
                        Modifier.size(12.dp)
                            .background(
                                if (it < entry.digits.length) Palette.accent
                                else Palette.text.copy(alpha = 0.25f),
                                CircleShape,
                            ),
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                "1234567890"
                    .forEach { digit ->
                        TvButton(
                            { type(digit) },
                            Modifier.size(42.dp)
                                .then(
                                    if (digit == '1') Modifier.focusRequester(first) else Modifier,
                                ),
                            enabled = error != AppError.PinLocked,
                            shape = CircleShape,
                            padding = 0.dp,
                            height = 0.dp,
                        ) {
                            Box(Modifier.size(42.dp), contentAlignment = Alignment.Center) {
                                Text(
                                    digit.toString(),
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                TvButton(
                    { entry.deleteBackward() },
                    Modifier.size(42.dp),
                    shape = CircleShape,
                    padding = 0.dp,
                    height = 0.dp,
                ) {
                    Box(Modifier.size(42.dp), contentAlignment = Alignment.Center) {
                        Icon(
                            painterResource(R.drawable.ic_backspace),
                            "Delete",
                            Modifier.size(20.dp),
                        )
                    }
                }
            }
            Text(
                error?.message ?: "Forgot it? An adult in your household can reset it.",
                color = if (error == null) Palette.secondary else Palette.accent,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}
