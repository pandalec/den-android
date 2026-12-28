package de.pandale.den.android.core

import kotlin.random.Random
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class DenListJsonPropertyTest {
    @Test
    fun validRowPropertiesPreserveRemotePolicy() {
        val random = Random(0x5eed1234L)
        repeat(500) { index ->
            val remote = random.nextBoolean()
            val remotePresent = random.nextBoolean()
            val name = "workspace-one:tab-$index"
            val row = buildJsonObject {
                put("name", name)
                put("kind", "tab")
                put("created", 1)
                put("pid", 1234)
                put("display", "tab")
                put("workspace", "workspace-one")
                if (random.nextBoolean()) put("host", "desktop")
                if (remotePresent) put("remote", remote)
                if (random.nextBoolean()) put("viewed_from", "notebook")
            }

            val parsed = DenListJson.parse(JsonArray(listOf(row)).toString()).single()
            val expectedRemote = remotePresent && remote

            assertEquals(expectedRemote, parsed.remote)
            assertEquals(
                !expectedRemote,
                SessionCatalog.realTabs(listOf(parsed), setOf(name)).isNotEmpty(),
            )
        }
    }

    @Test
    fun randomTruncationsFailClosed() {
        val random = Random(0x1234abcdL)
        val valid = JsonArray(
            listOf(
                buildJsonObject {
                    put("name", "workspace-one:editor")
                    put("kind", "tab")
                    put("created", 1)
                    put("pid", 1234)
                    put("display", "editor")
                    put("workspace", "workspace-one")
                    put("host", "desktop")
                    put("remote", true)
                },
            ),
        ).toString()

        repeat(250) {
            val input = valid.substring(0, random.nextInt(valid.length))
            assertThrows(SerializationException::class.java) {
                DenListJson.parse(input)
            }
        }
    }

    @Test
    fun oversizedValidRowPreservesRemotePolicy() {
        val row = buildJsonObject {
            put("name", "workspace-one:editor")
            put("kind", "tab")
            put("created", 1)
            put("pid", 1234)
            put("display", "editor")
            put("workspace", "workspace-one")
            put("remote", false)
            put("future_field", "x".repeat(1024 * 1024))
        }

        val parsed = DenListJson.parse(JsonArray(listOf(row)).toString()).single()

        assertEquals(false, parsed.remote)
        assertEquals(1, SessionCatalog.realTabs(listOf(parsed), setOf(parsed.name)).size)
    }
}
