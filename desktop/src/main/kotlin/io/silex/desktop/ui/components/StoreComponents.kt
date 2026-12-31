package io.silex.desktop.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.silex.appstream.locale.LocalePreference
import io.silex.appstream.model.BundleType
import io.silex.appstream.model.Component
import io.silex.appstream.model.ComponentSummary
import io.silex.appstream.model.RichText
import io.silex.appstream.model.RichTextBlock
import io.silex.appstream.model.RichTextInline
import io.silex.desktop.media.StoreMediaLoader
import io.silex.desktop.theme.LocalReducedMotion
import io.silex.desktop.theme.StoreMotion
import io.silex.desktop.theme.StoreTokens
import io.silex.desktop.theme.StoreTokens.darkenHsb
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Book
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.icon.symbol.Device
import top.yukonga.miuix.kmp.icon.symbol.Document
import top.yukonga.miuix.kmp.icon.symbol.Draw
import top.yukonga.miuix.kmp.icon.symbol.GameConsole
import top.yukonga.miuix.kmp.icon.symbol.GlobalVpn
import top.yukonga.miuix.kmp.icon.symbol.GridView
import top.yukonga.miuix.kmp.icon.symbol.Image as SymbolImage
import top.yukonga.miuix.kmp.icon.symbol.Info
import top.yukonga.miuix.kmp.icon.symbol.SmallWindow
import top.yukonga.miuix.kmp.icon.symbol.Toolbox
import top.yukonga.miuix.kmp.icon.symbol.Video
import top.yukonga.miuix.kmp.squircle.squircleBackground
import top.yukonga.miuix.kmp.squircle.squircleClip
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * Semantic icon mapping for each curated AppStream category (no generic repeated icons).
 */
fun categoryIcon(categoryId: String): VariableSymbol = when (categoryId.lowercase()) {
    "development" -> MiuixIcons.Symbol.SmallWindow
    "audiovideo" -> MiuixIcons.Symbol.Video
    "graphics" -> MiuixIcons.Symbol.Draw
    "network" -> MiuixIcons.Symbol.GlobalVpn
    "office" -> MiuixIcons.Symbol.Document
    "game" -> MiuixIcons.Symbol.GameConsole
    "system" -> MiuixIcons.Symbol.Device
    "utility" -> MiuixIcons.Symbol.Toolbox
    "education" -> MiuixIcons.Symbol.Book
    else -> MiuixIcons.Symbol.GridView
}

/**
 * User-friendly source label for normal store views (no raw backend enum or technical jargon).
 */
fun friendlySourceSummary(summary: ComponentSummary): String {
    val hasFlatpak = summary.bundles.any { it.type == BundleType.FLATPAK }
    val hasSystemPkg = summary.packageNames.isNotEmpty()
    return when {
        hasSystemPkg && hasFlatpak -> "系统软件源 · Flatpak"
        hasFlatpak -> "Flatpak"
        hasSystemPkg -> "系统软件源"
        else -> ""
    }
}

/**
 * Concise Sileo-style third-line metadata ("Developer · Source" or fallback).
 */
fun friendlyMetaLine(summary: ComponentSummary, locale: LocalePreference): String {
    val dev = summary.developer.name.resolve(locale)?.takeIf { it.isNotBlank() }
        ?: summary.projectGroup?.takeIf { it.isNotBlank() }
    val source = friendlySourceSummary(summary)
    return listOfNotNull(dev, source.takeIf { it.isNotEmpty() }).joinToString(" · ")
}

/**
 * Sileo-style inset hairline divider aligned with the text column (skipping the leading icon).
 */
@Composable
fun InsetHairlineDivider(
    startIndent: Dp = 0.dp,
    endIndent: Dp = 0.dp,
    modifier: Modifier = Modifier,
) {
    HorizontalDivider(
        thickness = 0.75.dp,
        color = StoreTokens.colors().divider,
        modifier = modifier.padding(start = startIndent, end = endIndent),
    )
}

/**
 * Renders an AppStream component's icon asynchronously with fixed dimensions (zero layout shift).
 * Uses Sileo's 1/4 continuous squircle radius proportion by default.
 */
