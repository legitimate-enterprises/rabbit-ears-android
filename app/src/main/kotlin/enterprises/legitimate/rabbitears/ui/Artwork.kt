package enterprises.legitimate.rabbitears.ui

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import enterprises.legitimate.rabbitears.R
import enterprises.legitimate.rabbitears.kit.Api
import enterprises.legitimate.rabbitears.kit.Fetched
import enterprises.legitimate.rabbitears.kit.PlaceholderKind
import enterprises.legitimate.rabbitears.kit.ProfileColors
import enterprises.legitimate.rabbitears.kit.remembersArtwork
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Artwork needs the device token, so it is fetched through the API's client and kept decoded in
 * memory by its address, up to [CACHE_BYTES], with the client's disk cache beneath. An image the
 * server does not have stays missing; one that failed to arrive is asked for again the next time
 * its tile appears. A changed image comes at a new address, so nothing held is ever asked for
 * again.
 */
class ArtworkStore(
    private val api: Api,
    /** The art kept with downloads, which stands in with the server out of reach. */
    private val kept: (path: String) -> File? = { null },
    /** With the server out of reach, artwork comes from downloads, else the disk cache. */
    private val unreachable: () -> Boolean = { false },
) {
    private val cache =
        object : LruCache<String, ImageBitmap>(CACHE_BYTES) {
            override fun sizeOf(key: String, value: ImageBitmap) =
                value.asAndroidBitmap().allocationByteCount
        }

    private val missing = ConcurrentHashMap.newKeySet<String>()

    /** Forgets every image held in memory and every miss, so each is fetched again. */
    fun clear() {
        cache.evictAll()
        missing.clear()
    }

    /** The image if it is in memory now, so a tile that has it needs no placeholder or fade. */
    fun peek(path: String): ImageBitmap? = cache.get(path)

    suspend fun load(path: String): ImageBitmap? {
        cache.get(path)?.let {
            return it
        }
        if (path in missing) return null
        val (fetched, image) =
            withContext(Dispatchers.IO) {
                val offline = unreachable()
                val fetched =
                    kept(path)
                        ?.takeIf { offline && it.exists() }
                        ?.let { Fetched(200, it.readBytes()) } ?: api.bytes(path, kept = offline)
                fetched to
                    runCatching {
                        fetched.body?.let { bytes ->
                            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                            // Tiles are at most a few hundred pixels; keep big posters from filling
                            // memory.
                            var sample = 1
                            while (bounds.outWidth / (sample * 2) >= MAX_WIDTH) sample *= 2
                            val options = BitmapFactory.Options().apply { inSampleSize = sample }
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                                ?.asImageBitmap()
                        }
                    }
            }
        val decoded = image.getOrNull()
        if (remembersArtwork(fetched.status, decoded != null)) {
            if (decoded != null) cache.put(path, decoded) else missing.add(path)
        }
        return decoded
    }

    companion object {
        const val MAX_WIDTH = 720

        val CACHE_BYTES = (Runtime.getRuntime().maxMemory() / 8).toInt()
    }
}

val LocalArtwork = compositionLocalOf<ArtworkStore?> { null }

/** The tile palette, stable per id, so a title keeps its color until its artwork arrives. */
private val ART =
    longArrayOf(
        0x2E6B8A,
        0x6B3A2E,
        0x5B6B3F,
        0x4A3F5B,
        0x3F5B8A,
        0x5A2B2B,
        0x2B5A4A,
        0x8A5A2B,
        0x3B3F55,
        0x4C4A48,
    )
/** Cast and crew placeholders; the server's profile colors, which profiles take from it alone. */
private val AVATARS = ProfileColors.PALETTE.map { it.removePrefix("#").toLong(16) }

fun artColor(id: String) = Color(0xFF000000 or ART[Math.floorMod(id.hashCode(), ART.size)])

fun avatarColor(id: String) =
    Color(0xFF000000 or AVATARS[Math.floorMod(id.hashCode(), AVATARS.size)])

/** A colored box that paints the image at [path] over itself once it loads. */
@Composable
fun Art(
    path: String?,
    color: Color,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit = {},
) = Art(path, color, modifier, null, content)

/**
 * As above, with [kind]'s placeholder over the color until the image has loaded, and for good when
 * there is none. The image fades in over it, unless it was already in memory.
 */
@Composable
fun Art(
    path: String?,
    color: Color,
    modifier: Modifier,
    kind: PlaceholderKind?,
    content: @Composable BoxScope.() -> Unit = {},
) {
    val store = LocalArtwork.current
    val held = remember(path, store) { path?.let { store?.peek(it) } }
    val image by produceState(held, path, store) { value = path?.let { store?.load(it) } ?: value }
    // The system's animation scale applies, so a phone set to remove animations shows it at once.
    val shown = remember(path, store) { Animatable(if (held != null) 1f else 0f) }
    LaunchedEffect(image) { if (image != null) shown.animateTo(1f, tween(IMAGE_FADE_MS)) }
    Box(modifier.background(color)) {
        if (kind != null && shown.value < 1f)
            Image(
                painterResource(kind.icon),
                null,
                Modifier.align(Alignment.Center).fillMaxSize(0.4f).alpha(0.6f * (1f - shown.value)),
            )
        image?.let {
            Image(
                it,
                null,
                Modifier.matchParentSize().alpha(shown.value),
                contentScale = ContentScale.Crop,
            )
        }
        content()
    }
}

internal const val IMAGE_FADE_MS = 200

private val PlaceholderKind.icon: Int
    get() =
        when (this) {
            PlaceholderKind.Movie -> R.drawable.ph_movie
            PlaceholderKind.Show -> R.drawable.ph_show
            PlaceholderKind.Album -> R.drawable.ph_album
            PlaceholderKind.Artist -> R.drawable.ph_artist
            PlaceholderKind.Song -> R.drawable.ph_song
            PlaceholderKind.Channel -> R.drawable.ph_channel
            PlaceholderKind.Video -> R.drawable.ph_video
            PlaceholderKind.Playlist -> R.drawable.ph_playlist
            PlaceholderKind.Station -> R.drawable.ph_station
            PlaceholderKind.Collection -> R.drawable.ph_collection
            PlaceholderKind.Person -> R.drawable.ph_person
        }
