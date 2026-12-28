package de.pandale.den.android.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class SessionCatalogTest {
    private val tab = SessionRow(
        name = "workspace-one:editor",
        kind = "tab",
        displayName = "editor",
        workspace = "workspace-one",
        created = 42,
        pid = 1234,
    )

    @Test
    fun keepsOnlyRealTabSessions() {
        val root = tab.copy(name = "workspace-one", kind = "workspace", workspace = null)
        val synthesized = tab.copy(name = "workspace-two:missing", workspace = "workspace-two")
        val ssh = tab.copy(name = "ssh-host", kind = "ssh", workspace = null)

        val result = SessionCatalog.realTabs(
            listOf(root, tab, synthesized, ssh),
            setOf("workspace-one", "workspace-one:editor", "ssh-host"),
        )

        assertEquals(listOf("workspace-one:editor"), result.map { it.identity.name })
    }

    @Test
    fun duplicateIdenticalRowsCollapse() {
        val result = SessionCatalog.realTabs(listOf(tab, tab), setOf(tab.name))
        assertEquals(1, result.size)
        assertEquals(SessionIdentity(tab.name, 42, 1234), result.single().identity)
    }

    @Test
    fun conflictingReplacementIdentityIsRejected() {
        val replacement = tab.copy(created = 43)
        assertThrows(IllegalArgumentException::class.java) {
            SessionCatalog.realTabs(listOf(tab, replacement), setOf(tab.name))
        }
    }

    @Test
    fun sameSecondReplacementPidIsRejected() {
        val replacement = tab.copy(pid = 5678)
        assertThrows(IllegalArgumentException::class.java) {
            SessionCatalog.realTabs(listOf(tab, replacement), setOf(tab.name))
        }
    }

    @Test
    fun tabsAreGroupedAndSortedByWorkspaceAndTitle() {
        val later = tab.copy(
            name = "workspace-two:zen",
            displayName = "zen",
            workspace = "workspace-two",
        )
        val alpha = tab.copy(
            name = "workspace-one:alpha",
            displayName = "alpha",
        )

        val result = SessionCatalog.realTabs(
            listOf(later, tab, alpha),
            setOf(later.name, tab.name, alpha.name),
        )

        assertEquals(
            listOf("workspace-one:alpha", "workspace-one:editor", "workspace-two:zen"),
            result.map { it.identity.name },
        )
        assertEquals(listOf("workspace-one", "workspace-two"), SessionCatalog.byWorkspace(result).keys.toList())
    }

    @Test
    fun missingIdentityFieldsAreNotAttachCandidates() {
        val result = SessionCatalog.realTabs(
            listOf(tab.copy(created = 0), tab.copy(pid = 0), tab.copy(pid = -1)),
            setOf(tab.name),
        )
        assertEquals(0, result.size)
    }

    @Test
    fun blankDisplayNameFallsBackToTabName() {
        val result = SessionCatalog.realTabs(listOf(tab.copy(displayName = "")), setOf(tab.name))
        assertEquals("editor", result.single().title)
    }

    @Test
    fun localHostIdentityDoesNotExcludeCandidates() {
        val explicitFalse = tab.copy(host = "desktop", remote = false)
        val absent = tab.copy(name = "workspace-one:alpha", host = "desktop")
        val remote = tab.copy(name = "workspace-one:remote", host = "desktop", remote = true)
        val rows = listOf(explicitFalse, absent, remote)

        val result = SessionCatalog.realTabs(rows, rows.map { it.name }.toSet())

        assertEquals(
            setOf(explicitFalse.name, absent.name),
            result.map { it.identity.name }.toSet(),
        )
    }

    @Test
    fun workspaceNamesIncludeRootOnlyAndTabOnlyWorkspaces() {
        val root = tab.copy(name = "workspace-one", kind = "workspace", workspace = null)
        val tabOnly = tab.copy(
            name = "workspace-two:editor",
            workspace = "workspace-two",
        )
        val synthetic = root.copy(name = "workspace-empty", pid = 0)
        val remote = root.copy(name = "workspace-remote", host = "example", remote = true)
        val rows = listOf(tabOnly, synthetic, remote, root, tab)
        val names = rows.map { it.name }.toSet()

        assertEquals(
            listOf("workspace-one", "workspace-two"),
            SessionCatalog.workspaceNames(rows, names),
        )
    }
}
