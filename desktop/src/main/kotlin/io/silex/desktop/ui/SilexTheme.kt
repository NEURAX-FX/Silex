package io.silex.desktop.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import dev.nucleusframework.darkmodedetector.isSystemInDarkMode
import dev.nucleusframework.systemcolor.isSystemAccentColorSupported
import dev.nucleusframework.systemcolor.systemAccentColor
import io.silex.desktop.state.DesktopPreferences
import top.yukonga.miuix.kmp.squircle.LocalSquircleEnabled
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController

/**
 * Resolves effective dark theme polarity from [ColorSchemeMode] and Nucleus's live Linux
 * XDG portal dark-mode detector.
 */
internal fun resolveDarkTheme(mode: ColorSchemeMode, systemIsDark: Boolean): Boolean = when (mode) {
    ColorSchemeMode.Dark, ColorSchemeMode.MonetDark -> true
    ColorSchemeMode.Light, ColorSchemeMode.MonetLight -> false
    ColorSchemeMode.System, ColorSchemeMode.MonetSystem -> systemIsDark
}

/**
 * Maps `System` / `MonetSystem` onto concrete light/dark modes driven by Nucleus
 * [isSystemInDarkMode] so Miuix follows Linux desktop portal theme switches dynamically.
 */
private fun resolveEffectiveMode(mode: ColorSchemeMode, systemIsDark: Boolean): ColorSchemeMode = when (mode) {
    ColorSchemeMode.System -> if (systemIsDark) ColorSchemeMode.Dark else ColorSchemeMode.Light
    ColorSchemeMode.MonetSystem -> if (systemIsDark) ColorSchemeMode.MonetDark else ColorSchemeMode.MonetLight
    else -> mode
}

@Composable
fun SilexTheme(
    preferences: DesktopPreferences,
    content: @Composable () -> Unit,
) {
    val systemDark = isSystemInDarkMode()
    val effectiveMode = resolveEffectiveMode(preferences.colorSchemeMode, systemDark)
    val accent: Color? = if (preferences.useSystemAccent && isSystemAccentColorSupported()) {
        systemAccentColor()
    } else {
        null
    }
    val controller = remember(effectiveMode, accent) {
        ThemeController(
            colorSchemeMode = effectiveMode,
            keyColor = accent,
        )
    }
    CompositionLocalProvider(
        LocalSquircleEnabled provides preferences.smoothCorners,
    ) {
        MiuixTheme(
            controller = controller,
            content = content,
        )
    }
}
