@file:Suppress("DEPRECATION")

package io.prismy.app.ui.dialogs

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import io.prismy.app.clipboard.ClipboardReadResult
import io.prismy.app.state.AppState
import io.prismy.app.ui.PrismIcon
import io.prismy.app.ui.components.AccentButton
import io.prismy.app.ui.components.GhostIconButton
import io.prismy.app.ui.components.Pill
import io.prismy.app.ui.components.formatSubscriptionDate
import io.prismy.app.ui.text.textEditingShortcuts
import io.prismy.app.ui.image.ProxiedImageLoader
import io.prismy.core.music.auth.GoogleAccountStatus
import io.prismy.core.storage.CacheMigrationAction
import io.prismy.core.storage.CacheMigrationResult
import kotlinx.coroutines.launch
import java.nio.file.Files
import java.nio.file.Path

private val fieldColors
    @Composable get() = OutlinedTextFieldDefaults.colors(
        focusedTextColor = MaterialTheme.colorScheme.onSurface,
        unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
        focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f),
        cursorColor = MaterialTheme.colorScheme.onSurface,
        focusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
        unfocusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
        focusedPlaceholderColor = MaterialTheme.colorScheme.onSurfaceVariant,
        unfocusedPlaceholderColor = MaterialTheme.colorScheme.onSurfaceVariant,
        focusedBorderColor = MaterialTheme.colorScheme.onSurfaceVariant,
        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
    )

/**
 * In-window modal layer. The scrim is a sibling behind the card; the card itself consumes clicks
 * (without ripple) so a click on a button never falls through to the scrim and closes the dialog.
 */
@Composable
fun ModalLayer(
    onDismiss: () -> Unit,
    content: @Composable () -> Unit,
) {
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.62f))
                .pointerInput(Unit) { detectTapGestures { onDismiss() } },
        )
        Box(
            Modifier
                .align(Alignment.Center)
                .width(700.dp)
                .heightIn(max = 760.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(MaterialTheme.colorScheme.surface)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(24.dp))
                .clickable(
                    indication = null,
                    interactionSource = remember { MutableInteractionSource() },
                ) { },
        ) {
            content()
        }
    }
}

@Composable
private fun DialogScaffold(
    title: String,
    onClose: () -> Unit,
    content: @Composable () -> Unit,
) {
    Column(
        Modifier.fillMaxSize().padding(26.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            GhostIconButton(PrismIcon.CLOSE, "Закрыть", onClick = onClose)
        }
        content()
    }
}

@Composable
private fun ImportField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    state: AppState,
    singleLine: Boolean = false,
    masked: Boolean = false,
) {
    val scope = rememberCoroutineScope()
    var fieldValue by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
    LaunchedEffect(value) {
        if (fieldValue.text != value) fieldValue = TextFieldValue(value, TextRange(value.length))
    }
    OutlinedTextField(
        value = fieldValue,
        onValueChange = { updated ->
            fieldValue = updated
            onValueChange(updated.text)
        },
        label = { Text(label) },
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp, max = 140.dp)
            .onFocusChanged { state.textInputFocused = it.isFocused }
            .textEditingShortcuts(
                value = fieldValue,
                onValueChange = { updated ->
                    fieldValue = updated
                    onValueChange(updated.text)
                },
                clipboard = state.clipboard,
                scope = scope,
                onClipboardError = state::showMessage,
            ),
        textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
        maxLines = if (singleLine) 1 else 4,
        singleLine = singleLine,
        visualTransformation = if (masked) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        colors = fieldColors,
    )
}

private fun pasteInto(state: AppState, setValue: (String) -> Unit) {
    state.scope.launch {
        when (val result = state.clipboard.readText()) {
            is ClipboardReadResult.Text -> setValue(result.value.trim())
            is ClipboardReadResult.Failure -> state.showMessage(
                "Не удалось прочитать буфер обмена: ${result.reason}",
            )
        }
    }
}