@Composable
fun AppIconView(
    summary: ComponentSummary,
    mediaLoader: StoreMediaLoader,
    locale: LocalePreference,
    size: Dp = StoreTokens.IconSize.featured,
    cornerRadius: Dp = StoreTokens.iconCornerRadius(size),
    modifier: Modifier = Modifier,
) {
    val sizePx = if (size >= 64.dp) 128 else 64
    var bitmap by remember(summary.id, sizePx) {
        mutableStateOf(mediaLoader.peekIcon(summary.id, sizePx))
    }
    LaunchedEffect(summary.id, sizePx) {
        if (bitmap == null) {
            bitmap = mediaLoader.loadIcon(summary, sizePx)
        }
    }
    AppIconFrame(
        bitmap = bitmap,
        fallbackLabel = summary.localizedName(locale),
        seed = summary.id,
        size = size,
        cornerRadius = cornerRadius,
        modifier = modifier,
    )
}

@Composable
fun AppIconView(
    component: Component,
    mediaLoader: StoreMediaLoader,
    locale: LocalePreference,
    size: Dp = StoreTokens.IconSize.hero,
    cornerRadius: Dp = StoreTokens.iconCornerRadius(size),
    modifier: Modifier = Modifier,
) {
    val sizePx = 128
    var bitmap by remember(component.id, sizePx) {
        mutableStateOf(mediaLoader.peekIcon(component.id, sizePx))
    }
    LaunchedEffect(component.id, sizePx) {
        if (bitmap == null) {
            bitmap = mediaLoader.loadIcon(component, sizePx)
        }
    }
    AppIconFrame(
        bitmap = bitmap,
        fallbackLabel = component.localizedName(locale),
        seed = component.id,
        size = size,
        cornerRadius = cornerRadius,
        modifier = modifier,
    )
}

