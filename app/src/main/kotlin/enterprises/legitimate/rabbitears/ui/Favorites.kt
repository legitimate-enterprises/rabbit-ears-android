package enterprises.legitimate.rabbitears.ui

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import enterprises.legitimate.rabbitears.R
import enterprises.legitimate.rabbitears.api.models.FavoriteKind
import enterprises.legitimate.rabbitears.ui.theme.Palette
import kotlinx.coroutines.launch

/** A page's star: filled in the accent while [id] is a favorite, and a tap toggles it. */
@Composable
fun FavoriteStar(id: String, kind: FavoriteKind, compact: Boolean = false) {
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val on = id in nav.favorites
    if (LocalTv.current)
        return TvButton(
            { scope.launch { nav.favorites.set(id, !on, kind.containerKind()) } },
            Modifier.semantics { selected = on },
            padding = if (compact) 6.dp else 10.dp,
            height = if (compact) 28.dp else 38.dp,
        ) {
            Icon(
                painterResource(if (on) R.drawable.ic_star_filled else R.drawable.ic_star),
                "Favorite",
                Modifier.size(18.dp),
                tint = if (on) Palette.accent else LocalContentColor.current,
            )
        }
    IconButton(
        { scope.launch { nav.favorites.set(id, !on, kind.containerKind()) } },
        Modifier.semantics { selected = on }.then(if (compact) Modifier.size(36.dp) else Modifier),
    ) {
        Icon(
            painterResource(if (on) R.drawable.ic_star_filled else R.drawable.ic_star),
            "Favorite",
            Modifier.then(if (compact) Modifier.size(20.dp) else Modifier),
            tint = if (on) Palette.accent else Palette.text,
        )
    }
}

/** The star of a tile's or row's menu, where none is on screen; the menu stays open. */
@Composable
fun FavoriteMenuItem(id: String, kind: FavoriteKind) {
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val on = id in nav.favorites
    MenuAction(
        if (on) "Remove from Favorites" else "Add to Favorites",
    ) {
        scope.launch { nav.favorites.set(id, !on, kind.containerKind()) }
    }
}

/** A playlist's or collection's stars are kept apart from items', so only those name their kind. */
private fun FavoriteKind.containerKind() = takeIf {
    it == FavoriteKind.playlist || it == FavoriteKind.collection
}
