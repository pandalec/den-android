package de.pandale.den.android.core

import kotlinx.serialization.SerializationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DenListJsonTest {
    @Test
    fun readsFrozenWireFieldsAndIgnoresFutureFields() {
        val rows = DenListJson.parse(
            """
            [
              {
                "name": "abcd1234-den:nvim",
                "kind": "tab",
                "attached": true,
                "created": 1,
                "pid": 1234,
                "display": "den",
                "workspace": "abcd1234-den",
                "cwd": "file://den-d/work/den",
                "screen_alive": true,
                "future_field": "ignored"
              },
              {
                "name": "abcd1234-den",
                "kind": "workspace",
                "attached": false,
                "created": 1,
                "display": "den"
              }
            ]
            """.trimIndent(),
        )

        assertEquals(2, rows.size)
        assertEquals(
            SessionRow(
                name = "abcd1234-den:nvim",
                kind = "tab",
                displayName = "den",
                workspace = "abcd1234-den",
                created = 1,
                pid = 1234,
                cwd = "file://den-d/work/den",
            ),
            rows[0],
        )
        assertEquals(0, rows[1].pid)
    }

    @Test
    fun localDirectoryAcceptsOnlyLocalAbsoluteCwdUris() {
        assertEquals("/work/den", DenListJson.localDirectory("file://den-d/work/den", "den-d"))
        assertEquals("/work/den", DenListJson.localDirectory("file:///work/den", "den-d"))
        assertEquals("/work/den", DenListJson.localDirectory("/work/den", "den-d"))
        assertEquals(
            "/work/My Projects",
            DenListJson.localDirectory("file://den-d/work/My Projects", "den-d"),
        )

        val rejected = listOf(
            null,
            "",
            "relative/path",
            "file://other-host/work/den",
            "file://den-d",
            "https://den-d/work/den",
        )
        for (cwd in rejected) {
            assertEquals("cwd=$cwd", null, DenListJson.localDirectory(cwd, "den-d"))
        }
    }

    @Test
    fun missingPidIsNotAnAttachCandidate() {
        val row = DenListJson.parse(
            """[{"name":"abcd1234-den:nvim","kind":"tab","attached":true,"created":1,"display":"den","workspace":"abcd1234-den"}]""",
        ).single()

        assertEquals(0, row.pid)
        assertTrue(SessionCatalog.realTabs(listOf(row), setOf(row.name)).isEmpty())
    }

    @Test
    fun remoteDiscriminatorControlsLocalAndRemoteCandidates() {
        val rows = DenListJson.parse(
            """
            [
              {"name":"workspace-one:host-absent","kind":"tab","created":1,"pid":1234,"display":"one","workspace":"workspace-one"},
              {"name":"workspace-one:host-present-absent","kind":"tab","created":1,"pid":1234,"display":"two","workspace":"workspace-one","host":"desktop"},
              {"name":"workspace-one:host-present-false","kind":"tab","created":1,"pid":1234,"display":"three","workspace":"workspace-one","host":"desktop","remote":false},
              {"name":"workspace-one:remote-table","kind":"tab","created":1,"pid":1234,"display":"four","workspace":"workspace-one","host":"desktop","remote":true},
              {"name":"workspace-one:viewed","kind":"tab","created":1,"pid":1234,"display":"five","workspace":"workspace-one","viewed_from":"notebook"}
            ]
            """.trimIndent(),
        )

        assertEquals(listOf(false, false, false, true, false), rows.map { it.remote })
        assertEquals("desktop", rows[1].host)
        assertEquals(
            listOf(
                "workspace-one:host-absent",
                "workspace-one:host-present-absent",
                "workspace-one:host-present-false",
                "workspace-one:viewed",
            ),
            SessionCatalog.realTabs(rows, rows.map { it.name }.toSet())
                .map { it.identity.name }
                .sorted(),
        )
    }

    @Test
    fun incompleteOrMalformedRowsFailClosed() {
        val inputs = listOf(
            """[{"name":"abcd1234-den:nvim","kind":"tab","attached":true,"display":"den"}]""",
            """[{"name":"abcd1234-den:nvim","kind":"tab","attached":true,"created":1}]""",
            """[{"name":123,"kind":"tab","attached":true,"created":1,"display":"den"}]""",
            """[{"name":"abcd1234-den:nvim","kind":"tab","attached":true,"created":"1","display":"den"}]""",
            """[{"name":"abcd1234-den:nvim","kind":"tab","attached":true,"created":1,"pid":"1234","display":"den"}]""",
            """[{"name":"abcd1234-den:nvim","kind":"tab","created":1,"display":"den","remote":"true"}]""",
            """[{"name":"abcd1234-den:nvim","kind":"tab","created":1,"display":"den","remote":1}]""",
            """[{"name":"abcd1234-den:nvim","kind":"tab","created":1,"display":"den","remote":{}}]""",
            """{"name":"abcd1234-den:nvim"}""",
            "not json",
        )

        for (input in inputs) {
            assertThrows("input: $input", SerializationException::class.java) {
                DenListJson.parse(input)
            }
        }
    }
}
