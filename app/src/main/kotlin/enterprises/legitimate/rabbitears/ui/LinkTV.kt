package enterprises.legitimate.rabbitears.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import enterprises.legitimate.rabbitears.R
import enterprises.legitimate.rabbitears.api.models.DeviceLinkPreview
import enterprises.legitimate.rabbitears.kit.LinkTVModel
import enterprises.legitimate.rabbitears.ui.theme.Palette
import kotlinx.coroutines.launch

/** This phone's Link a TV: the code a TV shows, the device behind it, then link or cancel. */
@Composable
fun LinkTV() {
    val nav = LocalNav.current
    val api = nav.catalog.api
    val link = remember(api) { LinkTVModel(api) }
    LaunchedEffect(link, link.code) { link.look() }
    FormPage("Link a TV") {
        when (val state = link.state) {
            LinkTVModel.State.NeedsAdult -> {
                Text(LinkTVModel.NEEDS_ADULT, color = Palette.secondary)
                val scope = rememberCoroutineScope()
                Pill("Switch profile", { scope.launch { nav.switchProfile() } })
            }
            is LinkTVModel.State.Done -> {
                Text(state.title, style = MaterialTheme.typography.titleLarge)
                Text(state.detail, color = Palette.secondary)
                Pill("Done", { nav.back() }, primary = true)
            }
            LinkTVModel.State.Entering,
            is LinkTVModel.State.Found -> {
                Text("Enter the code shown on the TV.", color = Palette.secondary)
                OutlinedTextField(
                    link.code,
                    link::enter,
                    Modifier.fillMaxWidth(),
                    label = { Text("Code") },
                    placeholder = { Text("XXXX-XXXX") },
                    singleLine = true,
                    textStyle =
                        MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                    keyboardOptions =
                        KeyboardOptions(
                            capitalization = KeyboardCapitalization.Characters,
                            autoCorrectEnabled = false,
                            keyboardType = KeyboardType.Ascii,
                        ),
                    isError = link.error != null,
                    supportingText = link.error?.let { { Text(it) } },
                )
                if (state is LinkTVModel.State.Found) Found(state.preview, link)
            }
        }
    }
}

@Composable
private fun Found(device: DeviceLinkPreview, link: LinkTVModel) {
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val adult = nav.app.activeProfile?.name.orEmpty()
    Row(
        Modifier.semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(R.drawable.ic_tv), null, Modifier.size(28.dp), tint = Palette.accent)
        Column {
            Text(device.deviceName, fontWeight = FontWeight.SemiBold)
            Text(
                "${LinkTVModel.platform(device.platform)} · ${LinkTVModel.asked(device)}",
                color = Palette.secondary,
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                LinkTVModel.expires(device),
                color = Palette.secondary,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
    link.warning?.let {
        Text(
            it,
            Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
            color = Palette.bad,
            fontWeight = FontWeight.SemiBold,
        )
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Pill(
            "Link this TV",
            { scope.launch { link.decide(true, adult) } },
            Modifier.weight(1f),
            primary = true,
            enabled = !link.deciding,
        )
        Pill(
            "Cancel",
            { scope.launch { link.decide(false, adult) } },
            Modifier.weight(1f),
            enabled = !link.deciding,
        )
    }
    Text(
        "The TV will show $adult’s household. PINs still apply.",
        color = Palette.secondary,
        style = MaterialTheme.typography.bodySmall,
    )
}
