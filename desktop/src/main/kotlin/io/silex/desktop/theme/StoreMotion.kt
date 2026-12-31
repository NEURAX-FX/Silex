package io.silex.desktop.theme

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize

/**
 * Global reduced-motion toggle. When `true`, all [StoreMotion] specs collapse to [snap]
 * automatically without touching any feature screen or component.
 */
val LocalReducedMotion = staticCompositionLocalOf { false }

/**
 * Centralized animation manager for Silex Desktop.
 *
 * All durations, easing curves, spring physics, and semantic transitions live here so every
 * screen and interaction shares one cohesive feel and zero ad-hoc `tween(...)` calls scatter
 * across UI files. Specs are pre-allocated as immutable singletons to avoid per-recomposition
 * allocations.
 */
object StoreMotion {

    object Duration {
        const val instant: Int = 90
        const val fast: Int = 150
        const val normal: Int = 220
        const val moderate: Int = 260
    }

    object Curve {
        /** Crisp start, smooth settle (desktop-grade standard curve). */
        val standard: Easing = CubicBezierEasing(0.20f, 0.0f, 0.0f, 1.0f)

        /** Decelerate for entering surfaces, drawers, and disclosures. */
        val enter: Easing = CubicBezierEasing(0.05f, 0.70f, 0.10f, 1.0f)

        /** Quick exit without lingering lag. */
        val exit: Easing = CubicBezierEasing(0.30f, 0.0f, 0.80f, 0.15f)
    }

    object Spec {
        val colorInstant: FiniteAnimationSpec<Color> =
            tween(durationMillis = Duration.instant, easing = Curve.standard)

        val colorFast: FiniteAnimationSpec<Color> =
            tween(durationMillis = Duration.fast, easing = Curve.standard)

        val colorNormal: FiniteAnimationSpec<Color> =
            tween(durationMillis = Duration.normal, easing = Curve.standard)

        val floatFast: FiniteAnimationSpec<Float> =
            tween(durationMillis = Duration.fast, easing = Curve.standard)

        val floatNormal: FiniteAnimationSpec<Float> =
            tween(durationMillis = Duration.normal, easing = Curve.standard)

        val floatEnter: FiniteAnimationSpec<Float> =
            tween(durationMillis = Duration.normal, easing = Curve.enter)

        val floatExit: FiniteAnimationSpec<Float> =
            tween(durationMillis = Duration.fast, easing = Curve.exit)

        val dpSnappy: FiniteAnimationSpec<Dp> =
            spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 560f)

