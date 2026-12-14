package enterprises.legitimate.rabbitears.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import enterprises.legitimate.rabbitears.R
import enterprises.legitimate.rabbitears.api.models.Audience
import enterprises.legitimate.rabbitears.api.models.DownloadTarget
import enterprises.legitimate.rabbitears.api.models.PlaylistKind
import enterprises.legitimate.rabbitears.kit.HoldId
import enterprises.legitimate.rabbitears.kit.MenuContext
import enterprises.legitimate.rabbitears.kit.MenuEntry
import enterprises.legitimate.rabbitears.kit.MenuId
import enterprises.legitimate.rabbitears.kit.Subject
import enterprises.legitimate.rabbitears.kit.WatchTogetherModel
import enterprises.legitimate.rabbitears.kit.holdSection
import enterprises.legitimate.rabbitears.kit.moreMenu
import enterprises.legitimate.rabbitears.ui.theme.Palette

/**
 * What a More menu is for and what its entries do. [context] decides which entries there are and
 * [on] what each does; Download and the Add to entries are done here. [itemIds], for a playlist
 * whose rows are what is added, reads them when asked. [audience] writes a For choice, null for By
 * rating. [extras] are entries of the page's own, before For.
 */
class MenuSpec(
    val subject: Subject,
    val id: String,
    val name: String,
    val playlistKind: PlaylistKind,
    val download: DownloadTarget?,
    val context: MenuContext,
    val mark: Audience? = null,
    /** Reads [mark] only once the menu opens, as a video's channel's. */
    val readMark: (suspend () -> Audience?)? = null,
    val collection: Boolean = false,
    val editionId: String? = null,
    val on: Map<MenuId, () -> Unit> = emptyMap(),
    val together: WatchTogetherModel? = null,
    val audience: ((Audience?) -> Unit)? = null,
    val itemIds: (suspend () -> List<String>)? = null,
    val extras: (@Composable (close: () -> Unit) -> Unit)? = null,
) {
    /** Whether any entry is to show: with none, the page has no More. */
    val isEmpty: Boolean
        get() = extras == null && moreMenu(subject, context, mark).isEmpty()
}

/** The ⋮ of a page, with [spec]'s menu; nothing when it has no entries. */
@Composable
fun SubjectMore(spec: MenuSpec) {
    if (spec.isEmpty) return
    var open by remember { mutableStateOf(false) }
    androidx.compose.foundation.layout.Box {
        IconAction(R.drawable.ic_more, "More", { open = true })
        SubjectMenu(open, { open = false }, spec)
    }
}

/**
 * [spec]'s More menu as a dropdown, [top] ahead of it as its own section, as a long press leads
 * with Play, watched and the star. What its entries open is hosted here, outside the dropdown, so
 * it outlives the menu closing.
 */
@Composable
fun SubjectMenu(
    open: Boolean,
    close: () -> Unit,
    spec: MenuSpec,
    top: (@Composable (close: () -> Unit) -> Unit)? = null,
) {
    var adding by remember { mutableStateOf<AddTarget?>(null) }
    var downloading by remember { mutableStateOf<DownloadAsk?>(null) }
    val read by
        produceState<Audience?>(null, open, spec.id) {
            value = if (open) spec.readMark?.invoke() else null
        }
    val sections =
        if (open) moreMenu(spec.subject, spec.context, read ?: spec.mark) else emptyList()
    val forAt = sections.indexOfFirst { s -> s.any { it is MenuEntry.For } }
    DropdownMenu(open, close) {
        top?.let {
            it(close)
            if (sections.isNotEmpty() || spec.extras != null)
                HorizontalDivider(color = Palette.divider)
        }
        sections.forEachIndexed { index, section ->
            if (index > 0) HorizontalDivider(color = Palette.divider)
            if (index == forAt)
                spec.extras?.let {
                    it(close)
                    HorizontalDivider(color = Palette.divider)
                }
            section.forEach { entry ->
                when (entry) {
                    is MenuEntry.For -> AudienceGroup(entry, spec, close)
                    is MenuEntry.Action ->
                        ActionEntry(entry.id, spec, close, { adding = it }) { downloading = it }
                }
            }
        }
        if (forAt < 0) spec.extras?.invoke(close)
    }
    adding?.let { target ->
        val ids by
            produceState<List<String>?>(null, spec) { value = spec.itemIds?.invoke().orEmpty() }
        if (spec.itemIds == null)
            AddTo(target, spec.playlistKind, spec.id, spec.collection, spec.editionId) {
                adding = null
            }
        else ids?.let { AddTo(target, spec.playlistKind, spec.id, itemIds = it) { adding = null } }
    }
    downloading?.let { DownloadDialog(it) { downloading = null } }
}

@Composable
private fun ActionEntry(
    id: MenuId,
    spec: MenuSpec,
    close: () -> Unit,
    add: (AddTarget) -> Unit,
    download: (DownloadAsk) -> Unit,
) {
    when (id) {
        MenuId.Download ->
            spec.download?.let {
                DownloadMenuItem(
                    DownloadAsk(
                        it,
                        spec.name,
                        spec.playlistKind == PlaylistKind.music,
                    ),
                    close,
                    download,
                )
            }
        MenuId.AddToPlaylist ->
            MenuAction(id.label) {
                close()
                add(AddTarget.Playlist)
            }
        MenuId.AddToStation ->
            MenuAction(id.label) {
                close()
                add(AddTarget.Station)
            }
        MenuId.WatchTogether -> spec.together?.let { TogetherEntry(it, close) }
        else ->
            spec.on[id]?.let { run ->
                MenuAction(id.label) {
                    close()
                    run()
                }
            }
    }
}

/** For, a heading with the people icon that does nothing, over its options with a check. */
@Composable
private fun AudienceGroup(group: MenuEntry.For, spec: MenuSpec, close: () -> Unit) {
    Row(
        Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(R.drawable.ic_people), null, tint = Palette.text)
        Text("For", Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyLarge)
    }
    group.options.forEach { option ->
        DropdownMenuItem(
            { Text(option.label, Modifier.padding(start = 36.dp)) },
            {
                close()
                spec.audience?.invoke(option.audience)
            },
            trailingIcon =
                if (option.checked)
                    ({ Icon(painterResource(R.drawable.ic_check), null, tint = Palette.accent) })
                else null,
        )
    }
}

/**
 * The top of a tile's or row's long-press menu, ahead of its More: [holdSection]'s Play or Resume,
 * Mark as watched and Favorite. [watched] and [starred] pick each toggle's side; [select] is a list's
 * Select.
 */
@Composable
fun HoldTop(
    subject: Subject,
    resuming: Boolean,
    watched: Boolean,
    starred: Boolean,
    close: () -> Unit,
    play: () -> Unit,
    mark: (Boolean) -> Unit,
    star: (Boolean) -> Unit,
    select: (() -> Unit)? = null,
    enabled: Boolean = true,
) {
    val selectable = select != null && !LocalTv.current
    holdSection(subject, resuming, watched, starred, selectable).forEach { id ->
        MenuAction(
            id.label,
            enabled = enabled || (id != HoldId.Play && id != HoldId.Resume),
            note =
                "Needs the server"
                    .takeIf { !enabled && (id == HoldId.Play || id == HoldId.Resume) },
        ) {
            close()
            when (id) {
                HoldId.Select -> select?.invoke()
                HoldId.Play,
                HoldId.Resume -> play()
                HoldId.MarkWatched -> mark(true)
                HoldId.MarkUnwatched -> mark(false)
                HoldId.Favorite -> star(true)
                HoldId.Unfavorite -> star(false)
            }
        }
    }
}