@Composable
fun AccountDialog(state: AppState, loader: ProxiedImageLoader) {
    val scope = rememberCoroutineScope()
    val account by state.account.collectAsState()
    val cookies by state.drafts.cookies.collectAsState()
    val filePath by state.drafts.cookieFile.collectAsState()
    var busy by remember { mutableStateOf(false) }

    DialogScaffold("Аккаунт YouTube Music", onClose = state::closeAccountDialog) {
        Text(
            "Вставьте строку Cookie из music.youtube.com или укажите cookies.txt. Значения не логируются и сохраняются только в зашифрованном хранилище.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            when (account) {
                GoogleAccountStatus.Anonymous -> "Сейчас: анонимный режим"
                is GoogleAccountStatus.Authenticated -> "Сейчас: ${(account as GoogleAccountStatus.Authenticated).accountName ?: "аккаунт подключён"}"
                is GoogleAccountStatus.SessionExpired -> "Сейчас: сессия истекла"
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text("Вход через браузер", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Pill("Открыть music.youtube.com в браузере") { state.openBrowserLogin() }
        }
        var browserId by remember { mutableStateOf("firefox") }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            io.prismy.app.BrowserCookieImporter.browsers.forEach { browser ->
                Pill(browser.label, selected = browserId == browser.id, onClick = { browserId = browser.id })
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Подхватить вход из браузера") {
                busy = true
                state.importBrowserCookies(browserId) { busy = false }
            }
        }
        Text(
            "Chrome/Brave/Chromium требуют yt-dlp; Firefox/Zen/LibreWolf читаются напрямую. Ручной Cookie/cookies.txt — запасной вариант.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text("Или строка Cookie", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface)
        ImportField(
            value = cookies,
            onValueChange = state.drafts::setCookies,
            label = "Cookie",
            state = state,
            masked = true,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Вставить из буфера") {
                pasteInto(state, state.drafts::setCookies)
            }
            Pill("Очистить") { state.drafts.clearCookies() }
            Pill("Импортировать") {
                if (cookies.isNotBlank()) {
                    busy = true
                    state.importCookies(cookies) { ok ->
                        busy = false
                        if (ok) state.drafts.clearCookies()
                    }
                }
            }
        }
        Text("Или файл cookies.txt", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface)
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            var fileValue by remember { mutableStateOf(TextFieldValue(filePath, TextRange(filePath.length))) }
            LaunchedEffect(filePath) {
                if (fileValue.text != filePath) fileValue = TextFieldValue(filePath, TextRange(filePath.length))
            }
            OutlinedTextField(
                value = fileValue,
                onValueChange = { updated ->
                    fileValue = updated
                    state.drafts.setCookieFile(updated.text)
                },
                label = { Text("Путь к файлу") },
                singleLine = true,
                modifier = Modifier
                    .weight(1f)
                    .onFocusChanged { state.textInputFocused = it.isFocused }
                    .textEditingShortcuts(
                        value = fileValue,
                        onValueChange = { updated ->
                            fileValue = updated
                            state.drafts.setCookieFile(updated.text)
                        },
                        clipboard = state.clipboard,
                        scope = scope,
                        onClipboardError = state::showMessage,
                    ),
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                colors = fieldColors,
            )
            AccentButton("Импортировать файл") {
                if (filePath.isNotBlank()) {
                    busy = true
                    scope.launch {
                        val raw = runCatching { Files.readString(Path.of(filePath)) }.getOrNull()
                        if (raw == null) {
                            state.showMessage("Не удалось прочитать файл")
                            busy = false
                        } else {
                            state.importCookies(raw) { ok ->
                                busy = false
                                if (ok) {
                                    state.drafts.clearCookies()
                                    state.drafts.setCookieFile("")
                                }
                            }
                        }
                    }
                }
            }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (account !is GoogleAccountStatus.Anonymous) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill("Выйти из аккаунта") { state.logoutAccount() }
            }
        }
    }
}

