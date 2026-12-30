package io.silex.desktop.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.max
import kotlin.math.min

/**
 * Three-layer design tokens (Primitive -> Semantic -> Component) aligned with DESIGN.md
 * and Sileo's restrained tactile craft:
 * - Pure solid semantic surfaces (no decorative gradients, glows, or glassmorphism)
 * - Deep, crisp sidebar surface grounded close to the canvas (never washed-out gray)
 * - 1/4-dimension continuous squircle icon geometry
 * - Hairline dividers and HSB-darkened tactile press states
 */
object StoreTokens {

    object Space {
        val xxs: Dp = 4.dp
        val xs: Dp = 6.dp
        val sm: Dp = 8.dp
        val md: Dp = 12.dp
        val lg: Dp = 16.dp
        val xl: Dp = 24.dp
        val xxl: Dp = 32.dp
    }

    object Radius {
        val chip: Dp = 8.dp
        val control: Dp = 10.dp
        val surface: Dp = 12.dp
        val pill: Dp = 999.dp
        val iconSm: Dp = 10.dp
        val iconMd: Dp = 12.dp
        val iconLg: Dp = 19.dp
    }

    object IconSize {
        val small: Dp = 16.dp
        val smallMedium: Dp = 18.dp
        val compact: Dp = 28.dp
        val list: Dp = 40.dp
        val medium: Dp = 40.dp
        val featured: Dp = 48.dp
        val large: Dp = 48.dp
        val hero: Dp = 76.dp
    }

    /** Sileo PackageIconView proportion: continuous corner radius = 1/4 of icon side length. */
    fun iconCornerRadius(size: Dp): Dp = size / 4f

    object Layout {
        val sidebarWidth: Dp = 236.dp
        val compactSidebarBreakpoint: Dp = 860.dp
        val twoColumnDiscoverBreakpoint: Dp = 740.dp
        val twoPaneGridBreakpoint: Dp = 620.dp
        val threePaneGridBreakpoint: Dp = 960.dp
        val fourPaneGridBreakpoint: Dp = 1360.dp
        val contentMaxWidth: Dp = 1140.dp
        val detailMaxWidth: Dp = 960.dp
        val formMaxWidth: Dp = 760.dp
        val topToolbarHeight: Dp = 48.dp
    }

    /** Semantic surface, content, and status colors derived from active MiuixTheme. */
    @Immutable
    data class SemanticColors(
        val isDark: Boolean,
        val canvas: Color,
        val titleBarBackground: Color,
        val sidebarBackground: Color,
        val sidebarItemHover: Color,
        val sidebarItemSelected: Color,
        val searchFieldBackground: Color,
        val surface: Color,
        val hoverSurface: Color,
        val rowHoverSurface: Color,
        val subtleSurface: Color,
        val border: Color,
        val divider: Color,
        val textPrimary: Color,
        val textSecondary: Color,
        val textMuted: Color,
        val accent: Color,
        val accentPressed: Color,
        val onAccent: Color,
        val accentSoft: Color,
        val accentSoftPressed: Color,
        val onAccentSoft: Color,
        val statusWarningBg: Color,
        val statusWarningFg: Color,
        val statusDangerBg: Color,
        val statusDangerFg: Color,
    )

