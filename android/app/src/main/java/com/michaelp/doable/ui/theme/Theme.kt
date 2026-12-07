package com.michaelp.doable.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

/** Colours from docs/designs. */
object DoableColors {
    val Accent = Color(0xFF1F5FBF)
    val Star = Color(0xFFC2410C)
    val MyDayTint = Color(0xFFFBF3E6)
    val MyDayIcon = Color(0xFFB45309)
    val SharedTint = Color(0xFFEAF4EE)
    val Shared = Color(0xFF2E7D4F)
    val Muted = Color(0xFF5B6168)
    val Overdue = Color(0xFFB3261E)
}

@Composable
fun DoableTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && dark -> dynamicDarkColorScheme(context)
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> dynamicLightColorScheme(context).copy(primary = DoableColors.Accent)
        dark -> darkColorScheme(primary = Color(0xFFAAC7FF))
        else -> lightColorScheme(primary = DoableColors.Accent)
    }
    MaterialTheme(colorScheme = scheme, content = content)
}
