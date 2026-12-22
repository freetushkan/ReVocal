package com.freetushkan.revocal.ui.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import com.freetushkan.revocal.data.AccentPalette
import com.freetushkan.revocal.data.AppThemeMode

@Composable
fun ReVocalTheme(
    accentPalette: AccentPalette = AccentPalette.SYSTEM,
    themeMode: AppThemeMode = AppThemeMode.SYSTEM,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val activity = context.findActivity()
    val systemDarkTheme = isSystemInDarkTheme()
    val darkTheme = when (themeMode) {
        AppThemeMode.SYSTEM -> systemDarkTheme
        AppThemeMode.LIGHT -> false
        AppThemeMode.DARK -> true
    }
    SideEffect {
        activity?.window?.let { window ->
            val insetsController = WindowCompat.getInsetsController(window, view)
            insetsController.isAppearanceLightStatusBars = !darkTheme
            insetsController.isAppearanceLightNavigationBars = !darkTheme

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                // Android 15 deprecates status-bar contrast enforcement; the platform
                // now expects apps to provide the appropriate background behind its inset.
                window.isNavigationBarContrastEnforced = false
            }
        }
    }

    val colorScheme = if (accentPalette == AccentPalette.SYSTEM && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else {
        presetColorScheme(
            if (accentPalette == AccentPalette.SYSTEM) AccentPalette.PURPLE else accentPalette,
            darkTheme,
        )
    }
    MaterialTheme(colorScheme = colorScheme, content = content)
}

private fun presetColorScheme(palette: AccentPalette, darkTheme: Boolean) = if (darkTheme) {
    val accent = when (palette) {
        AccentPalette.SYSTEM, AccentPalette.PURPLE -> Color(0xFFD0BCFF)
        AccentPalette.BLUE -> Color(0xFF90CAF9)
        AccentPalette.GREEN -> Color(0xFFA5D6A7)
        AccentPalette.ORANGE -> Color(0xFFFFCC80)
        AccentPalette.PINK -> Color(0xFFF48FB1)
    }
    darkColorScheme(
        primary = accent, onPrimary = Color(0xFF20152F),
        secondary = accent.copy(alpha = 0.82f), onSecondary = Color(0xFF20152F),
        background = Color(0xFF111318), onBackground = Color(0xFFE2E2E9),
        surface = Color(0xFF191B22), onSurface = Color(0xFFE2E2E9),
        surfaceVariant = Color(0xFF292C35), onSurfaceVariant = Color(0xFFC4C6D0),
        primaryContainer = Color(0xFF40365C), onPrimaryContainer = Color(0xFFEADDFF),
        error = Color(0xFFFFB4AB), outline = Color(0xFF8E9099),
    )
} else {
    val accent = when (palette) {
        AccentPalette.SYSTEM, AccentPalette.PURPLE -> Color(0xFF6750A4)
        AccentPalette.BLUE -> Color(0xFF1565C0)
        AccentPalette.GREEN -> Color(0xFF2E7D32)
        AccentPalette.ORANGE -> Color(0xFFB45309)
        AccentPalette.PINK -> Color(0xFFAD1457)
    }
    lightColorScheme(
        primary = accent, onPrimary = Color.White,
        secondary = accent.copy(alpha = 0.88f), onSecondary = Color.White,
        background = Color(0xFFF8F7FC), onBackground = Color(0xFF1B1B21),
        surface = Color(0xFFFFFBFF), onSurface = Color(0xFF1B1B21),
        surfaceVariant = Color(0xFFEAE7F0), onSurfaceVariant = Color(0xFF49454F),
        primaryContainer = accent.copy(alpha = 0.14f), onPrimaryContainer = accent,
        error = Color(0xFFB3261E), outline = Color(0xFF79747E),
    )
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