@Composable
fun VpnDialog(state: AppState) {
    val scope = rememberCoroutineScope()
    val locations by state.locations.collectAsState()
    val subscription by state.subscription.collectAsState()
    val pings by state.pings.collectAsState()
    val pinging by state.pinging.collectAsState()
    val vpnState by state.vpnState.collectAsState()
    val link by state.drafts.vpnLink.collectAsState()
    val vpnFile by state.drafts.vpnFile.collectAsState()

    DialogScaffold("VPN (Happ)", onClose = state::closeVpnDialog) {
        Text(
            "Вставьте happ://-ссылку или файл с ней. Ссылка обрабатывается локально и не логируется.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ImportField(
            value = link,
            onValueChange = state.drafts::setVpnLink,
            label = "happ://…",
            state = state,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Вставить из буфера") { pasteInto(state, state.drafts::setVpnLink) }
            Pill("Очистить") { state.drafts.clearVpn() }
            AccentButton("Импортировать") {
                if (link.isNotBlank()) {
                    state.importVpnLink(link) { ok -> if (ok) state.drafts.clearVpn() }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            AccentButton("Импортировать из файла") {
                scope.launch {
                    val path = state.filePicker.pick("Выберите файл с happ-ссылкой")
                    if (path != null) {
                        state.drafts.setVpnFile(path.toString())
                        val raw = runCatching { Files.readString(path) }.getOrNull()
                        if (raw.isNullOrBlank()) {
                            state.showMessage("Файл пуст или не читается")
                        } else {
                            state.importVpnLink(raw) { ok ->
                                if (ok) {
                                    state.drafts.clearVpn()
                                    state.drafts.clearVpnFile()
                                }
                            }
                        }
                    }
                }
            }
            Pill("Direct") { state.useDirect() }
            Pill(if (pinging) "Пингуем…" else "Пинг всех", onClick = state::pingAll)
        }
        if (vpnFile.isNotBlank()) {
            Text("Файл: $vpnFile", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        subscription?.let { sub ->
            Text(sub.metadata.title ?: "Подписка", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
            sub.metadata.userInfo?.let { info ->
                Text(
                    "Трафик: ${info.usedBytes ?: 0} / ${info.totalBytes ?: 0} · до ${formatSubscriptionDate(info.expireEpochSeconds)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Pill("Обновить подписку") { state.refreshSubscription() }
        }
        Column(Modifier.heightIn(max = 330.dp).verticalScroll(rememberScrollState())) {
            locations.forEach { location ->
                val running = (vpnState as? io.prismy.core.vpn.VpnState.Running)?.location?.id == location.id
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (running) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent)
                        .clickable { state.connect(location.id) }
                        .padding(horizontal = 10.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(location.remarks, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                    Text(
                        pings[location.id]?.let { "$it мс" } ?: location.lastPingMs?.let { "$it мс" } ?: "—",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
fun CacheMigrationDialog(state: AppState) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(0) }
    var result by remember { mutableStateOf<CacheMigrationResult?>(null) }
    var action by remember { mutableStateOf<CacheMigrationAction?>(null) }

    DialogScaffold("Сменить папку кэша", onClose = state::closeCacheDialog) {
        Text(
            "Выберите папку и режим переноса. Недоступная папка не изменит текущий кэш.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (!busy) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill("Перенести существующие") { action = CacheMigrationAction.MOVE_EXISTING }
                Pill("Индексировать существующие") { action = CacheMigrationAction.INDEX_EXISTING }
                Pill("Начать с пустой") { action = CacheMigrationAction.START_EMPTY }
            }
            action?.let { chosen ->
                Text("Режим: ${chosen.name}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
                AccentButton("Выбрать папку и выполнить") {
                    busy = true
                    progress = 0
                    result = null
                    scope.launch {
                        val outcome = state.changeCacheDirectory(chosen) { progress = it }
                        result = outcome
                        busy = false
                    }
                }
            }
        } else {
            LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
            Text("$progress%", color = MaterialTheme.colorScheme.onSurface)
        }
        result?.let {
            when (it) {
                is CacheMigrationResult.Success -> Text("Готово: ${it.root}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
                is CacheMigrationResult.Failure -> Text("Ошибка: ${it.reason}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}
