package io.github.libreluoka.naruru.ui.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import io.github.libreluoka.naruru.ui.ThemeMode

private val LightColors = lightColorScheme(
    primary = Color(0xFF3355CC),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDAE2FF),
    onPrimaryContainer = Color(0xFF00174B),
    inversePrimary = Color(0xFFB3C5FF),
    secondary = Color(0xFF565E71),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFDBE2F9),
    onSecondaryContainer = Color(0xFF141B2C),
    tertiary = Color(0xFF006A60),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFCCEBE6),
    onTertiaryContainer = Color(0xFF00201C),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    background = Color(0xFFFAF9FD),
    onBackground = Color(0xFF1A1B20),
    surface = Color(0xFFFAF9FD),
    onSurface = Color(0xFF1A1B20),
    surfaceVariant = Color(0xFFE1E2EC),
    onSurfaceVariant = Color(0xFF44464F),
    inverseSurface = Color(0xFF2F3036),
    inverseOnSurface = Color(0xFFF1F0F7),
    outline = Color(0xFF757780),
    outlineVariant = Color(0xFFDADCE6),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFFFAF9FD),
    surfaceDim = Color(0xFFDAD9DF),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF4F3F8),
    surfaceContainer = Color(0xFFEEEDF3),
    surfaceContainerHigh = Color(0xFFE8E7ED),
    surfaceContainerHighest = Color(0xFFE3E2E8),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFB3C5FF),
    onPrimary = Color(0xFF002A77),
    primaryContainer = Color(0xFF163D9B),
    onPrimaryContainer = Color(0xFFDAE2FF),
    inversePrimary = Color(0xFF3355CC),
    secondary = Color(0xFFBFC6DC),
    onSecondary = Color(0xFF283041),
    secondaryContainer = Color(0xFF3F4759),
    onSecondaryContainer = Color(0xFFDBE2F9),
    tertiary = Color(0xFF80D5C8),
    onTertiary = Color(0xFF003731),
    tertiaryContainer = Color(0xFF005048),
    onTertiaryContainer = Color(0xFF9DF2E4),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF121318),
    onBackground = Color(0xFFE3E2E8),
    surface = Color(0xFF121318),
    onSurface = Color(0xFFE3E2E8),
    surfaceVariant = Color(0xFF44464F),
    onSurfaceVariant = Color(0xFFC5C6D0),
    inverseSurface = Color(0xFFE3E2E8),
    inverseOnSurface = Color(0xFF2F3036),
    outline = Color(0xFF8F909A),
    outlineVariant = Color(0xFF383A42),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFF38393F),
    surfaceDim = Color(0xFF121318),
    surfaceContainerLowest = Color(0xFF0D0E12),
    surfaceContainerLow = Color(0xFF1A1B20),
    surfaceContainer = Color(0xFF1E1F25),
    surfaceContainerHigh = Color(0xFF282A30),
    surfaceContainerHighest = Color(0xFF33353B),
)

private val NaruruShapes = Shapes(
    extraSmall = SmoothCornerShape(4.dp),
    small = SmoothCornerShape(8.dp),
    medium = SmoothCornerShape(16.dp),
    large = SmoothCornerShape(24.dp),
    extraLarge = SmoothCornerShape(28.dp),
)

/** Material 3 type scale on the Android system font. */
private val NaruruTypography: Typography = Typography().run {
    copy(
        headlineSmall = headlineSmall.copy(
            fontFamily = FontFamily.Default,
            fontWeight = FontWeight.Bold,
        ),
        titleLarge = titleLarge.copy(
            fontFamily = FontFamily.Default,
            fontWeight = FontWeight.Bold,
        ),
        titleMedium = titleMedium.copy(
            fontFamily = FontFamily.Default,
            fontWeight = FontWeight.SemiBold,
        ),
        titleSmall = titleSmall.copy(
            fontFamily = FontFamily.Default,
            fontWeight = FontWeight.SemiBold,
        ),
        labelLarge = labelLarge.copy(
            fontFamily = FontFamily.Default,
            fontWeight = FontWeight.SemiBold,
        ),
    )
}

