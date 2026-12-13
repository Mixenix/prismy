package io.prismy.app.ui.text

import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import io.prismy.app.clipboard.ClipboardReadResult
import io.prismy.app.clipboard.DesktopClipboard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.awt.event.KeyEvent as AwtKeyEvent

fun selectAllText(value: TextFieldValue): TextFieldValue =
    value.copy(selection = TextRange(0, value.text.length))

fun pasteText(value: TextFieldValue, clipboardText: String): TextFieldValue {
    val text = clipboardText.trim()
    if (text.isEmpty()) return value
    val start = value.selection.min.coerceIn(0, value.text.length)
    val end = value.selection.max.coerceIn(0, value.text.length)
    val updated = value.text.replaceRange(start, end, text)
    return TextFieldValue(updated, TextRange(start + text.length))
}

fun selectedText(value: TextFieldValue): String =
    value.text.substring(
        value.selection.min.coerceIn(0, value.text.length),
        value.selection.max.coerceIn(0, value.text.length),
    )

fun cutText(value: TextFieldValue): Pair<TextFieldValue, String>? {
    val selected = selectedText(value)
    if (selected.isEmpty()) return null
    val start = value.selection.min.coerceIn(0, value.text.length)
    val updated = value.text.removeRange(start, value.selection.max.coerceIn(0, value.text.length))
    return TextFieldValue(updated, TextRange(start)) to selected
}

private enum class EditingShortcut { SELECT_ALL, COPY, PASTE, CUT }

private fun physicalEditingShortcut(event: KeyEvent): EditingShortcut? {
    if (!event.isCtrlPressed && !event.isMetaPressed) return null
    val awt = event.nativeKeyEvent as? AwtKeyEvent ?: return null
    return when (awt.keyCode) {
        AwtKeyEvent.VK_A -> EditingShortcut.SELECT_ALL
        AwtKeyEvent.VK_C -> EditingShortcut.COPY
        AwtKeyEvent.VK_V -> EditingShortcut.PASTE
        AwtKeyEvent.VK_X -> EditingShortcut.CUT
        else -> null
    }
}

/** Ctrl+A/C/V/X by physical AWT key code; ordinary typing is never consumed. */
fun Modifier.textEditingShortcuts(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    clipboard: DesktopClipboard,
    scope: CoroutineScope,
    onClipboardError: (String) -> Unit = {},
): Modifier = onPreviewKeyEvent { event ->
    when (physicalEditingShortcut(event)) {
        EditingShortcut.SELECT_ALL -> {
            onValueChange(selectAllText(value))
            true
        }
        EditingShortcut.COPY -> {
            val selected = selectedText(value)
            if (selected.isEmpty()) false else {
                clipboard.writeText(selected)
                true
            }
        }
        EditingShortcut.CUT -> {
            val cut = cutText(value) ?: return@onPreviewKeyEvent false
            clipboard.writeText(cut.second)
            onValueChange(cut.first)
            true
        }
        EditingShortcut.PASTE -> {
            scope.launch {
                when (val read = clipboard.readText()) {
                    is ClipboardReadResult.Text -> onValueChange(pasteText(value, read.value))
                    is ClipboardReadResult.Failure -> onClipboardError("Не удалось прочитать буфер обмена: ${read.reason}")
                }
            }
            true
        }
        null -> false
    }
}
