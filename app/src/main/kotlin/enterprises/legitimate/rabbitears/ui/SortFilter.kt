package enterprises.legitimate.rabbitears.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import enterprises.legitimate.rabbitears.R
import enterprises.legitimate.rabbitears.api.models.Audience
import enterprises.legitimate.rabbitears.kit.Filters
import enterprises.legitimate.rabbitears.kit.ListFilter
import enterprises.legitimate.rabbitears.ui.theme.Palette

/** One entry of a sort or filter control: a sort key, a toggle, a genre, an audience. */
class Option(val label: String, val on: Boolean, val choose: () -> Unit)

/**
 * A filter that takes one value, Genre, Channel or For: [options] lead with its Any entry, and
 * [value] names the one chosen, null while that is Any.
 */
class OneOf(val name: String, val value: String?, val options: List<Option>)

/**
 * A list's sort and filters, which the phone opens in sheets and a wider window lays out in a row.
 * [show] is the Filter sheet's button, `Show 38 movies`; [clear] turns every filter off. [reverse]
 * runs whichever sort backwards.
 */
class Controls(
    val sorts: List<Option>,
    val toggles: List<Option>,
    val picks: List<OneOf>,
    val show: String,
    val reverse: Option?,
    val clear: () -> Unit,
) {
    val active: Int
        get() = toggles.count { it.on } + picks.count { it.value != null }

    val filters: Boolean
        get() = toggles.isNotEmpty() || picks.isNotEmpty()
}

/** [list]'s filters as they stand, none on until it is filtered. */
fun Navigator.filtersOf(list: String) = listFilters[list] ?: Filters()

/**
 * [list]'s controls over its [toggles], then Downloaded where this device keeps downloads and the
 * list offers it, then a [pickName] of [options], id to name, when there are any, then For, an
 * adult's, when [audiences] says the list offers it. Clear turns Downloaded off too.
 */
fun Navigator.controls(
    list: String,
    sorts: List<Option>,
    toggles: List<ListFilter>,
    show: String,
    downloaded: Boolean = true,
    pickName: String = "Genre",
    options: List<Pair<String, String>> = emptyList(),
    audiences: Boolean = false,
    reverse: MutableState<Boolean>? = null,
): Controls {
    val filters = filtersOf(list)
    val update = { change: (Filters) -> Filters -> listFilters[list] = change(filtersOf(list)) }
    // A television keeps no downloads.
    val keeps = downloaded && catalog.offline != null && !tv
    val pick =
        options
            .takeIf { it.isNotEmpty() }
            ?.let { found ->
                OneOf(
                    pickName,
                    found.firstOrNull { it.first == filters.pick }?.second,
                    listOf(
                        Option("Any ${pickName.lowercase()}", filters.pick == null) {
                            update { it.copy(pick = null) }
                        },
                    ) +
                        found.map { (id, name) ->
                            Option(name, id == filters.pick) { update { it.copy(pick = id) } }
                        },
                )
            }
    val forPick =
        OneOf(
                "For",
                filters.audience?.label,
                listOf(
                    Option("Anyone", filters.audience == null) {
                        update { it.copy(audience = null) }
                    },
                ) +
                    Audience.entries
                        .filter { it != Audience.unknown_default_open_api }
                        .map { a ->
                            Option(a.label, a == filters.audience) {
                                update { it.copy(audience = a) }
                            }
                        },
            )
            .takeIf { audiences && !app.isKid }
    return Controls(
        sorts,
        toggles.map { t -> Option(t.label, t in filters.on) { update { it.flip(t) } } } +
            listOfNotNull(
                Option("Downloaded", downloadedFilter.on, downloadedFilter::toggle).takeIf {
                    keeps
                },
            ),
        listOfNotNull(pick, forPick),
        show,
        reverse?.let { r -> Option("Reverse order", r.value) { r.value = !r.value } },
    ) {
        listFilters[list] = Filters()
        if (keeps && downloadedFilter.on) downloadedFilter.toggle()
    }
}

