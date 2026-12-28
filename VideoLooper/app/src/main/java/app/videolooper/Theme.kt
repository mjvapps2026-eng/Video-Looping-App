package app.videolooper

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Teal carries the interface; fuchsia (tertiary) is reserved for the loop itself.
private val LightColors = lightColorScheme(
    primary = Color(0xFF00575E),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFBFE6E3),
    onPrimaryContainer = Color(0xFF00363B),
    secondary = Color(0xFF3F6367),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFBFE6E3),
    onSecondaryContainer = Color(0xFF00363B),
    tertiary = Color(0xFFC2127C),
    onTertiary = Color.White,
    background = Color(0xFFF0F2F0),
    onBackground = Color(0xFF0C2225),
    surface = Color(0xFFF0F2F0),
    onSurface = Color(0xFF0C2225),
    surfaceVariant = Color(0xFFDCE5E4),
    onSurfaceVariant = Color(0xFF45595C),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color.White,
    surfaceContainer = Color.White,
    surfaceContainerHigh = Color(0xFFE6ECEB),
    surfaceContainerHighest = Color(0xFFDCE5E4),
    outline = Color(0xFF6C8083),
    outlineVariant = Color(0xFFC5D1D1),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF86DDD7),
    onPrimary = Color(0xFF00363B),
    primaryContainer = Color(0xFF0E4A50),
    onPrimaryContainer = Color(0xFFC6F2EE),
    secondary = Color(0xFFA9CBCC),
    onSecondary = Color(0xFF12363A),
    secondaryContainer = Color(0xFF0E4A50),
    onSecondaryContainer = Color(0xFFC6F2EE),
    tertiary = Color(0xFFFF7CC5),
    onTertiary = Color(0xFF55002F),
    background = Color(0xFF07191C),
    onBackground = Color(0xFFE6EFEE),
    surface = Color(0xFF07191C),
    onSurface = Color(0xFFE6EFEE),
    surfaceVariant = Color(0xFF1C363A),
    onSurfaceVariant = Color(0xFFA6BCBE),
    surfaceContainerLowest = Color(0xFF041214),
    surfaceContainerLow = Color(0xFF0D2529),
    surfaceContainer = Color(0xFF0F292D),
    surfaceContainerHigh = Color(0xFF163237),
    surfaceContainerHighest = Color(0xFF1C3B40),
    outline = Color(0xFF7D9497),
    outlineVariant = Color(0xFF2B474B),
)

private val AppType = Typography().run {
    copy(
        displaySmall = displaySmall.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.8).sp),
        titleLarge = titleLarge.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp),
        titleMedium = titleMedium.copy(fontWeight = FontWeight.SemiBold),
    )
}

/** Digits of equal width, so numbers do not shift as they change. */
val NumberStyle = TextStyle(
    fontSize = 48.sp, lineHeight = 54.sp, fontWeight = FontWeight.Bold,
    letterSpacing = (-1).sp, fontFeatureSettings = "tnum",
)

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors,
        typography = AppType,
        shapes = Shapes(medium = RoundedCornerShape(20.dp), large = RoundedCornerShape(28.dp)),
        content = content,
    )
}
