package de.pandale.den.android.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class AnsiTextTest {
    @Test
    fun stripsCsiSequences() {
        assertEquals("hello", AnsiText.strip("\u001b[31mhello\u001b[0m"))
        assertEquals("ab", AnsiText.strip("a\u001b[2Kb\u001b[1;2H"))
    }

    @Test
    fun stripsOscSequences() {
        assertEquals(
            "link",
            AnsiText.strip("\u001b]8;;https://example.com\u0007link\u001b]8;;\u0007"),
        )
        assertEquals("title", AnsiText.strip("\u001b]0;window title\u0007title"))
    }

    @Test
    fun stripsCharsetAndStringSequences() {
        assertEquals("x", AnsiText.strip("\u001b(Bx"))
        assertEquals("y", AnsiText.strip("\u001bP1;2|data\u001b\\y"))
    }

    @Test
    fun keepsNewlinesAndDropsControlChars() {
        assertEquals("a\nb", AnsiText.strip("a\r\nb\u0007\u0008"))
    }

    @Test
    fun handlesTruncatedEscapeAtEnd() {
        assertEquals("a", AnsiText.strip("a\u001b"))
        assertEquals("a", AnsiText.strip("a\u001b[31"))
    }
}