        val scalePress: FiniteAnimationSpec<Float> =
            spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 700f)

        val sizeEnter: FiniteAnimationSpec<IntSize> =
            tween(durationMillis = Duration.normal, easing = Curve.enter)

        val sizeExit: FiniteAnimationSpec<IntSize> =
            tween(durationMillis = Duration.fast, easing = Curve.exit)

        val offsetEnter: FiniteAnimationSpec<IntOffset> =
            tween(durationMillis = Duration.normal, easing = Curve.enter)

        val offsetExit: FiniteAnimationSpec<IntOffset> =
            tween(durationMillis = Duration.fast, easing = Curve.exit)

        val drawerOffsetEnter: FiniteAnimationSpec<IntOffset> =
            tween(durationMillis = Duration.moderate, easing = Curve.enter)

        val drawerOffsetExit: FiniteAnimationSpec<IntOffset> =
            tween(durationMillis = Duration.fast, easing = Curve.exit)
    }

    /** Semantic transition presets shared across shell, pages, and components. */
    object Transitions {

        /** Main content pane route transition: crisp fade + minimal settle without heavy motion. */
        fun pageSwitch(reduced: Boolean = false): ContentTransform = if (reduced) {
            EnterTransition.None togetherWith ExitTransition.None
        } else {
            (fadeIn(animationSpec = Spec.floatEnter) +
                scaleIn(initialScale = 0.992f, animationSpec = Spec.floatEnter)) togetherWith
                fadeOut(animationSpec = Spec.floatExit)
        }

        /** Horizontal tab content transition (e.g., AppDetail Overview / Releases / Technical). */
        fun tabSwitch(forward: Boolean, reduced: Boolean = false): ContentTransform = if (reduced) {
            EnterTransition.None togetherWith ExitTransition.None
        } else {
            val dir = if (forward) 1 else -1
            (fadeIn(animationSpec = Spec.floatEnter) +
                slideInHorizontally(animationSpec = Spec.offsetEnter) { dir * (it / 24).coerceAtMost(28) }) togetherWith
                (fadeOut(animationSpec = Spec.floatExit) +
                    slideOutHorizontally(animationSpec = Spec.offsetExit) { -dir * (it / 32).coerceAtMost(20) })
        }

        /** Short crossfade for CTA label changes ("复制安装命令" -> "已复制"). */
        fun buttonLabel(reduced: Boolean = false): ContentTransform = if (reduced) {
            EnterTransition.None togetherWith ExitTransition.None
        } else {
            fadeIn(animationSpec = Spec.floatFast) togetherWith
                fadeOut(animationSpec = tween(Duration.instant, easing = Curve.exit))
        }

        /** Wide desktop sidebar collapse / expand. */
        fun sidebarEnter(reduced: Boolean = false): EnterTransition = if (reduced) {
            EnterTransition.None
        } else {
            expandHorizontally(animationSpec = Spec.sizeEnter, expandFrom = Alignment.Start) +
                fadeIn(animationSpec = Spec.floatEnter)
        }

        fun sidebarExit(reduced: Boolean = false): ExitTransition = if (reduced) {
            ExitTransition.None
        } else {
            shrinkHorizontally(animationSpec = Spec.sizeExit, shrinkTowards = Alignment.Start) +
                fadeOut(animationSpec = Spec.floatExit)
        }

        /** Compact overlay drawer backdrop + slide-in panel. */
        fun drawerBackdropEnter(reduced: Boolean = false): EnterTransition = if (reduced) {
            EnterTransition.None
        } else {
            fadeIn(animationSpec = Spec.floatEnter)
        }

        fun drawerBackdropExit(reduced: Boolean = false): ExitTransition = if (reduced) {
            ExitTransition.None
        } else {
            fadeOut(animationSpec = Spec.floatExit)
        }

        fun drawerPanelEnter(reduced: Boolean = false, fromEnd: Boolean = false): EnterTransition = if (reduced) {
            EnterTransition.None
        } else {
            slideInHorizontally(animationSpec = Spec.drawerOffsetEnter) { if (fromEnd) it else -it }
        }

        fun drawerPanelExit(reduced: Boolean = false, fromEnd: Boolean = false): ExitTransition = if (reduced) {
            ExitTransition.None
        } else {
            slideOutHorizontally(animationSpec = Spec.drawerOffsetExit) { if (fromEnd) it else -it }
        }

        /** Detail page scroll-sticky compact header bar. */
        fun stickyHeaderEnter(reduced: Boolean = false): EnterTransition = if (reduced) {
            EnterTransition.None
        } else {
            fadeIn(animationSpec = Spec.floatFast) +
                slideInVertically(animationSpec = Spec.offsetEnter) { -it / 2 }
        }

        fun stickyHeaderExit(reduced: Boolean = false): ExitTransition = if (reduced) {
            ExitTransition.None
        } else {
            fadeOut(animationSpec = Spec.floatExit) +
                slideOutVertically(animationSpec = Spec.offsetExit) { -it / 2 }
        }

        /** Vertical disclosure panels (advanced filters, keyboard shortcuts, inline notices). */
        fun disclosureEnter(reduced: Boolean = false): EnterTransition = if (reduced) {
            EnterTransition.None
        } else {
            expandVertically(animationSpec = Spec.sizeEnter, expandFrom = Alignment.Top) +
                fadeIn(animationSpec = Spec.floatEnter)
        }

        fun disclosureExit(reduced: Boolean = false): ExitTransition = if (reduced) {
            ExitTransition.None
        } else {
            shrinkVertically(animationSpec = Spec.sizeExit, shrinkTowards = Alignment.Top) +
                fadeOut(animationSpec = Spec.floatExit)
        }
    }

    @Composable
    fun animateColor(
        targetValue: Color,
        spec: AnimationSpec<Color> = Spec.colorFast,
        label: String = "motion-color",
    ): State<Color> {
        val reduced = LocalReducedMotion.current
        return animateColorAsState(
            targetValue = targetValue,
            animationSpec = if (reduced) snap() else spec,
            label = label,
        )
    }

    @Composable
    fun animateDp(
        targetValue: Dp,
        spec: AnimationSpec<Dp> = Spec.dpSnappy,
        label: String = "motion-dp",
    ): State<Dp> {
        val reduced = LocalReducedMotion.current
        return animateDpAsState(
            targetValue = targetValue,
            animationSpec = if (reduced) snap() else spec,
            label = label,
        )
    }

    @Composable
    fun animateFloat(
        targetValue: Float,
        spec: AnimationSpec<Float> = Spec.floatFast,
        label: String = "motion-float",
    ): State<Float> {
        val reduced = LocalReducedMotion.current
        return animateFloatAsState(
            targetValue = targetValue,
            animationSpec = if (reduced) snap() else spec,
            label = label,
        )
    }

    /** Subtle tactile press scale (0.97f when pressed, 1f at rest) using snappy spring physics. */
    @Composable
    fun animatePressScale(
        pressed: Boolean,
        pressedScale: Float = 0.97f,
        label: String = "motion-press-scale",
    ): State<Float> {
        val reduced = LocalReducedMotion.current
        return animateFloatAsState(
            targetValue = if (pressed) pressedScale else 1f,
            animationSpec = if (reduced) snap() else Spec.scalePress,
            label = label,
        )
    }
}
