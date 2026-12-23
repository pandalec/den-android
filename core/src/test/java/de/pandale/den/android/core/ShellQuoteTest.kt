package de.pandale.den.android.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ShellQuoteTest {
    @Test
    fun quotesEveryArgument() {
        assertEquals(
            "'den' 'attach-existing' 'workspace:editor' '42'",
            ShellQuote.command(listOf("den", "attach-existing", "workspace:editor", "42")),
        )
    }

    @Test
    fun singleQuotesAndEmptyArgumentsSurvive() {
        assertEquals("'a'\"'\"'b'", ShellQuote.quote("a'b"))
        assertEquals("''", ShellQuote.quote(""))
    }

    @Test
    fun shellExpansionStaysInsideSingleQuotes() {
        assertEquals("'\$(id)'", ShellQuote.quote("$(id)"))
        assertEquals("'`id`'", ShellQuote.quote("`id`"))
        assertEquals("';'", ShellQuote.quote(";"))
        assertEquals("'a\nb'", ShellQuote.quote("a\nb"))
    }

    @Test
    fun nulAndEmptyArgvAreRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            ShellQuote.quote("a\u0000b")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ShellQuote.command(emptyList())
        }
    }
}
