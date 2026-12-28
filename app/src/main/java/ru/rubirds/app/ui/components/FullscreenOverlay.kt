package ru.rubirds.app.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import java.util.UUID

/**
 * Renders fullscreen overlays directly inside MainActivity's window hierarchy
 * instead of a separate Android Dialog window. This guarantees consistent
 * WindowInsets (statusBars, displayCutout, navigationBars) on Android 15/16
 * forced edge-to-edge (including Xiaomi HyperOS / MIUI 3-button navigation).
 */
class FullscreenOverlayState {
    internal class Entry(
        val id: String,
        val onDismiss: MutableState<() -> Unit>,
        val content: MutableState<@Composable () -> Unit>,
    )

    internal val entries = mutableStateListOf<Entry>()

    internal fun attach(
        id: String,
        onDismiss: () -> Unit,
        content: @Composable () -> Unit,
    ) {
        val existing = entries.firstOrNull { it.id == id }
        if (existing != null) {
            existing.onDismiss.value = onDismiss
            existing.content.value = content
        } else {
            entries.add(Entry(id, mutableStateOf(onDismiss), mutableStateOf(content)))
        }
    }

    internal fun detach(id: String) {
        entries.removeAll { it.id == id }
    }
}

val LocalFullscreenOverlayState = staticCompositionLocalOf<FullscreenOverlayState?> { null }

@Composable
fun FullscreenOverlayHost(
    state: FullscreenOverlayState,
    modifier: Modifier = Modifier,
) {
    state.entries.forEachIndexed { idx, entry ->
        key(entry.id) {
            // Register BackHandler per overlay entry so it is always pushed AFTER the opener screen's
            // BackHandler in OnBackPressedDispatcher (closing only the overlay on system Back).
            BackHandler(enabled = idx == state.entries.lastIndex) {
                entry.onDismiss.value()
            }
            Box(
                modifier = modifier
                    .fillMaxSize()
                    .zIndex(100f + idx),
            ) {
                entry.content.value()
            }
        }
    }
}

@Composable
fun FullscreenOverlay(
    onDismissRequest: () -> Unit,
    content: @Composable () -> Unit,
) {
    val host = LocalFullscreenOverlayState.current
    if (host == null) {
        // Fallback if used outside MainActivity (e.g. Compose previews)
        Dialog(
            onDismissRequest = onDismissRequest,
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            content()
        }
        return
    }
    val id = remember { UUID.randomUUID().toString() }
    val latestDismiss by rememberUpdatedState(onDismissRequest)
    val latestContent by rememberUpdatedState(content)

    SideEffect {
        host.attach(id, latestDismiss, latestContent)
    }
    DisposableEffect(host, id) {
        host.attach(id, latestDismiss, latestContent)
        onDispose {
            host.detach(id)
        }
    }
}
