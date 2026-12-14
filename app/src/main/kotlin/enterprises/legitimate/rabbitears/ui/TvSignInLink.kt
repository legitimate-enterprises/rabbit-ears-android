package enterprises.legitimate.rabbitears.ui

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import enterprises.legitimate.rabbitears.kit.AppModel
import enterprises.legitimate.rabbitears.kit.DeviceLinkModel
import enterprises.legitimate.rabbitears.kit.DeviceLinkModel.State
import enterprises.legitimate.rabbitears.ui.theme.Palette
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.delay

/** Link this TV: a code and its QR for an adult to approve elsewhere, polled until they answer. */
@Composable
internal fun TvLink(app: AppModel, server: String, password: () -> Unit, back: () -> Unit) {
    val scope = rememberCoroutineScope()
    val link = remember(server) { DeviceLinkModel(app, server, scope) }
    LaunchedEffect(link) { link.start() }
    DisposableEffect(link) { onDispose { link.cancel() } }
    BackHandler(onBack = back)
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { first.requestFocus() }
    val state = link.state
    val offer = (state as? State.Pending)?.offer
    val now by
        produceState(Instant.now()) {
            while (true) {
                delay(1_000)
                value = Instant.now()
            }
        }
    val qr by
        produceState<ImageBitmap?>(null, offer?.qrUrl) {
            value = offer?.let {
                app.linkQr(it, server)?.let { png ->
                    BitmapFactory.decodeByteArray(png, 0, png.size)?.asImageBitmap()
                }
            }
        }
    TvPage(app.placeName(server)) {
        Row(Modifier.fillMaxWidth()) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("Link this TV", style = MaterialTheme.typography.displayLarge)
                val address = linkAddress(server)
                linkSteps(address).forEachIndexed { i, step ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(
                            Modifier.size(26.dp).background(Palette.tonal, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("${i + 1}", fontWeight = FontWeight.Bold)
                        }
                        Text(bolding(step, address), color = Palette.secondary)
                    }
                }
                Code(offer?.link?.code, state is State.Starting)
            }
            Box(
                Modifier.size(220.dp)
                    .alpha(if (offer != null) 1f else 0.2f)
                    .background(Color.White, RoundedCornerShape(12.dp))
                    .padding(13.dp)
                    .semantics { contentDescription = "QR code to link this TV" },
            ) {
                qr?.let {
                    Image(it, null, Modifier.fillMaxWidth(), filterQuality = FilterQuality.None)
                }
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                linkStatus(
                    state,
                    offer?.let { Duration.between(now, it.link.expiresAt.toInstant()).seconds },
                ),
                Modifier.weight(1f),
                color = Palette.secondary,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TvButton("Get a new code", link::newCode, Modifier.focusRequester(first))
                TvButton("Sign in with a password instead", password)
            }
        }
    }
}

@Composable
private fun Code(code: String?, starting: Boolean) {
    if (code != null) {
        val (head, tail) = codeParts(code)
        Row(
            Modifier.padding(start = 38.dp, top = 8.dp).semantics {
                contentDescription = "Code ${code.filter { it != '-' }.toList().joinToString(" ")}"
            },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Text(head, fontSize = 64.sp, fontWeight = FontWeight.Bold, letterSpacing = 6.sp)
            if (tail != null) {
                Box(Modifier.size(21.dp, 7.dp).background(Palette.accent, CircleShape))
                Text(tail, fontSize = 64.sp, fontWeight = FontWeight.Bold, letterSpacing = 6.sp)
            }
        }
    } else if (starting) {
        Box(
            Modifier.height(75.dp).padding(start = 38.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            CircularProgressIndicator(Modifier.size(32.dp), color = Palette.accent)
        }
    } else Spacer(Modifier.height(75.dp))
}

private fun bolding(step: String, address: String) = buildAnnotatedString {
    val at = step.indexOf(address)
    if (at < 0) append(step)
    else {
        append(step.substring(0, at))
        withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = Palette.text)) { append(address) }
        append(step.substring(at + address.length))
    }
}
