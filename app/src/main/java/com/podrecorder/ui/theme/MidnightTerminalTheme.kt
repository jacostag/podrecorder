package com.podrecorder.ui.theme

import android.app.Activity
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import com.podrecorder.R

val JetBrainsMonoFamily: FontFamily = FontFamily(
    Font(R.font.jetbrains_mono_regular),
)

private val MidnightTerminalColorScheme = darkColorScheme(
    primary = GoszColors.AcidLime,
    onPrimary = GoszColors.BaseSlate,
    primaryContainer = GoszColors.CardGraphite,
    onPrimaryContainer = GoszColors.AcidLime,

    secondary = GoszColors.ElectricViolet,
    onSecondary = GoszColors.BaseSlate,
    secondaryContainer = GoszColors.GraphiteHover,
    onSecondaryContainer = GoszColors.ElectricViolet,

    tertiary = GoszColors.HeritageBlue,
    onTertiary = GoszColors.CloudWhite,
    tertiaryContainer = GoszColors.CardGraphite,
    onTertiaryContainer = GoszColors.HeritageBlue,

    background = GoszColors.BaseSlate,
    onBackground = GoszColors.CloudWhite,

    surface = GoszColors.CardGraphite,
    onSurface = GoszColors.CloudWhite,
    surfaceVariant = GoszColors.GraphiteHover,
    onSurfaceVariant = GoszColors.CoolAsh,

    outline = GoszColors.MutedSteel,
    outlineVariant = GoszColors.BorderHover,

    error = GoszColors.OnAirCrimson,
    onError = GoszColors.CloudWhite,
)

val MidnightTerminalShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp), // Tags & badges
    small = RoundedCornerShape(6.dp),      // Inner buttons & meters
    medium = RoundedCornerShape(8.dp),     // Bento cards & panels
    large = RoundedCornerShape(12.dp),     // Bottom sheets & modals
)

@Composable
fun MidnightTerminalTheme(
    content: @Composable () -> Unit,
) {
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            @Suppress("DEPRECATION")
            window.statusBarColor = GoszColors.BaseSlate.toArgb()
            @Suppress("DEPRECATION")
            window.navigationBarColor = GoszColors.BaseSlate.toArgb()
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = false
            controller.isAppearanceLightNavigationBars = false
        }
    }

    MaterialTheme(
        colorScheme = MidnightTerminalColorScheme,
        shapes = MidnightTerminalShapes,
        content = content,
    )
}