    @Composable
    fun colors(): SemanticColors {
        val scheme = MiuixTheme.colorScheme
        val isDark = scheme.surface.luminance() < 0.5f

        // Keep sidebar grounded close to canvas instead of a heavy elevated card gray.
        // In dark mode: subtle step above deep canvas (~22% toward surfaceContainer) so it stays crisp and ink-dark.
        // In light mode: clean whisper-tint (~40% toward surfaceContainer) separated by a hairline divider.
        val sidebarBg = if (isDark) {
            lerp(scheme.surface, scheme.surfaceContainer, 0.28f)
        } else {
            lerp(scheme.surface, scheme.surfaceContainer, 0.42f)
        }
        val searchFieldBg = if (isDark) {
            lerp(scheme.surface, scheme.surfaceContainer, 0.56f)
        } else {
            scheme.surface
        }
        val sidebarItemHover = if (isDark) {
            Color.White.copy(alpha = 0.055f)
        } else {
            Color.Black.copy(alpha = 0.045f)
        }
        val sidebarItemSelected = scheme.primary.copy(alpha = if (isDark) 0.17f else 0.11f)
        val rowHoverSurface = if (isDark) {
            Color.White.copy(alpha = 0.048f)
        } else {
            Color.Black.copy(alpha = 0.036f)
        }
        val accentSoft = scheme.primary.copy(alpha = if (isDark) 0.20f else 0.11f)
        val onAccentSoft = if (isDark) {
            lerp(scheme.primary, Color.White, 0.32f)
        } else {
            scheme.primary
        }

        return SemanticColors(
            isDark = isDark,
            canvas = scheme.surface,
            titleBarBackground = sidebarBg,
            sidebarBackground = sidebarBg,
            sidebarItemHover = sidebarItemHover,
            sidebarItemSelected = sidebarItemSelected,
            searchFieldBackground = searchFieldBg,
            surface = scheme.surfaceContainer,
            hoverSurface = scheme.surfaceContainerHigh,
            rowHoverSurface = rowHoverSurface,
            subtleSurface = scheme.surfaceVariant,
            border = scheme.outline.copy(alpha = if (isDark) 0.22f else 0.15f),
            divider = if (isDark) {
                Color.White.copy(alpha = 0.085f)
            } else {
                scheme.dividerLine.copy(alpha = 0.80f)
            },
            textPrimary = scheme.onSurface,
            textSecondary = scheme.onSurfaceSecondary,
            textMuted = scheme.onSurfaceVariantSummary,
            accent = scheme.primary,
            accentPressed = scheme.primary.darkenHsb(0.76f),
            onAccent = scheme.onPrimary,
            accentSoft = accentSoft,
            accentSoftPressed = scheme.primary.copy(alpha = if (isDark) 0.30f else 0.19f),
            onAccentSoft = onAccentSoft,
            statusWarningBg = if (isDark) Color(0xFF3A2A10) else Color(0xFFFFF3DC),
            statusWarningFg = if (isDark) Color(0xFFF6C25B) else Color(0xFF8A5300),
            statusDangerBg = scheme.errorContainer,
            statusDangerFg = scheme.onErrorContainer,
        )
    }

    /**
     * Sileo PackageButton tactile feedback: scale brightness in HSB space rather than
     * slapping an opaque tint overlay on top of the button color.
     */
    fun Color.darkenHsb(brightnessFactor: Float = 0.76f): Color {
        val r = red
        val g = green
        val b = blue
        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        val delta = maxC - minC

        val hue = when {
            delta == 0f -> 0f
            maxC == r -> 60f * (((g - b) / delta) % 6f)
            maxC == g -> 60f * (((b - r) / delta) + 2f)
            else -> 60f * (((r - g) / delta) + 4f)
        }.let { if (it < 0f) it + 360f else it }

        val sat = if (maxC == 0f) 0f else delta / maxC
        val value = (maxC * brightnessFactor).coerceIn(0f, 1f)

        val c = value * sat
        val x = c * (1f - kotlin.math.abs((hue / 60f) % 2f - 1f))
        val m = value - c
        val (rp, gp, bp) = when {
            hue < 60f -> Triple(c, x, 0f)
            hue < 120f -> Triple(x, c, 0f)
            hue < 180f -> Triple(0f, c, x)
            hue < 240f -> Triple(0f, x, c)
            hue < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        return Color(
            red = (rp + m).coerceIn(0f, 1f),
            green = (gp + m).coerceIn(0f, 1f),
            blue = (bp + m).coerceIn(0f, 1f),
            alpha = alpha,
        )
    }

    /**
     * Deterministic, accessible monogram fallback palette for apps without a local or theme icon.
     * Light and dark pairs maintain > 4.5:1 contrast ratio.
     */
    fun monogramPair(seed: String, isDark: Boolean): Pair<Color, Color> {
        val lightPalette = listOf(
            Color(0xFFDBEAFE) to Color(0xFF1D4ED8),
            Color(0xFFDCFCE7) to Color(0xFF15803D),
            Color(0xFFFEF3C7) to Color(0xFFB45309),
            Color(0xFFFCE7F3) to Color(0xFFBE185D),
            Color(0xFFE0E7FF) to Color(0xFF4338CA),
            Color(0xFFCCFBF1) to Color(0xFF0F766E),
            Color(0xFFFFEDD5) to Color(0xFFC2410C),
            Color(0xFFF3E8FF) to Color(0xFF7E22CE),
        )
        val darkPalette = listOf(
            Color(0xFF1E3A5F) to Color(0xFF93C5FD),
            Color(0xFF143D29) to Color(0xFF86EFAC),
            Color(0xFF452E10) to Color(0xFFFCD34D),
            Color(0xFF4C1D35) to Color(0xFFF9A8D4),
            Color(0xFF262A56) to Color(0xFFA5B4FC),
            Color(0xFF133B3B) to Color(0xFF5EEAD4),
            Color(0xFF4A2511) to Color(0xFFFDBA74),
            Color(0xFF381E52) to Color(0xFFD8B4FE),
        )
        val list = if (isDark) darkPalette else lightPalette
        val idx = (seed.hashCode() and Int.MAX_VALUE) % list.size
        return list[idx]
    }
}
