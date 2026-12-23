package de.pandale.den.android.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ZmxListTest {
    @Test
    fun parsesNamesWithOrWithoutFinalNewline() {
        val expected = listOf("alpha", "workspace-one:editor")

        assertEquals(expected, ZmxList.parseNames("alpha\nworkspace-one:editor\n").toList())
        assertEquals(expected, ZmxList.parseNames("alpha\nworkspace-one:editor").toList())
    }

    @Test
    fun emptyOutputMeansNoSessions() {
        assertTrue(ZmxList.parseNames("").isEmpty())
    }

    @Test
    fun rejectsBlankDuplicateAndInvalidNames() {
        val inputs = listOf(
            "\n",
            "alpha\n\n",
            "alpha\nalpha\n",
            "alpha\r\n",
            "bad name\n",
            "-bad\n",
        )

        for (input in inputs) {
            assertThrows("input: $input", IllegalArgumentException::class.java) {
                ZmxList.parseNames(input)
            }
        }
    }

    @Test
    fun denRowsAndZmxNamesProduceOnlyRealTabs() {
        val rows = DenListJson.parse(
            """
            [
              {
                "name": "workspace-one:editor",
                "kind": "tab",
                "attached": false,
                "created": 42,
                "pid": 1234,
                "display": "editor",
                "workspace": "workspace-one"
              },
              {
                "name": "workspace-one:missing",
                "kind": "tab",
                "attached": false,
                "created": 42,
                "pid": 5678,
                "display": "missing",
                "workspace": "workspace-one"
              }
            ]
            """.trimIndent(),
        )

        val tabs = SessionCatalog.realTabs(rows, ZmxList.parseNames("workspace-one:editor\n"))

        assertEquals(listOf("workspace-one:editor"), tabs.map { it.identity.name })
    }
}
