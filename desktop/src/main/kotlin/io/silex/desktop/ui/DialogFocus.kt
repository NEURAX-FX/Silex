package io.silex.desktop.ui

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import top.yukonga.miuix.kmp.utils.overScrollVertical

/**
 * Overlay focus isolation, Escape/Tab navigation, and trigger focus restoration
 * following the Miuix Skill overlay guide.
 */
internal class DialogFocus(
    private val fallback: FocusRequester? = null,
) {
    private var trigger: FocusRequester? = null
    val first = FocusRequester()
    val close = FocusRequester()
    private var active by mutableStateOf(false)

    val background: Modifier
        get() = Modifier
            .focusProperties {
                onEnter = {
                    if (active) {
                        cancelFocusChange()
                    }
                }
            }
            .focusGroup()
            .then(if (active) Modifier.clearAndSetSemantics { } else Modifier)

    @Composable
    fun triggerModifier(): Modifier {
        val requester = remember { FocusRequester() }
        DisposableEffect(this, requester) {
            trigger = requester
            onDispose {
                if (trigger === requester) {
                    trigger = null
                }
            }
        }
        return Modifier.focusRequester(requester)
    }

    fun restore() {
        active = false
        if (trigger?.requestFocus() != true) {
            fallback?.requestFocus()
        }
    }

    @Composable
    fun Panel(
        show: Boolean,
        onDismiss: () -> Unit,
        modifier: Modifier = Modifier,
        initial: FocusRequester = close,
        content: @Composable ColumnScope.() -> Unit,
    ) {
        val manager = LocalFocusManager.current
        DisposableEffect(this) {
            onDispose { active = false }
        }
        LaunchedEffect(this, show) {
            if (show) {
                active = true
                try { initial.requestFocus() } catch (_: Throwable) {}
            }
        }
        NavigationBackHandler(
            state = rememberNavigationEventState(NavigationEventInfo.None),
            isBackEnabled = !show,
            onBackCompleted = onDismiss,
        )
        Column(
            modifier = modifier
                .onPreviewKeyEvent { event ->
                    if (!show) return@onPreviewKeyEvent true
                    when (event.key) {
                        Key.Escape -> {
                            if (event.type == KeyEventType.KeyUp) {
                                onDismiss()
                            }
                            true
                        }
                        Key.Tab -> {
                            if (event.type == KeyEventType.KeyDown) {
                                val direction = if (event.isShiftPressed) {
                                    FocusDirection.Previous
                                } else {
                                    FocusDirection.Next
                                }
                                manager.moveFocus(direction)
                            }
                            true
                        }
                        else -> false
                    }
                }
                .focusGroup()
                .overScrollVertical()
                .verticalScroll(
                    state = rememberScrollState(),
                    overscrollEffect = null,
                ),
            content = content,
        )
    }
}
