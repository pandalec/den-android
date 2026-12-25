package de.pandale.den.android.core

import kotlinx.serialization.SerializationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class DenToolsJsonTest {
    @Test
    fun readsSortedToolNames() {
        assertEquals(listOf("lazygit", "yazi"), DenToolsJson.parse("[\"lazygit\",\"yazi\"]"))
        assertEquals(emptyList<String>(), DenToolsJson.parse("[]"))
    }

    @Test
    fun rejectsMalformedOrDuplicateNames() {
        val inputs = listOf(
            "not json",
            "{}",
            "[1]",
            "[\"\"]",
            "[\"   \"]",
            "[\"lazygit\",\"lazygit\"]",
        )
        for (input in inputs) {
            assertThrows("input: $input", SerializationException::class.java) {
                DenToolsJson.parse(input)
            }
        }
    }
}