/** The phone's Sort and Filter buttons for the view-tab line, each opening its sheet. */
@Composable
fun PhoneControls(controls: Controls) {
    var open by remember { mutableStateOf<String?>(null) }
    val sort = controls.sorts.firstOrNull { it.on }
    if (sort != null) IconAction(R.drawable.ic_swap_vert, "Sort: ${sort.label}", { open = SORT })
    if (controls.filters)
        IconButton({ open = FILTER }) {
            BadgedBox(
                badge = {
                    if (controls.active > 0)
                        Badge(containerColor = Palette.accent, contentColor = Palette.onAccent) {
                            Text("${controls.active}")
                        }
                },
            ) {
                Icon(
                    painterResource(R.drawable.ic_filter),
                    if (controls.active > 0) "Filter, ${controls.active} on" else "Filter",
                    tint = Palette.text,
                )
            }
        }
    when (open) {
        SORT -> SortSheet(controls) { open = null }
        FILTER -> FilterSheet(controls) { open = null }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Sheet(onDone: () -> Unit, content: @Composable () -> Unit) {
    ModalBottomSheet(
        onDone,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Palette.raised,
    ) {
        Column(
            Modifier.padding(start = 16.dp, end = 16.dp, bottom = 24.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            content()
        }
    }
}

/** A sheet's top: [leading], the title, and Done. */
@Composable
private fun SheetTop(title: String, onDone: () -> Unit, leading: @Composable () -> Unit = {}) {
    Box(Modifier.fillMaxWidth().heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.align(Alignment.CenterStart)) { leading() }
        Text(title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        TextButton(onDone, Modifier.align(Alignment.CenterEnd)) {
            Text("Done", color = Palette.accent, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** A sheet's row, at least 48dp tall, with [trailing] at its end. */
@Composable
private fun SheetRow(label: String, onClick: () -> Unit, trailing: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f), fontSize = 16.sp)
        trailing()
    }
    HorizontalDivider(color = Palette.divider)
}

@Composable
private fun Check(on: Boolean) {
    if (on) Icon(painterResource(R.drawable.ic_check), "Chosen", tint = Palette.accent)
}

@Composable
private fun SortSheet(controls: Controls, onDone: () -> Unit) =
    Sheet(onDone) {
        SheetTop("Sort by", onDone)
        controls.sorts.forEach {
            SheetRow(
                it.label,
                {
                    it.choose()
                    onDone()
                },
            ) {
                Check(it.on)
            }
        }
        controls.reverse?.let { SheetRow(it.label, it.choose) { Check(it.on) } }
    }

@Composable
private fun FilterSheet(controls: Controls, onDone: () -> Unit) =
    Sheet(onDone) {
        var picking by remember { mutableStateOf<String?>(null) }
        val chosen = controls.picks.firstOrNull { it.name == picking }
        if (chosen != null) {
            SheetTop(chosen.name, onDone) {
                TextButton({ picking = null }) {
                    Icon(
                        painterResource(R.drawable.ic_chevron_left),
                        null,
                        Modifier.size(20.dp),
                        tint = Palette.accent,
                    )
                    Text("Filter", color = Palette.accent)
                }
            }
            chosen.options.forEach {
                SheetRow(
                    it.label,
                    {
                        it.choose()
                        picking = null
                    },
                ) {
                    Check(it.on)
                }
            }
            return@Sheet
        }
        SheetTop("Filter", onDone) {
            if (controls.active > 0)
                TextButton(controls.clear) { Text("Clear", color = Palette.accent) }
        }
        if (controls.toggles.isNotEmpty()) {
            Text(
                "SHOW",
                Modifier.padding(start = 4.dp, top = 12.dp, bottom = 6.dp),
                color = Palette.dim,
                style = MaterialTheme.typography.labelMedium,
            )
            FlowRow(
                Modifier.padding(bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                controls.toggles.forEach { CheckTag(it, Modifier.height(40.dp)) }
            }
        }
        controls.picks.forEach { pick ->
            SheetRow(pick.name, { picking = pick.name }) {
                Text(pick.value ?: "Any", color = Palette.dim)
                Icon(
                    painterResource(R.drawable.ic_chevron_right),
                    null,
                    Modifier.size(20.dp),
                    tint = Palette.dim,
                )
            }
        }
        Button(
            onDone,
            Modifier.fillMaxWidth().padding(top = 16.dp).height(50.dp),
            shape = MaterialTheme.shapes.extraLarge,
            colors = ButtonDefaults.buttonColors(Palette.accent, Palette.onAccent),
        ) {
            Text(controls.show, fontWeight = FontWeight.Bold, fontSize = 16.sp)
        }
    }

/**
 * The S-2 check tag: a low-radius chip whose checkbox glyph fills with the accent while on.
 * [trailing] follows the label, as a Genre tag's chevron does.
 */
@Composable
fun CheckTag(
    choice: Option,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    if (LocalTv.current)
        return TvButton(
            choice.choose,
            modifier.semantics { selected = choice.on },
            container = if (choice.on) Palette.accent.copy(alpha = 0.18f) else Palette.tonal,
            padding = 12.dp,
        ) {
            CheckGlyph(choice.on)
            Text(choice.label, style = MaterialTheme.typography.labelLarge)
            trailing?.invoke()
        }
    FilterChip(
        choice.on,
        choice.choose,
        { Text(choice.label, style = MaterialTheme.typography.labelLarge) },
        modifier,
        leadingIcon = { CheckGlyph(choice.on) },
        trailingIcon = trailing,
        shape = MaterialTheme.shapes.extraSmall,
        colors =
            FilterChipDefaults.filterChipColors(
                containerColor = Color.White.copy(alpha = 0.06f),
                labelColor = Palette.secondary,
                selectedContainerColor = Palette.accent.copy(alpha = 0.1f),
                selectedLabelColor = Palette.text,
                iconColor = Palette.secondary,
                selectedTrailingIconColor = Palette.text,
            ),
        border =
            FilterChipDefaults.filterChipBorder(
                true,
                choice.on,
                borderColor = Color.White.copy(alpha = 0.14f),
                selectedBorderColor = Palette.accent.copy(alpha = 0.55f),
            ),
    )
}

/** An empty box, or the accent box with a check; what it marks is said by its row. */
@Composable
private fun CheckGlyph(on: Boolean) {
    val shape = MaterialTheme.shapes.extraSmall
    Box(
        Modifier.size(17.dp)
            .then(
                if (on) Modifier.background(Palette.accent, shape)
                else Modifier.border(1.5.dp, Palette.dim, shape),
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (on)
            Icon(
                painterResource(R.drawable.ic_check),
                null,
                Modifier.size(14.dp),
                tint = Palette.onAccent,
            )
    }
}

/**
 * The row under the view tabs at 600dp and wider: the filters as check tags, Clear while any is on,
 * then Sort at the end. Narrower, all but the first toggle and the picks fold into a Filter menu
 * and Sort becomes an icon; under 600dp of content every filter folds.
 */
@Composable
fun WideControls(controls: Controls) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val full = maxWidth >= 900.dp
        val inline = if (full) controls.toggles else controls.toggles.take(1)
        val folded = maxWidth < 600.dp
        val labelled = maxWidth >= 1000.dp
        Row(
            Modifier.fillMaxWidth().padding(bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!folded) {
                inline.forEach { CheckTag(it) }
                controls.picks.forEach { PickTag(it) }
            }
            if (!full && controls.filters) FilterMenu(controls)
            if (controls.active > 0 && !folded)
                if (LocalTv.current)
                    TvButton(controls.clear, rest = Palette.accent) { Text("Clear") }
                else TextButton(controls.clear) { Text("Clear", color = Palette.accent) }
            Spacer(Modifier.weight(1f))
            controls.sorts
                .firstOrNull { it.on }
                ?.let {
                    SortMenu(
                        controls.sorts,
                        it,
                        controls.reverse,
                        labelled = labelled,
                        icon = !full,
                    )
                }
        }
    }
}

/**
 * The Genre, Channel or For tag: `Genre`, or `Genre: Comedy` while one is chosen, opening its list.
 */
@Composable
private fun PickTag(pick: OneOf) {
    var open by remember { mutableStateOf(false) }
    Box {
        CheckTag(
            Option(pick.value?.let { "${pick.name}: $it" } ?: pick.name, pick.value != null) {
                open = true
            },
        ) {
            Icon(painterResource(R.drawable.ic_chevron_down), null, Modifier.size(18.dp))
        }
        DropdownMenu(open, { open = false }) {
            pick.options.forEach {
                Checked(it.label, it.on) {
                    it.choose()
                    open = false
                }
            }
        }
    }
}

/**
 * Filter with its count: the toggles as checkbox rows, the picks one level down, and Clear all
 * while any is on.
 */
@Composable
private fun FilterMenu(controls: Controls) {
    var open by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf<String?>(null) }
    val close = {
        open = false
        picking = null
    }
    val label =
        @Composable {
            Icon(painterResource(R.drawable.ic_filter), null, Modifier.size(18.dp))
            Text("Filter", Modifier.padding(horizontal = 6.dp))
            if (controls.active > 0)
                Badge(containerColor = Palette.accent, contentColor = Palette.onAccent) {
                    Text("${controls.active}")
                }
        }
    Box {
        if (LocalTv.current) TvButton({ open = true }, padding = 12.dp) { label() }
        else
            OutlinedButton(
                { open = true },
                Modifier.height(36.dp),
                shape = MaterialTheme.shapes.small,
                contentPadding = PaddingValues(horizontal = 12.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Palette.text),
            ) {
                label()
            }
        DropdownMenu(open, close) {
            val chosen = controls.picks.firstOrNull { it.name == picking }
            if (chosen != null) {
                DropdownMenuItem(
                    { Text(chosen.name, color = Palette.accent) },
                    { picking = null },
                    leadingIcon = {
                        Icon(
                            painterResource(R.drawable.ic_chevron_left),
                            "Back",
                            tint = Palette.accent,
                        )
                    },
                )
                chosen.options.forEach {
                    Checked(it.label, it.on) {
                        it.choose()
                        picking = null
                    }
                }
                return@DropdownMenu
            }
            controls.toggles.forEach {
                DropdownMenuItem(
                    { Text(it.label) },
                    it.choose,
                    Modifier.semantics { contentDescription = "${it.label}, ${onOff(it.on)}" },
                    leadingIcon = { CheckGlyph(it.on) },
                )
            }
            if (controls.picks.isNotEmpty()) HorizontalDivider()
            controls.picks.forEach { pick ->
                DropdownMenuItem(
                    { Text(pick.name) },
                    { picking = pick.name },
                    trailingIcon = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(pick.value ?: "Any", color = Palette.dim)
                            Icon(painterResource(R.drawable.ic_chevron_right), null)
                        }
                    },
                )
            }
            if (controls.active > 0) {
                HorizontalDivider()
                DropdownMenuItem(
                    { Text("Clear all") },
                    {
                        controls.clear()
                        close()
                    },
                )
            }
        }
    }
}

private fun onOff(on: Boolean) = if (on) "on" else "off"

/** `Sort: Recently added`, without `Sort:` when not [labelled], or an icon alone. */
@Composable
private fun SortMenu(
    sorts: List<Option>,
    sort: Option,
    reverse: Option?,
    labelled: Boolean,
    icon: Boolean,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        if (LocalTv.current)
            TvButton({ open = true }, padding = 12.dp) {
                Icon(painterResource(R.drawable.ic_swap_vert), null, Modifier.size(18.dp))
                Text("Sort:", color = rowDetail(Palette.dim))
                Text(sort.label)
                Icon(painterResource(R.drawable.ic_chevron_down), null, Modifier.size(18.dp))
            }
        else if (icon) IconAction(R.drawable.ic_swap_vert, "Sort: ${sort.label}", { open = true })
        else
            OutlinedButton(
                { open = true },
                Modifier.height(36.dp).widthIn(min = 48.dp),
                shape = MaterialTheme.shapes.small,
                contentPadding = PaddingValues(horizontal = 12.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Palette.text),
            ) {
                Icon(painterResource(R.drawable.ic_swap_vert), null, Modifier.size(18.dp))
                if (labelled) Text("Sort:", Modifier.padding(start = 6.dp), color = Palette.dim)
                Text(sort.label, Modifier.padding(start = 6.dp))
                Icon(
                    painterResource(R.drawable.ic_chevron_down),
                    null,
                    Modifier.padding(start = 6.dp).size(18.dp),
                )
            }
        DropdownMenu(open, { open = false }) {
            (sorts + listOfNotNull(reverse)).forEach {
                Checked(it.label, it.on) {
                    it.choose()
                    open = false
                }
            }
        }
    }
}

private const val SORT = "sort"
private const val FILTER = "filter"