/** Large outer corners and tighter corners where adjacent rows meet. */
object NaruruCorners {
    private val actionRadius = 16.dp
    val methodInset = 10.dp
    private val outerRadius = actionRadius + methodInset
    val action = SmoothCornerShape(actionRadius)
    val field = NaruruShapes.extraSmall
    val menu = NaruruShapes.extraSmall
    fun aroundAction(inset: Dp) = SmoothCornerShape(actionRadius + inset)

    val promptInset = 20.dp
    val promptIconSize = 40.dp
    val promptIconInset = actionRadius + promptInset - promptIconSize / 2
    val prompt = aroundAction(promptInset)

    // Material 3 Switch visible track is 32 dp tall (16 dp endcap radius).
    val switchRadius = 16.dp
    val switchTrack = SmoothCornerShape(switchRadius)
    val settingsSwitchInset = 14.dp
    val settingsOuterRadius = switchRadius + settingsSwitchInset
    val settingsBadgeSize = 36.dp
    val settingsBadgeInset = settingsOuterRadius - settingsBadgeSize / 2
    val settingsRowMinHeight = switchRadius * 2 + settingsSwitchInset * 2

    val card = SmoothCornerShape(outerRadius)
    val status = SmoothCornerShape(outerRadius, outerRadius, outerRadius, 8.dp)
    // The connected Material buttons have 40 dp high faces and fully rounded ends.
    val appearance = SmoothCornerShape(20.dp + 16.dp)
    val innerCard = SmoothCornerShape(20.dp)
    val inset = SmoothCornerShape(14.dp)

    fun group(first: Boolean, last: Boolean): SmoothCornerShape {
        val top = if (first) outerRadius else 6.dp
        val bottom = if (last) outerRadius else 6.dp
        return SmoothCornerShape(top, top, bottom, bottom)
    }

    fun settingsGroup(first: Boolean, last: Boolean): SmoothCornerShape {
        val top = if (first) settingsOuterRadius else 6.dp
        val bottom = if (last) settingsOuterRadius else 6.dp
        return SmoothCornerShape(top, top, bottom, bottom)
    }
}

/**
 * System monospace family for commands, endpoints, pairing codes, package names, UIDs,
 * SELinux contexts, and logs. The app ships no font assets.
 */
val MonoFontFamily: FontFamily = FontFamily.Monospace

@Composable
fun NaruruTheme(
    themeMode: ThemeMode = ThemeMode.System,
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val inspection = LocalInspectionMode.current
    val dark = when (themeMode) {
        ThemeMode.System -> isSystemInDarkTheme()
        ThemeMode.Dark -> true
        ThemeMode.Light -> false
    }
    val configuration = LocalConfiguration.current
    val palette: ColorScheme = remember(context, configuration, dark, dynamicColor, inspection) {
        when {
            dynamicColor && !inspection && Build.VERSION.SDK_INT >= 31 ->
                if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            dark -> DarkColors
            else -> LightColors
        }
    }
    // Keep the system accent for actions. Larger surfaces use the same hue at a lower chroma.
    val colors = remember(palette) {
        palette.copy(
            primaryContainer = lerp(palette.surfaceContainer, palette.primaryContainer, 0.32f),
            onPrimaryContainer = palette.onSurface,
            secondaryContainer = lerp(palette.surfaceContainerHigh, palette.primaryContainer, 0.16f),
            onSecondaryContainer = palette.onSurface,
        )
    }
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = view.context.findActivity()?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }

    MaterialExpressiveTheme(
        colorScheme = colors,
        shapes = NaruruShapes,
        typography = NaruruTypography,
        content = content,
    )
}

/** Monospace text sizes for code, endpoint, and log blocks. */
object MonoSizes {
    val body = 13.sp
    val small = 12.sp
    val line = 19.sp
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
