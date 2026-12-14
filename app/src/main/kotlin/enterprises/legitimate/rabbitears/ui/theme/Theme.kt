package enterprises.legitimate.rabbitears.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Design tokens; every client shares one dark palette. */
object Palette {
    val ground = Color(0xFF1C1C1E)
    val raised = Color(0xFF2A2A2D)
    // Goldenrod marks a transcode or anything that costs the server work.
    val accent = Color(0xFFF2B33D)
    val onAccent = ground
    val text = Color(0xFFF2F2F7)
    val secondary = Color(0xFFC7C7CC)
    val dim = Color(0xFF98989D)
    // Green marks direct play and anything free.
    val ok = Color(0xFF5BD47A)
    // Red marks a failure and a connection that is not encrypted.
    val bad = Color(0xFFFF6B6B)
    // Orange warns of something that cannot be undone.
    val warn = Color(0xFFFF9F0A)
    val outline = Color.White.copy(alpha = 0.38f)
    val divider = Color.White.copy(alpha = 0.08f)
    val tonal = Color.White.copy(alpha = 0.12f)
    val tag = Color.White.copy(alpha = 0.16f)
    val indicator = accent.copy(alpha = 0.24f)
}

private val colors =
    darkColorScheme(
        primary = Palette.accent,
        onPrimary = Palette.onAccent,
        secondaryContainer = Palette.indicator,
        onSecondaryContainer = Palette.accent,
        background = Palette.ground,
        onBackground = Palette.text,
        surface = Palette.ground,
        onSurface = Palette.text,
        surfaceVariant = Palette.raised,
        onSurfaceVariant = Palette.secondary,
        surfaceContainer = Palette.raised,
        outline = Palette.outline,
        outlineVariant = Palette.divider,
    )

private val typography =
    Typography(
        headlineMedium =
            TextStyle(fontSize = 28.sp, fontWeight = FontWeight.Medium, lineHeight = 36.sp),
        titleMedium =
            TextStyle(
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                lineHeight = 24.sp,
                letterSpacing = 0.15.sp,
            ),
        bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
        bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 16.sp),
        labelLarge =
            TextStyle(
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                lineHeight = 20.sp,
                letterSpacing = 0.1.sp,
            ),
        labelMedium =
            TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium, lineHeight = 16.sp),
        labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Bold, lineHeight = 16.sp),
    )

/**
 * The Apple TV app's type, its points halved to sp: displayLarge a details title, headlineMedium a
 * page title, titleLarge a row title, labelLarge a button, labelMedium a tab, labelSmall a tag.
 */
private val tvTypography =
    Typography(
        displayLarge =
            TextStyle(fontSize = 40.sp, fontWeight = FontWeight.Bold, lineHeight = 48.sp),
        headlineLarge =
            TextStyle(fontSize = 26.sp, fontWeight = FontWeight.Bold, lineHeight = 32.sp),
        headlineMedium =
            TextStyle(fontSize = 24.sp, fontWeight = FontWeight.Bold, lineHeight = 30.sp),
        titleLarge = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Bold, lineHeight = 22.sp),
        titleMedium =
            TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, lineHeight = 20.sp),
        bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 21.sp),
        bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
        bodySmall = TextStyle(fontSize = 13.sp, lineHeight = 18.sp),
        labelLarge = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Bold, lineHeight = 20.sp),
        labelMedium =
            TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold, lineHeight = 18.sp),
        labelSmall = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Bold, lineHeight = 16.sp),
    )

private val shapes =
    Shapes(
        extraSmall = RoundedCornerShape(4.dp),
        small = RoundedCornerShape(8.dp),
        medium = RoundedCornerShape(12.dp),
        large = RoundedCornerShape(16.dp),
        extraLarge = RoundedCornerShape(20.dp),
    )

/** Search fields and other pills. */
val PillShape = RoundedCornerShape(24.dp)

/** Raised cards holding a list of actions. */
val PanelShape = RoundedCornerShape(14.dp)

@Composable
fun RabbitEarsTheme(tv: Boolean = false, content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = colors,
        typography = if (tv) tvTypography else typography,
        shapes = shapes,
        content = content,
    )
}
