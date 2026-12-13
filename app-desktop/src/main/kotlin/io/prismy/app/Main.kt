@file:Suppress("UNUSED_EXPRESSION", "UNUSED_VALUE", "UNNECESSARY_NOT_NULL_ASSERTION")

package io.prismy.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import io.prismy.app.state.AppState
import io.prismy.app.state.ShortcutGuard
import io.prismy.app.ui.PrismyRoot
import io.prismy.app.ui.image.ProxiedImageLoader
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.awt.Dimension

private fun ignore(block: () -> Unit) {
    try {
        block()
    } catch (_: Throwable) {
    }
}

private suspend fun ignoreSuspend(block: suspend () -> Unit) {
    try {
        block()
    } catch (_: Throwable) {
    }
}

fun main() {
    if (System.getenv("PRISMY_VERIFY_RUNTIME") == "1") {
        RuntimeProbe.verify()
        return
    }
    application {
    val windowState = rememberWindowState(size = DpSize(1280.dp, 800.dp))
    val scope = rememberCoroutineScope()
    var container by remember { mutableStateOf<AppContainer?>(null) }
    var state by remember { mutableStateOf<AppState?>(null) }
    var loader by remember { mutableStateOf<ProxiedImageLoader?>(null) }
    var startupError by remember { mutableStateOf<String?>(null) }
    var closing by remember { mutableStateOf(false) }
    val searchFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        runCatching { AppContainer.create() }
            .onSuccess { created ->
                container = created
                val appState = AppState(created)
                state = appState
                loader = ProxiedImageLoader(created.imageClient, { created.cacheRoot })
                // Reconnect the last VPN location before the first network Home/Library load.
                created.start(created.currentPreferences)
                appState.initialize()
                Runtime.getRuntime().addShutdownHook(
                    Thread({
                        ignore { runBlocking { created.shutdown() } }
                    }, "prismy-app-shutdown"),
                )
            }
            .onFailure { startupError = it.message ?: it::class.simpleName ?: "startup failed" }
    }

    Window(
        onCloseRequest = {
            if (closing) return@Window
            closing = true
            scope.launch {
                ignore { state?.close() }
                ignoreSuspend { container?.shutdown() }
                exitApplication()
            }
        },
        title = "Prismy",
        state = windowState,
        onPreviewKeyEvent = { event ->
            if (event.type == KeyEventType.KeyDown) {
                val currentState = state
                val guard = ShortcutGuard(
                    dialogOpen = currentState != null &&
                        (currentState.accountDialog.value || currentState.vpnDialog.value || currentState.cacheDialog.value),
                    textInputFocused = currentState?.textInputFocused == true,
                )
                when {
                    guard.allowsSearchFocus() && (event.isCtrlPressed || event.isMetaPressed) && event.key == Key.K -> {
                        searchFocus.requestFocus()
                        true
                    }
                    event.key == Key.Escape && currentState != null && guard.allowsEscapeNavigation() -> {
                        when {
                                currentState.nowPlayingOpen.value -> { currentState.closeNowPlaying(); true }
                                currentState.cacheDialog.value -> { currentState.closeCacheDialog(); true }
                                currentState.accountDialog.value -> { currentState.closeAccountDialog(); true }
                            currentState.vpnDialog.value -> { currentState.closeVpnDialog(); true }
                            currentState.detail.value != null -> { currentState.closeDetail(); true }
                            else -> false
                        }
                    }
                    event.key == Key.Spacebar && currentState != null && guard.allowsSpacePlayPause() -> {
                        currentState.togglePlayPause()
                        true
                    }
                    else -> false
                }
            } else {
                false
            }
        },
    ) {
        LaunchedEffect(Unit) {
            window.minimumSize = Dimension(1000, 680)
        }
        val currentContainer = container
        val currentState = state
        val currentLoader = loader
        when {
            startupError != null -> StartupScreen("Не удалось запустить Prismy: $startupError")
            currentContainer == null || currentState == null || currentLoader == null -> StartupScreen("Запускаем Prismy…")
            else -> PrismyRoot(currentContainer, currentState, currentLoader, searchFocus)
        }
    }
    }
}

@Composable
private fun StartupScreen(message: String) {
    Surface(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Prismy", style = MaterialTheme.typography.headlineLarge)
                Text(message, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}
