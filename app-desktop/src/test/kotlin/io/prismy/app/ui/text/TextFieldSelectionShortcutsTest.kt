package io.prismy.app.ui.text

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TextFieldSelectionShortcutsTest {
    @Test
    fun `select all uses the full text range`() {
        val value = TextFieldValue("Поиск", TextRange(2, 3))
        assertEquals(TextRange(0, 5), selectAllText(value).selection)
        assertEquals("Поиск", selectAllText(value).text)
    }

    @Test
    fun `paste replaces selection and keeps the tail`() {
        val value = TextFieldValue("hello world", TextRange(6, 11))
        val updated = pasteText(value, "there\n")
        assertEquals("hello there", updated.text)
        assertEquals(TextRange(11), updated.selection)
    }

    @Test
    fun `cut returns removed selection and updates cursor`() {
        val value = TextFieldValue("hello world", TextRange(6, 11))
        val cut = cutText(value)!!
        assertEquals("hello ", cut.first.text)
        assertEquals("world", cut.second)
        assertEquals(TextRange(6), cut.first.selection)
        assertNull(cutText(TextFieldValue("abc", TextRange(1, 1))))
    }
}
