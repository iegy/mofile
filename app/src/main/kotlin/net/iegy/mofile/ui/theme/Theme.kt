package net.iegy.mofile.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

object MoColors {
    val BgLight = Color(0xFFF6F8FB)
    val TextLight = Color(0xFF10263B)
    val ActionLight = Color(0xFF00695F)
    val BgDark = Color(0xFF101B29)
    val TextDark = Color(0xFFE5EFF8)
    val ActionDark = Color(0xFF64DDCB)
    val Navy = Color(0xFF0F2A46)
    val Danger = Color(0xFFB3261E)
    val DangerDark = Color(0xFFFFB4AB)
    /** Logo turquoise (the "M"). */
    val Teal = Color(0xFF1FB5A3)
    val NavyDeep = Color(0xFF0A1C30)
}

/** One calm accent per file kind; used for tiles and icon circles (light, dark). */
object CategoryColors {
    val Images = Color(0xFF3D8BFD) to Color(0xFF8AB8FF)
    val Videos = Color(0xFFE5534B) to Color(0xFFFF9A93)
    val Audio = Color(0xFF9B59D0) to Color(0xFFD0A8F5)
    val Documents = Color(0xFFE59A1A) to Color(0xFFFFCC70)
    val Archives = Color(0xFF7A6A58) to Color(0xFFD5C2AC)
    val Apk = Color(0xFF2E9E5B) to Color(0xFF7FDCA2)
    val Other = Color(0xFF5F7387) to Color(0xFFB2C3D3)
    val Folder = MoColors.ActionLight to MoColors.ActionDark
}

private val MoShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

private val LightScheme = lightColorScheme(
    primary = MoColors.ActionLight,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFB9EFE6),
    onPrimaryContainer = Color(0xFF00201C),
    secondary = Color(0xFF2E5C7F),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD4E6F6),
    onSecondaryContainer = MoColors.TextLight,
    background = MoColors.BgLight,
    onBackground = MoColors.TextLight,
    surface = MoColors.BgLight,
    onSurface = MoColors.TextLight,
    surfaceVariant = Color(0xFFE3E9F0),
    onSurfaceVariant = Color(0xFF3F4F5F),
    surfaceContainer = Color(0xFFEDF1F6),
    surfaceContainerHigh = Color(0xFFE6ECF2),
    surfaceContainerLow = Color(0xFFF1F4F8),
    outline = Color(0xFF6F7F8F),
    error = MoColors.Danger,
)

private val DarkScheme = darkColorScheme(
    primary = MoColors.ActionDark,
    onPrimary = Color(0xFF00372F),
    primaryContainer = Color(0xFF005047),
    onPrimaryContainer = Color(0xFFB9EFE6),
    secondary = Color(0xFFA6C9E8),
    onSecondary = Color(0xFF0C3350),
    secondaryContainer = Color(0xFF234A68),
    onSecondaryContainer = MoColors.TextDark,
    background = MoColors.BgDark,
    onBackground = MoColors.TextDark,
    surface = MoColors.BgDark,
    onSurface = MoColors.TextDark,
    surfaceVariant = Color(0xFF223246),
    onSurfaceVariant = Color(0xFFBCC8D4),
    surfaceContainer = Color(0xFF172537),
    surfaceContainerHigh = Color(0xFF1D2D41),
    surfaceContainerLow = Color(0xFF132131),
    outline = Color(0xFF8A99A8),
    error = MoColors.DangerDark,
)

enum class ThemeMode { SYSTEM, LIGHT, DARK }

@Composable
fun MoFileTheme(mode: ThemeMode = ThemeMode.SYSTEM, content: @Composable () -> Unit) {
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    @Suppress("UNUSED_VARIABLE") val sdk = Build.VERSION.SDK_INT
    MaterialTheme(colorScheme = if (dark) DarkScheme else LightScheme, shapes = MoShapes, content = content)
}