@Composable
internal fun AppIconFrame(
    bitmap: ImageBitmap?,
    fallbackLabel: String,
    seed: String,
    size: Dp,
    cornerRadius: Dp,
    modifier: Modifier = Modifier,
) {
    val colors = StoreTokens.colors()
    if (bitmap != null) {
        Box(
            modifier = modifier
                .size(size)
                .squircleClip(cornerRadius),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                bitmap = bitmap,
                contentDescription = fallbackLabel,
                contentScale = ContentScale.Fit,
                filterQuality = FilterQuality.Medium,
                modifier = Modifier.fillMaxSize(),
            )
        }
    } else {
        val (bg, fg) = remember(seed, colors.isDark) { StoreTokens.monogramPair(seed, colors.isDark) }
        val glyph = remember(fallbackLabel) {
            fallbackLabel.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"
        }
        Box(
            modifier = modifier
                .size(size)
                .squircleBackground(color = bg, cornerRadius = cornerRadius),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = glyph,
                color = fg,
                style = when {
                    size >= 72.dp -> MiuixTheme.textStyles.title1
                    size >= 52.dp -> MiuixTheme.textStyles.title2
                    size >= 40.dp -> MiuixTheme.textStyles.title3
                    else -> MiuixTheme.textStyles.headline2
                },
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

/**
 * Screenshot preview frame with fixed 16:9 aspect ratio (prevents layout shift).
 */
@Composable
fun ScreenshotPreviewBox(
    url: String,
    caption: String?,
    mediaLoader: StoreMediaLoader,
    enabled: Boolean,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = StoreTokens.colors()
    var bitmap by remember(url, enabled) { mutableStateOf<ImageBitmap?>(null) }
    var loading by remember(url, enabled) { mutableStateOf(enabled) }

    LaunchedEffect(url, enabled) {
        if (!enabled) {
            bitmap = null
            loading = false
            return@LaunchedEffect
        }
        loading = true
        bitmap = mediaLoader.loadScreenshot(url)
        loading = false
    }

    val clickMod = if (onClick != null) {
        Modifier
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(onClick = onClick)
    } else {
        Modifier
    }

    Column(modifier = modifier) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .squircleSurface(color = colors.surface, cornerRadius = StoreTokens.Radius.surface)
                .then(clickMod),
            contentAlignment = Alignment.Center,
        ) {
            val loaded = bitmap
            if (loaded != null) {
                Image(
                    bitmap = loaded,
                    contentDescription = caption ?: "应用截图",
                    contentScale = ContentScale.Crop,
                    filterQuality = FilterQuality.Medium,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(StoreTokens.Space.xs),
                    modifier = Modifier.padding(StoreTokens.Space.md),
                ) {
                    Icon(
                        painter = rememberSymbolPainter(MiuixIcons.Symbol.SymbolImage),
                        contentDescription = null,
                        tint = colors.textMuted,
                        modifier = Modifier.size(26.dp),
                    )
                    Text(
                        text = when {
                            !enabled -> "已关闭在线截图"
                            loading -> "正在加载截图…"
                            else -> "无法加载截图"
                        },
                        style = MiuixTheme.textStyles.footnote1,
                        color = colors.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        if (!caption.isNullOrBlank()) {
            Spacer(Modifier.height(StoreTokens.Space.xs))
            Text(
                text = caption,
                style = MiuixTheme.textStyles.footnote1,
                color = colors.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Restrained tonal filter/source selector option without heavy borders.
 */
@Composable
fun FilterOptionChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = StoreTokens.colors()
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()

    val bg by StoreMotion.animateColor(
        targetValue = when {
            selected -> colors.accentSoft
            hovered -> colors.hoverSurface
            else -> colors.surface
        },
        label = "chip-bg",
    )
    val fg by StoreMotion.animateColor(
        targetValue = if (selected) colors.onAccentSoft else colors.textSecondary,
        label = "chip-fg",
    )

    Box(
        modifier = modifier
            .squircleSurface(color = bg, cornerRadius = StoreTokens.Radius.chip)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = fg,
            style = MiuixTheme.textStyles.footnote1,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Sileo PackageButton-inspired tactile capsule CTA for desktop:
 * - Compact pill silhouette (CircleShape)
 * - HSB brightness darkening on press (no harsh overlay)
 * - Smooth crossfade on label transitions
 */
@Composable
fun SileoPillButton(
    text: String,
    onClick: () -> Unit,
    prominent: Boolean = true,
    compact: Boolean = false,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val colors = StoreTokens.colors()
    val reducedMotion = LocalReducedMotion.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()

    val targetBg = when {
        prominent && pressed -> colors.accentPressed
        prominent && hovered -> colors.accent.darkenHsb(0.90f)
        prominent -> colors.accent
        pressed -> colors.accentSoftPressed
        hovered -> colors.accent
        else -> colors.accentSoft
    }
    val targetFg = when {
        prominent -> colors.onAccent
        hovered && !pressed -> colors.onAccent
        else -> colors.onAccentSoft
    }

    val bg by StoreMotion.animateColor(targetValue = targetBg, label = "pill-bg")
    val fg by StoreMotion.animateColor(targetValue = targetFg, label = "pill-fg")
    val scale by StoreMotion.animatePressScale(pressed = pressed && enabled, label = "pill-scale")

    val minW = if (compact) 58.dp else 72.dp
    val minH = if (compact) 28.dp else 34.dp
    val hPad = if (compact) 12.dp else 16.dp
    val vPad = if (compact) 4.dp else 6.dp

    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .defaultMinSize(minWidth = minW, minHeight = minH)
            .alpha(if (enabled) 1f else 0.45f)
            .clip(CircleShape)
            .background(bg)
            .hoverable(interaction, enabled = enabled)
            .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                onClick = onClick,
            )
            .padding(horizontal = hPad, vertical = vPad),
        contentAlignment = Alignment.Center,
    ) {
        AnimatedContent(
            targetState = text,
            transitionSpec = { StoreMotion.Transitions.buttonLabel(reducedMotion) },
            label = "pill-button-text",
        ) { label ->
            Text(
                text = label,
                color = fg,
                style = if (compact) MiuixTheme.textStyles.footnote1 else MiuixTheme.textStyles.body2,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

/**
 * Desktop-proportioned action button with Sileo HSB press feedback and label crossfade.
 */
@Composable
fun DesktopActionButton(
    text: String,
    onClick: () -> Unit,
    primary: Boolean = false,
    pill: Boolean = false,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    if (pill) {
        SileoPillButton(
            text = text,
            onClick = onClick,
            prominent = primary,
            compact = false,
            enabled = enabled,
            modifier = modifier,
        )
        return
    }

    val colors = StoreTokens.colors()
    val reducedMotion = LocalReducedMotion.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()

    val targetBg = when {
        primary && pressed -> colors.accentPressed
        primary && hovered -> colors.accent.darkenHsb(0.90f)
        primary -> colors.accent
        pressed -> colors.hoverSurface.darkenHsb(0.88f)
        hovered -> colors.hoverSurface
        else -> colors.surface
    }
    val fg = if (primary) colors.onAccent else colors.textPrimary
    val bg by StoreMotion.animateColor(targetValue = targetBg, label = "desktop-btn-bg")
    val scale by StoreMotion.animatePressScale(pressed = pressed && enabled, label = "desktop-btn-scale")

    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .defaultMinSize(minWidth = 76.dp, minHeight = 34.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .squircleBackground(color = bg, cornerRadius = StoreTokens.Radius.control)
            .hoverable(interaction, enabled = enabled)
            .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        AnimatedContent(
            targetState = text,
            transitionSpec = { StoreMotion.Transitions.buttonLabel(reducedMotion) },
            label = "desktop-button-text",
        ) { label ->
            Text(
                text = label,
                color = fg,
                style = MiuixTheme.textStyles.body2,
                fontWeight = if (primary) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

/**
 * Sileo FeaturedPackageView-inspired frameless ranked list row:
 * - Pure canvas background, subtle rounded hover surface
 * - 48dp continuous 1/4 squircle icon
 * - Compact 3-tier typography hierarchy (Title Semibold -> Summary -> Developer · Source)
 * - Trailing compact Sileo capsule CTA
 */
@Composable
fun FeaturedAppRow(
    summary: ComponentSummary,
    locale: LocalePreference,
    mediaLoader: StoreMediaLoader,
    onClick: () -> Unit,
    actionLabel: String = "查看",
    modifier: Modifier = Modifier,
) {
    val colors = StoreTokens.colors()
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()

    val title = summary.localizedName(locale)
    val subtitle = summary.localizedSummary(locale).orEmpty()
    val metaLine = remember(summary, locale) { friendlyMetaLine(summary, locale) }
    val rowBg by StoreMotion.animateColor(
        targetValue = if (hovered) colors.rowHoverSurface else Color.Transparent,
        label = "featured-row-bg",
    )

    Row(
        modifier = modifier
            .fillMaxWidth()
            .squircleSurface(
                color = rowBg,
                cornerRadius = StoreTokens.Radius.control,
            )
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(onClick = onClick)
            .padding(horizontal = StoreTokens.Space.sm, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(StoreTokens.Space.md),
    ) {
        AppIconView(
            summary = summary,
            mediaLoader = mediaLoader,
            locale = locale,
            size = StoreTokens.IconSize.featured,
        )

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                color = colors.textPrimary,
                style = MiuixTheme.textStyles.body1,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    color = colors.textSecondary,
                    style = MiuixTheme.textStyles.footnote1,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (metaLine.isNotEmpty()) {
                Text(
                    text = metaLine,
                    color = colors.textMuted,
                    style = MiuixTheme.textStyles.footnote2,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        SileoPillButton(
            text = actionLabel,
            onClick = onClick,
            prominent = hovered,
            compact = true,
        )
    }
}

/**
 * Clean, borderless desktop app grid tile: 1/4 squircle icon carries color;
 * compact typography and whitespace establish hierarchy; subtle hover surface.
 */
@Composable
fun AppGridItem(
    summary: ComponentSummary,
    locale: LocalePreference,
    mediaLoader: StoreMediaLoader,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = StoreTokens.colors()
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()

    val title = summary.localizedName(locale)
    val subtitle = summary.localizedSummary(locale).orEmpty()
    val metaLine = remember(summary, locale) { friendlyMetaLine(summary, locale) }
    val tileBg by StoreMotion.animateColor(
        targetValue = if (hovered) colors.rowHoverSurface else Color.Transparent,
        label = "grid-item-bg",
    )

    Row(
        modifier = modifier
            .fillMaxWidth()
            .squircleSurface(
                color = tileBg,
                cornerRadius = StoreTokens.Radius.surface,
            )
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(onClick = onClick)
            .padding(horizontal = StoreTokens.Space.md, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(StoreTokens.Space.md),
    ) {
        AppIconView(
            summary = summary,
            mediaLoader = mediaLoader,
            locale = locale,
            size = StoreTokens.IconSize.large,
        )

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                color = colors.textPrimary,
                style = MiuixTheme.textStyles.body1,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    color = colors.textSecondary,
                    style = MiuixTheme.textStyles.footnote1,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (metaLine.isNotEmpty()) {
                Text(
                    text = metaLine,
                    color = colors.textMuted,
                    style = MiuixTheme.textStyles.footnote2,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Sileo PackageCollectionViewCell-inspired native desktop list row:
 * 40dp 1/4 squircle icon, tight 3-tier typography, clean right metadata + chevron.
 * Separated by InsetHairlineDivider(startIndent = 64.dp) in parent list.
 */
@Composable
fun AppListRow(
    summary: ComponentSummary,
    locale: LocalePreference,
    mediaLoader: StoreMediaLoader,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = StoreTokens.colors()
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()

    val title = summary.localizedName(locale)
    val subtitle = summary.localizedSummary(locale).orEmpty()
    val sourceText = remember(summary) { friendlySourceSummary(summary) }
    val rowBg by StoreMotion.animateColor(
        targetValue = if (hovered) colors.rowHoverSurface else Color.Transparent,
        label = "list-row-bg",
    )

    Row(
        modifier = modifier
            .fillMaxWidth()
            .squircleSurface(
                color = rowBg,
                cornerRadius = StoreTokens.Radius.control,
            )
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(onClick = onClick)
            .padding(horizontal = StoreTokens.Space.md, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(StoreTokens.Space.md),
    ) {
        AppIconView(
            summary = summary,
            mediaLoader = mediaLoader,
            locale = locale,
            size = StoreTokens.IconSize.list,
        )

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                color = colors.textPrimary,
                style = MiuixTheme.textStyles.body1,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    color = colors.textMuted,
                    style = MiuixTheme.textStyles.footnote1,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (sourceText.isNotEmpty()) {
            Text(
                text = sourceText,
                color = colors.textMuted,
                style = MiuixTheme.textStyles.footnote2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Icon(
            painter = rememberSymbolPainter(MiuixIcons.Symbol.ChevronForward),
            contentDescription = null,
            tint = colors.textMuted,
            modifier = Modifier.size(StoreTokens.IconSize.small),
        )
    }
}

/**
 * Sileo DepictionTabView-inspired underline tab bar:
 * 40dp height, hairline bottom border, crisp 2dp accent underline under active tab.
 */
@Composable
fun SileoUnderlineTabBar(
    tabs: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = StoreTokens.colors()
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(40.dp),
            horizontalArrangement = Arrangement.spacedBy(StoreTokens.Space.xl),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            tabs.forEachIndexed { index, label ->
                val selected = index == selectedIndex
                val interaction = remember { MutableInteractionSource() }
                val hovered by interaction.collectIsHoveredAsState()
                val textColor by StoreMotion.animateColor(
                    targetValue = when {
                        selected -> colors.accent
                        hovered -> colors.textPrimary
                        else -> colors.textMuted
                    },
                    label = "tab-text-color",
                )
                val underlineWidth by StoreMotion.animateDp(
                    targetValue = if (selected) 36.dp else 0.dp,
                    label = "tab-underline-width",
                )
                val underlineAlpha by StoreMotion.animateFloat(
                    targetValue = if (selected) 1f else 0f,
                    label = "tab-underline-alpha",
                )

                Column(
                    modifier = Modifier
                        .height(40.dp)
                        .hoverable(interaction)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clickable(
                            interactionSource = interaction,
                            indication = null,
                            onClick = { onSelect(index) },
                        ),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = label,
                        color = textColor,
                        style = MiuixTheme.textStyles.body2,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1,
                    )
                    Box(
                        modifier = Modifier
                            .width(underlineWidth)
                            .height(2.dp)
                            .alpha(underlineAlpha)
                            .clip(CircleShape)
                            .background(colors.accent),
                    )
                }
            }
        }
        InsetHairlineDivider()
    }
}

/**
 * Sileo DepictionTableTextView-inspired unboxed key-value row:
 * left-aligned muted label, right-aligned primary value, zero enclosing card border.
 */
@Composable
fun KeyValueTableRow(
    label: String,
    value: String,
    monospaceValue: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val colors = StoreTokens.colors()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 38.dp)
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(StoreTokens.Space.lg),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.body2,
            color = colors.textMuted,
            modifier = Modifier.widthIn(min = 108.dp, max = 160.dp),
        )
        Text(
            text = value,
            style = if (monospaceValue) {
                MiuixTheme.textStyles.footnote1.copy(fontFamily = FontFamily.Monospace)
            } else {
                MiuixTheme.textStyles.body2
            },
            color = colors.textPrimary,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * Clean section heading with optional trailing action link ("查看全部").
 */
@Composable
fun SectionHeader(
    title: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = StoreTokens.colors()
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            color = colors.textPrimary,
            style = MiuixTheme.textStyles.title3,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f),
        )
        if (actionLabel != null && onAction != null) {
            Row(
                modifier = Modifier
                    .squircleSurface(color = Color.Transparent, cornerRadius = StoreTokens.Radius.chip)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable(onClick = onAction)
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = actionLabel,
                    color = colors.accent,
                    style = MiuixTheme.textStyles.footnote1,
                    fontWeight = FontWeight.Medium,
                )
                Icon(
                    painter = rememberSymbolPainter(MiuixIcons.Symbol.ChevronForward),
                    contentDescription = null,
                    tint = colors.accent,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}

/**
 * Centered empty/error placeholder with clear user-facing explanation and optional recovery action.
 */
@Composable
fun PlaceholderMessage(
    icon: VariableSymbol = MiuixIcons.Symbol.Info,
    title: String,
    explanation: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = StoreTokens.colors()
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = StoreTokens.Space.xxl, horizontal = StoreTokens.Space.lg),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.widthIn(max = 400.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(StoreTokens.Space.sm),
        ) {
            Icon(
                painter = rememberSymbolPainter(icon),
                contentDescription = null,
                tint = colors.textMuted,
                modifier = Modifier.size(36.dp),
            )
            Text(
                text = title,
                color = colors.textPrimary,
                style = MiuixTheme.textStyles.title4,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = explanation,
                color = colors.textMuted,
                style = MiuixTheme.textStyles.body2,
            )
            if (actionLabel != null && onAction != null) {
                Spacer(Modifier.height(StoreTokens.Space.xs))
                DesktopActionButton(
                    text = actionLabel,
                    onClick = onAction,
                    primary = true,
                    pill = true,
                )
            }
        }
    }
}

/**
 * Non-modal actionable inline notice (used only for user action feedback or actionable errors).
 */
@Composable
fun InlineStatusBanner(
    message: String,
    isError: Boolean = false,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    dismissLabel: String? = null,
    onDismiss: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = StoreTokens.colors()
    val bg = if (isError) colors.statusDangerBg else colors.surface
    val fg = if (isError) colors.statusDangerFg else colors.textPrimary

    Row(
        modifier = modifier
            .fillMaxWidth()
            .squircleBackground(color = bg, cornerRadius = StoreTokens.Radius.control)
            .padding(horizontal = StoreTokens.Space.md, vertical = StoreTokens.Space.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(StoreTokens.Space.sm),
    ) {
        Icon(
            painter = rememberSymbolPainter(MiuixIcons.Symbol.Info),
            contentDescription = null,
            tint = if (isError) fg else colors.accent,
            modifier = Modifier.size(StoreTokens.IconSize.small),
        )
        Text(
            text = message,
            color = fg,
            style = MiuixTheme.textStyles.footnote1,
            modifier = Modifier.weight(1f),
        )
        if (actionLabel != null && onAction != null) {
            Text(
                text = actionLabel,
                color = if (isError) fg else colors.accent,
                style = MiuixTheme.textStyles.footnote1,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable(onClick = onAction)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
        if (dismissLabel != null && onDismiss != null) {
            Text(
                text = dismissLabel,
                color = colors.textMuted,
                style = MiuixTheme.textStyles.footnote1,
                modifier = Modifier
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable(onClick = onDismiss)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
    }
}

/**
 * Structured renderer for AppStream [RichText] preserving paragraphs, lists, inline code, and emphasis.
 */
@Composable
fun RichTextContent(
    richText: RichText,
    modifier: Modifier = Modifier,
) {
    val colors = StoreTokens.colors()
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(StoreTokens.Space.sm),
    ) {
        for (block in richText.blocks) {
            when (block) {
                is RichTextBlock.Paragraph -> {
                    Text(
                        text = buildInlineAnnotatedString(block.inlines, colors),
                        style = MiuixTheme.textStyles.body2,
                        color = colors.textSecondary,
                    )
                }
                is RichTextBlock.UnorderedList -> {
                    Column(verticalArrangement = Arrangement.spacedBy(StoreTokens.Space.xxs)) {
                        for (item in block.items) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(StoreTokens.Space.sm),
                                verticalAlignment = Alignment.Top,
                                modifier = Modifier.padding(start = StoreTokens.Space.sm),
                            ) {
                                Text(
                                    text = "•",
                                    color = colors.textMuted,
                                    style = MiuixTheme.textStyles.body2,
                                )
                                Text(
                                    text = buildInlineAnnotatedString(item.inlines, colors),
                                    style = MiuixTheme.textStyles.body2,
                                    color = colors.textSecondary,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
                is RichTextBlock.OrderedList -> {
                    Column(verticalArrangement = Arrangement.spacedBy(StoreTokens.Space.xxs)) {
                        block.items.forEachIndexed { idx, item ->
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(StoreTokens.Space.sm),
                                verticalAlignment = Alignment.Top,
                                modifier = Modifier.padding(start = StoreTokens.Space.sm),
                            ) {
                                Text(
                                    text = "${idx + 1}.",
                                    color = colors.textMuted,
                                    style = MiuixTheme.textStyles.body2,
                                )
                                Text(
                                    text = buildInlineAnnotatedString(item.inlines, colors),
                                    style = MiuixTheme.textStyles.body2,
                                    color = colors.textSecondary,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun buildInlineAnnotatedString(
    inlines: List<RichTextInline>,
    colors: StoreTokens.SemanticColors,
) = buildAnnotatedString {
    for (inline in inlines) {
        when (inline) {
            is RichTextInline.Text -> append(inline.text)
            is RichTextInline.Code -> withStyle(
                SpanStyle(
                    fontFamily = FontFamily.Monospace,
                    background = colors.subtleSurface,
                    color = colors.textPrimary,
                )
            ) {
                append(" ${inline.text} ")
            }
            is RichTextInline.Emphasis -> withStyle(
                SpanStyle(fontStyle = FontStyle.Italic, fontWeight = FontWeight.Medium, color = colors.textPrimary)
            ) {
                append(inline.text)
            }
            is RichTextInline.Link -> withStyle(
                SpanStyle(
                    color = colors.accent,
                    textDecoration = TextDecoration.Underline,
                )
            ) {
                append(inline.text.ifBlank { inline.href })
            }
        }
    }
}

/**
 * Responsive multi-column grid row helper usable inside a parent [LazyColumn].
 */
@Composable
fun ResponsiveAppGridChunk(
    items: List<ComponentSummary>,
    columns: Int,
    locale: LocalePreference,
    mediaLoader: StoreMediaLoader,
    onOpenApp: (ComponentSummary) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(StoreTokens.Space.sm),
    ) {
        for (col in 0 until columns) {
            val item = items.getOrNull(col)
            if (item != null) {
                AppGridItem(
                    summary = item,
                    locale = locale,
                    mediaLoader = mediaLoader,
                    onClick = { onOpenApp(item) },
                    modifier = Modifier.weight(1f),
                )
            } else {
                Spacer(Modifier.weight(1f))
            }
        }
    }
}
