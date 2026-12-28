package de.pandale.den.android.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class AttachPlanTest {
    private val root = SessionRow(
        name = "workspace-one",
        kind = "workspace",
        displayName = "one",
        workspace = null,
        created = 40,
        pid = 1000,
    )
    private val tab = SessionRow(
        name = "workspace-one:editor",
        kind = "tab",
        displayName = "editor",
        workspace = "workspace-one",
        created = 42,
        pid = 1234,
    )
    private val alpha = SessionRow(
        name = "workspace-one:alpha",
        kind = "tab",
        displayName = "alpha",
        workspace = "workspace-one",
        created = 41,
        pid = 1200,
    )

    @Test
    fun rootAndMembersArePlannedInStableOrder() {
        val plan = AttachPlan.forWorkspace(
            listOf(root, tab, alpha),
            setOf(root.name, tab.name, alpha.name),
            root.name,
        )

        assertEquals(SessionIdentity(root.name, 40, 1000), plan.root)
        assertEquals(listOf(alpha.name, tab.name), plan.tabs.map { it.identity.name })
        assertEquals(listOf(root.name, alpha.name, tab.name), plan.legs.map { it.name })
    }

    @Test
    fun tabOnlyWorkspaceSkipsSyntheticRoot() {
        val synthetic = root.copy(pid = 0)
        val plan = AttachPlan.forWorkspace(
            listOf(synthetic, tab),
            setOf(root.name, tab.name),
            root.name,
        )

        assertNull(plan.root)
        assertEquals(listOf(tab.name), plan.legs.map { it.name })
    }

    @Test
    fun rootOnlyWorkspaceKeepsRealRoot() {
        val plan = AttachPlan.forWorkspace(listOf(root), setOf(root.name), root.name)

        assertEquals(SessionIdentity(root.name, 40, 1000), plan.root)
        assertEquals(0, plan.tabs.size)
        assertEquals(listOf(root.name), plan.legs.map { it.name })
    }

    @Test
    fun workspaceWithoutRealSessionsIsRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            AttachPlan.forWorkspace(listOf(root.copy(pid = 0)), setOf(root.name), root.name)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AttachPlan.forWorkspace(emptyList(), emptySet(), "bad name")
        }
    }

    @Test
    fun ambiguousRealRootIsRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            AttachPlan.forWorkspace(
                listOf(root, root.copy(created = 41)),
                setOf(root.name),
                root.name,
            )
        }
    }

    @Test
    fun allWorkspacesIncludeRootOnlyAndTabOnlyInStableOrder() {
        val tabOnly = tab.copy(
            name = "workspace-two:editor",
            workspace = "workspace-two",
        )
        val synthetic = root.copy(name = "workspace-empty", pid = 0)
        val remote = root.copy(name = "workspace-remote", host = "example", remote = true)
        val rows = listOf(tabOnly, synthetic, remote, root, tab)
        val names = rows.map { it.name }.toSet()

        val result = AttachPlan.all(rows, names)

        assertEquals(listOf("workspace-one", "workspace-two"), result.map { it.workspace })
        assertEquals(SessionIdentity(root.name, 40, 1000), result[0].root)
        assertEquals(listOf(root.name, tab.name), result[0].legs.map { it.name })
        assertNull(result[1].root)
        assertEquals(listOf(tabOnly.name), result[1].legs.map { it.name })
    }

    @Test
    fun selectionDefaultsToMemberAndSwitchesByIdentity() {
        val plan = AttachPlan.forWorkspace(
            listOf(root, tab, alpha),
            setOf(root.name, tab.name, alpha.name),
            root.name,
        )

        assertEquals(
            listOf(root.name, alpha.name, tab.name),
            plan.renderTabs.map { it.identity.name },
        )
        assertEquals(alpha.name, plan.selected().identity.name)
        assertEquals("alpha", plan.selected().title)
        assertEquals(tab.name, plan.selected(tab.name).identity.name)
    }

    @Test
    fun selectionSupportsRootOnlyAndTabOnlyWorkspaces() {
        val rootOnly = AttachPlan.forWorkspace(listOf(root), setOf(root.name), root.name)
        val tabOnly = AttachPlan.forWorkspace(listOf(tab), setOf(tab.name), root.name)

        assertEquals(root.name, rootOnly.selected().identity.name)
        assertEquals(tab.name, tabOnly.selected().identity.name)
    }

    @Test
    fun selectionRejectsUnknownAndInvalidLegs() {
        val plan = AttachPlan.forWorkspace(listOf(root, tab), setOf(root.name, tab.name), root.name)

        assertThrows(IllegalArgumentException::class.java) {
            plan.selected("workspace-one:missing")
        }
        assertThrows(IllegalArgumentException::class.java) { plan.selected("bad name") }
    }

    @Test
    fun reconnectAllowsMembershipChangesButRejectsReplacementIdentities() {
        val rows = listOf(root, tab)
        val names = setOf(root.name, tab.name)
        val previous = AttachPlan.forWorkspace(rows, names, root.name)
        val retitled = AttachPlan.validateReconnect(
            previous,
            listOf(root, tab.copy(displayName = "new title")),
            names,
        )
        assertEquals("new title", retitled.tabs.single().displayName)

        val removed = AttachPlan.validateReconnect(previous, listOf(tab), setOf(tab.name))
        assertNull(removed.root)
        assertEquals(listOf(tab.name), removed.legs.map { it.name })
        val added = AttachPlan.validateReconnect(
            previous,
            listOf(root, tab, alpha),
            setOf(root.name, tab.name, alpha.name),
        )
        assertEquals(listOf(root.name, alpha.name, tab.name), added.legs.map { it.name })

        val orderedPrevious = AttachPlan.forWorkspace(
            listOf(root, tab, alpha),
            setOf(root.name, tab.name, alpha.name),
            root.name,
        )
        val reordered = AttachPlan.validateReconnect(
            orderedPrevious,
            listOf(root, tab, alpha.copy(displayName = "z title")),
            setOf(root.name, tab.name, alpha.name),
        )
        assertEquals(listOf(tab.name, alpha.name), reordered.tabs.map { it.identity.name })

        assertThrows(IllegalArgumentException::class.java) {
            AttachPlan.validateReconnect(previous, listOf(root, tab.copy(pid = 9999)), names)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AttachPlan.validateReconnect(previous, listOf(root.copy(created = 41), tab), names)
        }
        val replacement = tab.copy(name = "workspace-one:replacement", created = 43, pid = 1300)
        assertThrows(IllegalArgumentException::class.java) {
            AttachPlan.validateReconnect(previous, listOf(replacement), setOf(replacement.name))
        }
    }
}
