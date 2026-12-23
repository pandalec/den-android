package de.pandale.den.android.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class DenCommandTest {
    private val identity = SessionIdentity("workspace-one:editor", 42, 1234)

    @Test
    fun buildsQueryClaimAndExistingSessionCommands() {
        assertEquals("'den' 'list' '--json'", DenCommand.list())
        assertEquals("'den' 'ping' '--json'", DenCommand.ping())
        assertEquals("'zmx' 'list' '--short'", DenCommand.zmxList())
        assertEquals("'den' 'claim' 'workspace-one'", DenCommand.claim("workspace-one"))
        assertEquals(
            "'den' 'attach-existing' 'workspace-one:editor' '42' '1234'",
            DenCommand.attachExisting(identity),
        )
        assertEquals(
            "'den' 'attach-existing' 'workspace-one:editor' '42' '4294967295'",
            DenCommand.attachExisting(identity.copy(pid = 0xffffffffL)),
        )
        assertEquals(
            "'den' 'detach-viewer' 'workspace-one:editor' '/run/user/1000/den route/a.sock'",
            DenCommand.detachViewer(identity.name, "/run/user/1000/den route/a.sock"),
        )
    }

    @Test
    fun rejectsInvalidSessionNames() {
        val invalid = listOf(
            "",
            ".",
            "..",
            "-editor",
            "a/b",
            "a b",
            "a\nb",
            "a\u0000b",
            "a\u00e9b",
            "a".repeat(201),
        )

        for (name in invalid) {
            assertThrows(IllegalArgumentException::class.java) { DenCommand.claim(name) }
            assertThrows(IllegalArgumentException::class.java) {
                DenCommand.attachExisting(identity.copy(name = name))
            }
        }
    }

    @Test
    fun rejectsInvalidIdentities() {
        val invalid = listOf(
            identity.copy(created = 0),
            identity.copy(created = -1),
            identity.copy(pid = 0),
            identity.copy(pid = -1),
            identity.copy(pid = 0x100000000L),
        )

        for (candidate in invalid) {
            assertThrows(IllegalArgumentException::class.java) {
                DenCommand.attachExisting(candidate)
            }
        }
    }

    @Test
    fun rejectsEmptyAndNulRoutes() {
        assertThrows(IllegalArgumentException::class.java) {
            DenCommand.detachViewer(identity.name, "")
        }
        assertThrows(IllegalArgumentException::class.java) {
            DenCommand.detachViewer(identity.name, "/tmp/a\u0000b")
        }
    }
}
