package de.pandale.den.android

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.util.Base64
import android.util.Log
import android.view.KeyEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.pandale.den.android.core.AttachLeg
import de.pandale.den.android.core.CommandResult
import de.pandale.den.android.core.DenCommand
import de.pandale.den.android.core.SessionIdentity
import de.pandale.den.android.core.ShellQuote
import de.pandale.den.android.core.StdinWorkspaceTransport
import de.pandale.den.android.core.WorkspaceAttach
import de.pandale.den.android.core.WorkspaceController
import de.pandale.den.android.core.WorkspacePicker
import de.pandale.den.android.core.ZmxList
import de.pandale.den.android.ssh.CbsshWorkspaceTransport
import de.pandale.den.android.ssh.DenSshConfig
import de.pandale.den.android.ssh.OpenSshPublicKey
import de.pandale.den.android.ui.AndroidClipboardPort
import de.pandale.den.android.ui.ClipboardContent
import de.pandale.den.android.ui.DenPage
import de.pandale.den.android.ui.DenTheme
import de.pandale.den.android.ui.TerminalFont
import de.pandale.den.android.ui.TerminalTheme
import de.pandale.den.android.ui.TerminalThemeMode
import de.pandale.den.android.ui.DenUiState
import de.pandale.den.android.ui.DenViewModel
import de.pandale.den.android.ui.EXTRA_KEYS_ROW_TAG
import de.pandale.den.android.ui.ExtraKey
import de.pandale.den.android.ui.ExtraKeysConfig
import de.pandale.den.android.ui.SharedPreferencesReconnectStore
import de.pandale.den.android.ui.SharedPreferencesThemeStore
import de.pandale.den.android.ui.StickyState
import de.pandale.den.android.ui.sgrMouseClickReport
import de.pandale.den.android.ui.typeface
import java.io.File
import org.connectbot.terminal.TerminalEmulator
import org.connectbot.terminal.VTermKey
import java.util.Properties
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private const val CONFIG_FILE_NAME = "den-e2e.properties"
private const val EVIDENCE_DIR_NAME = "den-e2e-evidence"
private const val IME_LOG_TAG = "DenIme"
// Value mirrors VTERM_KEY_ENTER in libvterm vterm_keycodes.h; a wrong value dispatches the wrong key.
private const val KEY_ENTER = 1

@RunWith(AndroidJUnit4::class)
class DenEmulatorAcceptanceTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<DenEmulatorTestActivity>()

    private lateinit var config: EmuConfig

    private val viewModel: DenViewModel
        get() = composeRule.activity.viewModel

    @Before
    fun loadConfig() {
        config = EmuConfig.load()
    }

    @Test
    fun listingTakeoverTabSwitchAndExplicitDetach() {
        val workspace = "android-emulator-one"
        val tabs = listOf("alpha", "editor")
        var fixture: FixtureTransport? = null
        try {
            val current = runBlocking {
                val created = newFixtureTransport(config)
                fixture = created
                createWorkspace(created, workspace, tabs)
                created
            }
            val before = runBlocking { readWorkspace(current, workspace, tabs.size + 1) }
            val namesBefore = runBlocking { readZmxNames(current) }

            driveConnect(config.hostKey)
            val listed = awaitState { it.page == DenPage.WORKSPACES && !it.busy }
            clearKeyFormState()
            val row = listed.workspaces.firstOrNull { candidate -> candidate.name == workspace }
                ?: throw AssertionError("workspace $workspace not listed")
            assertTrue(row.tabTitles.contains("alpha"))
            assertTrue(row.tabTitles.contains("editor"))
            assertVisibleText(workspace)
            captureScreenshot("shot-workspaces.png")

            viewModel.takeover(workspace)
            val attached = awaitState { it.page == DenPage.ATTACHED && !it.busy }
            assertEquals(workspace, attached.workspace)
            assertEquals(tabs.size + 1, attached.attachedCount)
            assertEquals(
                setOf(workspace, "$workspace:alpha", "$workspace:editor"),
                attached.tabs.map { tab -> tab.session }.toSet(),
            )
            attached.tabs.filter { tab -> tab.session != workspace }.forEach { tab ->
                assertVisibleText(tab.title)
            }
            captureScreenshot("shot-tabstrip.png")
            composeRule.onNodeWithContentDescription("Workspace actions").assertIsDisplayed()

            val editorTitle = attached.tabs.single { it.session == "$workspace:editor" }.title
            val rootTitle = attached.tabs.single { it.session == workspace }.title
            clickTab(editorTitle)
            awaitState { it.selectedTab == "$workspace:editor" }
            composeRule.waitForIdle()
            composeRule.onNodeWithText(editorTitle).assertIsSelected()
            composeRule.onNodeWithText(rootTitle).assertIsNotSelected()
            captureScreenshot("shot-tabstrip-selected.png")

            viewModel.detach()
            awaitState { it.page == DenPage.CONNECT && !it.busy }
            captureScreenshot("shot-detach.png")

            val after = runBlocking { readWorkspace(current, workspace, tabs.size + 1) }
            assertEquals(before.legs, after.legs)
            assertEquals(namesBefore, runBlocking { readZmxNames(current) })
        } finally {
            cleanupAfterTest(fixture, workspace, tabs)
        }
    }

    @Test
    fun fzfPickerOpensWorkspaceAndRoutesInput() {
        val unique = "android-emulator-fzf-${System.nanoTime()}"
        var fixture: FixtureTransport? = null
        var directory: String? = null
        var picker: String? = null
        var workspace: String? = null
        try {
            runBlocking {
                val created = newFixtureTransport(config)
                fixture = created
                val home = created.exec(
                    ShellQuote.command(listOf("sh", "-c", "printf '%s' \"${'$'}HOME\"")),
                ).requireSuccess().stdout
                val createdDirectory = "$home/$unique"
                directory = createdDirectory
                created.exec(ShellQuote.command(listOf("mkdir", "-p", createdDirectory))).requireSuccess()
                withTimeout(45_000) {
                    while (true) {
                        val dirs = created.exec(ShellQuote.command(listOf("den", "dirs", "--json")))
                            .requireSuccess().stdout
                        if (dirs.contains(createdDirectory)) {
                            return@withTimeout
                        }
                        delay(500)
                    }
                    throw IllegalStateException("unreachable")
                }
            }

            driveConnect(config.hostKey)
            awaitState { it.page == DenPage.WORKSPACES && !it.busy }
            clearKeyFormState()
            composeRule.onNodeWithText("New workspace with fzf").performClick()
            val pickerState = awaitState {
                it.page == DenPage.ATTACHED && WorkspacePicker.isPicker(it.workspace.orEmpty())
            }
            picker = pickerState.workspace
            val pickerName = checkNotNull(picker)
            val pickerEmulator = viewModel.terminalFor(pickerState.selectedTab)
                ?: throw AssertionError("no picker emulator")
            awaitState { it.outputText.isNotEmpty() }
            typeText(pickerEmulator, unique)
            pickerEmulator.dispatchKey(0, KEY_ENTER)

            val attached = awaitState(90_000) {
                it.page == DenPage.ATTACHED && it.workspace != pickerName && it.tabs.isNotEmpty()
            }
            workspace = attached.workspace
            assertTrue(checkNotNull(workspace).contains(unique))
            val emulator = viewModel.terminalFor(attached.selectedTab)
                ?: throw AssertionError("no created workspace emulator")
            captureScreenshot("shot-fzf-workspace.png")
            typeText(emulator, ":!echo emulator-''ok")
            emulator.dispatchKey(0, KEY_ENTER)
            awaitState(30_000) { it.outputText.contains("emulator-ok") }
        } finally {
            try {
                viewModel.detach()
                awaitState { it.page == DenPage.CONNECT && !it.busy }
            } catch (_: Throwable) {
            }
            runBlocking {
                val current = fixture
                if (current != null) {
                    val names = listOfNotNull(picker, workspace)
                    if (names.isNotEmpty()) {
                        current.exec(ShellQuote.command(listOf("zmx", "kill") + names + listOf("--force")))
                    }
                    val currentDirectory = directory
                    if (currentDirectory != null) {
                        current.exec(ShellQuote.command(listOf("rm", "-r", "-f", "--", currentDirectory)))
                    }
                    current.close()
                }
            }
        }
    }

    @Test
    fun fzfPickerCancelReturnsToWorkspaceList() {
        val unique = "android-emulator-fzf-cancel-${System.nanoTime()}"
        var fixture: FixtureTransport? = null
        var directory: String? = null
        var picker: String? = null
        try {
            runBlocking {
                val created = newFixtureTransport(config)
                fixture = created
                val home = created.exec(
                    ShellQuote.command(listOf("sh", "-c", "printf '%s' \"${'$'}HOME\"")),
                ).requireSuccess().stdout
                val createdDirectory = "$home/$unique"
                directory = createdDirectory
                created.exec(ShellQuote.command(listOf("mkdir", "-p", createdDirectory))).requireSuccess()
                withTimeout(45_000) {
                    while (true) {
                        val dirs = created.exec(ShellQuote.command(listOf("den", "dirs", "--json")))
                            .requireSuccess().stdout
                        if (dirs.contains(createdDirectory)) {
                            return@withTimeout
                        }
                        delay(500)
                    }
                    throw IllegalStateException("unreachable")
                }
            }

            driveConnect(config.hostKey)
            awaitState { it.page == DenPage.WORKSPACES && !it.busy }
            clearKeyFormState()
            composeRule.onNodeWithText("New workspace with fzf").performClick()
            val pickerState = awaitState {
                it.page == DenPage.ATTACHED && WorkspacePicker.isPicker(it.workspace.orEmpty())
            }
            picker = pickerState.workspace
            awaitState { it.outputText.isNotEmpty() }

            viewModel.dispatchSpecialKey(VTermKey.ESCAPE)

            val listed = awaitState(30_000) { it.page == DenPage.WORKSPACES && !it.busy }
            assertNull(listed.workspace)
            assertNull(listed.selectedTab)
            assertTrue(listed.tabs.isEmpty())
            assertFalse(
                SharedPreferencesReconnectStore(
                    InstrumentationRegistry.getInstrumentation().targetContext,
                ).hasSavedRequest(),
            )
        } finally {
            try {
                viewModel.detach()
                awaitState { it.page == DenPage.CONNECT && !it.busy }
            } catch (_: Throwable) {
            }
            runBlocking {
                val current = fixture
                if (current != null) {
                    val pickerName = picker
                    if (pickerName != null) {
                        current.exec(ShellQuote.command(listOf("zmx", "kill", pickerName, "--force")))
                    }
                    val currentDirectory = directory
                    if (currentDirectory != null) {
                        current.exec(ShellQuote.command(listOf("rm", "-r", "-f", "--", currentDirectory)))
                    }
                    current.close()
                }
            }
        }
    }

    @Test
    fun rootAndTwoTabsFitWindowWithoutScrolling() {
        val workspace = "android-emulator-two-tabs-${System.currentTimeMillis()}"
        val tabs = listOf("alpha", "editor")
        var fixture: FixtureTransport? = null
        try {
            val current = runBlocking {
                val created = newFixtureTransport(config)
                fixture = created
                createWorkspace(created, workspace, tabs)
                created
            }
            runBlocking { readWorkspace(current, workspace, tabs.size + 1) }

            driveConnect(config.hostKey)
            awaitState { it.page == DenPage.WORKSPACES && !it.busy }
            clearKeyFormState()
            viewModel.takeover(workspace)
            val attached = awaitState { it.page == DenPage.ATTACHED && !it.busy }
            assertEquals(3, attached.tabs.size)

            val rowBounds = composeRule.onNodeWithTag("attached-tab-row").getUnclippedBoundsInRoot()
            val rowWidth = rowBounds.right.value - rowBounds.left.value
            val tabNodes = composeRule.onAllNodesWithTag("attached-tab")
            assertEquals(3, tabNodes.fetchSemanticsNodes().size)
            val widths = attached.tabs.indices.map { index ->
                val node = tabNodes[index]
                node.assertIsDisplayed()
                val bounds = node.getUnclippedBoundsInRoot()
                assertTrue(bounds.left.value >= rowBounds.left.value - 1f)
                assertTrue(bounds.right.value <= rowBounds.right.value + 1f)
                bounds.right.value - bounds.left.value
            }
            assertTrue("tab widths=$widths", widths.zipWithNext().all { abs(it.first - it.second) <= 1f })
            assertTrue(
                "tab widths=$widths row=$rowWidth",
                widths.sum() <= rowWidth + 1f,
            )
            captureScreenshot("shot-two-tabs.png")
        } finally {
            cleanupAfterTest(fixture, workspace, tabs)
        }
    }

    @Test
    fun toolPickerOpensConfiguredTabAndReusesIt() {
        val workspace = "android-emulator-tools-${System.currentTimeMillis()}"
        val tabs = listOf("lazygit")
        val toolSession = "$workspace:lazygit"
        var fixture: FixtureTransport? = null
        try {
            val current = runBlocking {
                val created = newFixtureTransport(config)
                fixture = created
                createShellWorkspace(created, workspace)
                created
            }
            runBlocking { readWorkspace(current, workspace, 1) }
            driveConnect(config.hostKey)
            awaitState { it.page == DenPage.WORKSPACES && !it.busy }
            clearKeyFormState()
            viewModel.takeover(workspace)
            awaitState { it.page == DenPage.ATTACHED && !it.busy }

            composeRule.onNodeWithContentDescription("Open tool").performClick()
            awaitState { it.toolsLoaded && !it.busy }
            composeRule.onNodeWithText("Workspace tools").assertIsDisplayed()
            composeRule.onNodeWithTag("tool-picker-lazygit").performClick()

            val attached = awaitState(90_000) {
                !it.busy && it.page == DenPage.ATTACHED && it.selectedTab == toolSession &&
                    it.tabs.any { tab -> tab.session == toolSession }
            }
            assertEquals(2, attached.tabs.size)
            assertNull(attached.errorText)
            awaitState(30_000) { it.outputText.contains("TOOL_OK") }
            val emulator = viewModel.terminalFor(toolSession)
                ?: throw AssertionError("no tool terminal")
            typeText(emulator, "printf 'TOOL_INPUT_%s\\n' OK")
            emulator.dispatchKey(0, KEY_ENTER)
            awaitState(30_000) { it.outputText.contains("TOOL_INPUT_OK") }
            captureScreenshot("shot-tool-picker-open.png")

            composeRule.onNodeWithContentDescription("Open tool").performClick()
            awaitState { it.toolsLoaded && !it.busy }
            composeRule.onNodeWithTag("tool-picker-lazygit").performClick()
            val reused = awaitState(30_000) { !it.busy && it.selectedTab == toolSession }
            assertEquals(2, reused.tabs.size)
            assertNull(reused.errorText)
        } finally {
            cleanupAfterTest(fixture, workspace, tabs)
        }
    }

    @Test
    fun neovimLeaderGgOpensConfiguredToolTab() {
        val workspace = "android-emulator-nvim-${System.currentTimeMillis()}"
        val nvimSession = "$workspace:nvim"
        val toolSession = "$workspace:lazygit"
        val tabs = listOf("nvim", "lazygit")
        var fixture: FixtureTransport? = null
        var workDir: String? = null
        var initPath: String? = null
        try {
            val current = runBlocking {
                val created = newFixtureTransport(config)
                fixture = created
                val home = created.exec(
                    ShellQuote.command(listOf("sh", "-c", "printf '%s' \"${'$'}HOME\"")),
                ).requireSuccess().stdout
                val directory = "$home/$workspace"
                val init = "${config.runtimeDir}/$workspace-init.lua"
                workDir = directory
                initPath = init
                created.exec(ShellQuote.command(listOf("mkdir", "-p", directory))).requireSuccess()
                created.exec(ShellQuote.command(listOf("git", "-C", directory, "init"))).requireSuccess()
                created.exec(
                    ShellQuote.command(
                        listOf("test", "-f", "${config.runtimeDir}/den.nvim/lua/den/init.lua"),
                    ),
                ).requireSuccess()
                writeRemoteFile(
                    created,
                    init,
                    """
                    vim.g.mapleader = " "
                    vim.opt.runtimepath:prepend(vim.env.DEN_NVIM_PLUGIN)
                    vim.keymap.set("n", "<leader>gg", function() require("den.tools").lazygit() end)
                    """.trimIndent(),
                )
                created.exec(
                    ShellQuote.command(listOf("zmx", "kill", workspace, nvimSession, toolSession, "--force")),
                )
                createShellWorkspace(created, workspace)
                startRemoteCommand(
                    created,
                    nvimSession,
                    directory,
                    listOf(
                        "env",
                        "DEN_SESSION=$nvimSession",
                        "DEN_WORKSPACE=$workspace",
                        "DEN_NVIM_PLUGIN=${config.runtimeDir}/den.nvim",
                        "nvim",
                        "-u",
                        init,
                    ),
                )
                created.exec(
                    ShellQuote.command(
                        listOf(
                            "zmx",
                            "set",
                            nvimSession,
                            "kind=tab",
                            "workspace=$workspace",
                            "tab=nvim",
                        ),
                    ),
                ).requireSuccess()
                created
            }
            runBlocking { readWorkspace(current, workspace, 2) }
            driveConnect(config.hostKey)
            awaitState { it.page == DenPage.WORKSPACES && !it.busy }
            clearKeyFormState()
            viewModel.takeover(workspace)
            awaitState { it.page == DenPage.ATTACHED && !it.busy && it.tabs.size == 2 }
            clickTab("nvim")
            awaitState { it.selectedTab == nvimSession && !it.busy }
            val emulator = viewModel.terminalFor(nvimSession)
                ?: throw AssertionError("no Neovim terminal")
            runBlocking { awaitRemoteScreen(current, nvimSession, "~", 60_000) }

            typeText(emulator, " gg")

            val attached = awaitState(90_000) {
                !it.busy && it.page == DenPage.ATTACHED && it.selectedTab == toolSession &&
                    it.tabs.any { tab -> tab.session == toolSession }
            }
            assertEquals(3, attached.tabs.size)
            assertNull(attached.errorText)
            awaitState(30_000) { it.outputText.contains("TOOL_OK") }
            val tool = viewModel.terminalFor(toolSession)
                ?: throw AssertionError("no configured tool terminal")
            typeText(tool, "printf 'NVIM_TOOL_INPUT_%s\\n' OK")
            tool.dispatchKey(0, KEY_ENTER)
            awaitState(30_000) { it.outputText.contains("NVIM_TOOL_INPUT_OK") }
            captureScreenshot("shot-neovim-leader-gg.png")
        } finally {
            cleanupAfterTest(
                fixture,
                workspace,
                tabs,
                remotePaths = listOfNotNull(workDir, initPath),
            )
        }
    }

    @Test
    fun imageClipboardRoundTripsThroughRemoteWaylandAndAndroid() {
        val workspace = "android-emulator-clipboard-${System.currentTimeMillis()}"
        val first = byteArrayOf(
            0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 0x01,
        )
        val second = byteArrayOf(
            0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 0x02, 0x03,
        )
        val first64 = Base64.encodeToString(first, Base64.NO_WRAP)
        val second64 = Base64.encodeToString(second, Base64.NO_WRAP)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val port = AndroidClipboardPort(context)
        var fixture: FixtureTransport? = null
        try {
            val current = runBlocking {
                val created = newFixtureTransport(config)
                fixture = created
                createShellWorkspace(created, workspace)
                created
            }
            runBlocking { readWorkspace(current, workspace, 1) }
            driveConnect(config.hostKey)
            awaitState { it.page == DenPage.WORKSPACES && !it.busy }
            clearKeyFormState()
            viewModel.takeover(workspace)
            awaitState { it.page == DenPage.ATTACHED && !it.busy }
            val remoteCopy = ShellQuote.command(
                listOf(
                    "env",
                    "WAYLAND_DISPLAY=wayland-1",
                    "sh",
                    "-c",
                    "wl-copy --type image/png >/dev/null 2>&1",
                ),
            )
            runBlocking { current.exec(remoteCopy, first).requireSuccess() }

            composeRule.waitUntil(20_000) {
                val content = runCatching { port.read() }.getOrNull()
                content is ClipboardContent.Image && content.mime == "image/png" &&
                    content.data == first64
            }

            port.copyImage("image/png", second64)
            viewModel.pasteTerminalClipboard(workspace)
            val info = awaitState(30_000) {
                it.errorText?.startsWith("Image saved on the host:") == true
            }
            assertTrue(info.errorText!!.contains("/tmp/den-paste-"))
            awaitState(30_000) { it.outputText.contains("@/tmp/den-paste-") }
            viewModel.dismissError()
            val remoteRead = ShellQuote.command(
                listOf(
                    "env",
                    "WAYLAND_DISPLAY=wayland-1",
                    "sh",
                    "-c",
                    "wl-paste --type image/png | base64 -w0",
                ),
            )
            val deadline = System.currentTimeMillis() + 30_000
            var remote = ""
            while (true) {
                val state = viewModel.state.value
                if (state.errorText != null) {
                    throw AssertionError("image paste failed: ${state.errorText}")
                }
                remote = runBlocking { current.exec(remoteRead).requireSuccess().stdout }
                if (!state.busy && remote == second64) {
                    break
                }
                if (System.currentTimeMillis() >= deadline) {
                    throw AssertionError(
                        "image paste timed out: busy=${state.busy} remoteMatch=${remote == second64}",
                    )
                }
                Thread.sleep(100)
            }
            assertEquals(second64, remote)
            captureScreenshot("shot-image-clipboard.png")
        } finally {
            port.copyText("")
            File(context.cacheDir, "clipboard").deleteRecursively()
            cleanupAfterTest(fixture, workspace, emptyList())
        }
    }

    @Test
    fun overflowMenuListsAndRunsWorkspaceActions() {
        val workspace = "android-emulator-menu-${System.currentTimeMillis()}"
        val tabs = listOf("editor")
        var fixture: FixtureTransport? = null
        try {
            val current = runBlocking {
                val created = newFixtureTransport(config)
                fixture = created
                createWorkspace(created, workspace, tabs)
                created
            }
            runBlocking { readWorkspace(current, workspace, tabs.size + 1) }
            driveConnect(config.hostKey)
            awaitState { it.page == DenPage.WORKSPACES && !it.busy }
            clearKeyFormState()
            viewModel.takeover(workspace)
            awaitState { it.page == DenPage.ATTACHED && !it.busy }

            composeRule.onNodeWithContentDescription("Workspace actions").performClick()
            composeRule.onNodeWithText("Workspaces").assertIsDisplayed()
            composeRule.onNodeWithText("Reconnect").assertIsDisplayed()
            composeRule.onNodeWithText("Disconnect").assertIsDisplayed()
            captureScreenshot("shot-tab-menu.png")
            composeRule.onNodeWithText("Disconnect").performClick()
            awaitState { it.page == DenPage.CONNECT && !it.busy }
        } finally {
            cleanupAfterTest(fixture, workspace, tabs)
        }
    }

    @Test
    fun reconnectPreservesIdentitiesAndTabs() {
        val workspace = "android-emulator-two"
        val tabs = listOf("alpha", "editor")
        var fixture: FixtureTransport? = null
        try {
            val current = runBlocking {
                val created = newFixtureTransport(config)
                fixture = created
                createWorkspace(created, workspace, tabs)
                created
            }
            val before = runBlocking { readWorkspace(current, workspace, tabs.size + 1) }
            val namesBefore = runBlocking { readZmxNames(current) }

            driveConnect(config.hostKey)
            awaitState { it.page == DenPage.WORKSPACES && !it.busy }
            clearKeyFormState()
            viewModel.takeover(workspace)
            val attached = awaitState { it.page == DenPage.ATTACHED && !it.busy }
            val sessionsBefore = attached.tabs.map { tab -> tab.session }

            composeRule.onNodeWithContentDescription("Workspace actions").performClick()
            composeRule.onNodeWithText("Reconnect").performClick()
            awaitState { it.busy }
            val restored = awaitState { !it.busy && it.page == DenPage.ATTACHED }
            assertEquals(workspace, restored.workspace)
            assertEquals(tabs.size + 1, restored.attachedCount)
            assertEquals(sessionsBefore, restored.tabs.map { tab -> tab.session })
            assertNull(restored.errorText)
            assertNull(restored.connectError)

            val after = runBlocking { readWorkspace(current, workspace, tabs.size + 1) }
            assertEquals(before.legs, after.legs)
            assertEquals(namesBefore, runBlocking { readZmxNames(current) })
        } finally {
            cleanupAfterTest(fixture, workspace, tabs)
        }
    }

    @Test
    fun autoReconnectRestoresSelectedTabAfterActivityReload() {
        val workspace = "android-emulator-auto-${System.currentTimeMillis()}"
        val tabs = listOf("editor")
        val editorSession = "$workspace:editor"
        var fixture: FixtureTransport? = null
        val preferences = InstrumentationRegistry.getInstrumentation().targetContext.getSharedPreferences(
            SharedPreferencesReconnectStore.PREFERENCES_NAME,
            Context.MODE_PRIVATE,
        )
        try {
            val current = runBlocking {
                val created = newFixtureTransport(config)
                fixture = created
                createShellTabs(created, workspace, tabs)
                created
            }
            runBlocking { readWorkspace(current, workspace, tabs.size + 1) }

            driveConnect(config.hostKey)
            awaitState { it.page == DenPage.WORKSPACES && !it.busy }
            clearKeyFormState()
            viewModel.takeover(workspace)
            val attached = awaitState { it.page == DenPage.ATTACHED && !it.busy }
            val editorTitle = attached.tabs.single { it.session == editorSession }.title
            clickTab(editorTitle)
            awaitState { it.selectedTab == editorSession && !it.busy }
            val previousEmulator = viewModel.terminalFor(editorSession)
                ?: throw AssertionError("no termlib emulator for $editorSession")

            val payload = preferences.getString(SharedPreferencesReconnectStore.REQUEST_KEY, null)
                ?: throw AssertionError("auto reconnect record was not saved")
            assertTrue(payload.contains('.'))
            assertFalse(payload.contains(config.privateKey))
            assertFalse(payload.contains(workspace))
            val ciphertext = Base64.decode(payload.substringAfter('.'), Base64.NO_WRAP)
            assertFalse(String(ciphertext, Charsets.ISO_8859_1).contains(config.privateKey))

            if (Build.VERSION.SDK_INT >= 37) {
                InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(
                    InstrumentationRegistry.getInstrumentation().targetContext.packageName,
                    Manifest.permission.ACCESS_LOCAL_NETWORK,
                )
            }
            composeRule.activity.intent.putExtra(DenEmulatorTestActivity.EXTRA_RESTORE_ON_CREATE, true)
            composeRule.activity.viewModelStore.clear()
            Thread.sleep(1000)
            composeRule.activityRule.scenario.recreate()

            val restored = awaitState(90_000) {
                it.page == DenPage.ATTACHED && !it.busy && it.selectedTab == editorSession &&
                    viewModel.terminalFor(editorSession) !== previousEmulator
            }
            assertEquals(workspace, restored.workspace)
            assertNull(restored.connectError)
            assertNull(restored.errorText)
            val restoredEmulator = viewModel.terminalFor(editorSession)
                ?: throw AssertionError("no restored termlib emulator for $editorSession")
            typeText(restoredEmulator, "printf 'AUTORESTORE_%s\\n' OK")
            restoredEmulator.dispatchKey(0, KEY_ENTER)
            awaitState(30_000) { it.outputText.contains("AUTORESTORE_OK") }
            captureScreenshot("shot-auto-reconnect.png")

            viewModel.disconnect()
            awaitState { it.page == DenPage.CONNECT && !it.busy }
            assertNull(preferences.getString(SharedPreferencesReconnectStore.REQUEST_KEY, null))
        } finally {
            cleanupAfterTest(fixture, workspace, tabs)
        }
    }

    @Test
    fun autoReconnectStaysOnConnectWhenLastPageWasNotTabs() {
        val workspace = "android-emulator-restore-gate-${System.currentTimeMillis()}"
        val tabs = listOf("editor")
        var fixture: FixtureTransport? = null
        try {
            val current = runBlocking {
                val created = newFixtureTransport(config)
                fixture = created
                createShellTabs(created, workspace, tabs)
                created
            }
            runBlocking { readWorkspace(current, workspace, tabs.size + 1) }
            for (lastPage in listOf(DenPage.WORKSPACES, DenPage.SETTINGS)) {
                driveConnect(config.hostKey)
                awaitState { it.page == DenPage.WORKSPACES && !it.busy }
                clearKeyFormState()
                viewModel.takeover(workspace)
                awaitState { it.page == DenPage.ATTACHED && !it.busy }
                if (lastPage == DenPage.WORKSPACES) {
                    viewModel.backToWorkspaces()
                    awaitState { it.page == DenPage.WORKSPACES && !it.busy }
                } else {
                    viewModel.openSettings()
                    awaitState { it.page == DenPage.SETTINGS && !it.busy }
                }
                val saved = SharedPreferencesReconnectStore(
                    InstrumentationRegistry.getInstrumentation().targetContext,
                ).load()
                assertFalse(saved?.restoreOnLaunch ?: true)

                composeRule.activity.intent.putExtra(DenEmulatorTestActivity.EXTRA_RESTORE_ON_CREATE, true)
                composeRule.activity.viewModelStore.clear()
                composeRule.activityRule.scenario.recreate()
                Thread.sleep(4500)

                assertEquals(DenPage.CONNECT, viewModel.state.value.page)
                assertFalse(viewModel.state.value.busy)
                assertEquals(tabs.size + 1, runBlocking { readWorkspace(current, workspace, tabs.size + 1) }.legs.size)
                composeRule.activity.intent.removeExtra(DenEmulatorTestActivity.EXTRA_RESTORE_ON_CREATE)
            }

            composeRule.activity.intent.putExtra(DenEmulatorTestActivity.EXTRA_RESTORE_ON_CREATE, true)
            composeRule.activity.viewModelStore.clear()
            composeRule.activityRule.scenario.recreate()
            Thread.sleep(4500)

            assertEquals(DenPage.CONNECT, viewModel.state.value.page)
            assertFalse(viewModel.state.value.busy)
            assertFalse(
                SharedPreferencesReconnectStore(
                    InstrumentationRegistry.getInstrumentation().targetContext,
                ).load()?.restoreOnLaunch ?: true,
            )
        } finally {
            composeRule.activity.intent.removeExtra(DenEmulatorTestActivity.EXTRA_RESTORE_ON_CREATE)
            cleanupAfterTest(fixture, workspace, tabs)
        }
    }

    @Test
    fun staleRouteReconnectsAutomaticallyAfterRecents() {
        val workspace = "android-emulator-recents-${System.currentTimeMillis()}"
        val tabs = listOf("editor")
        val editorSession = "$workspace:editor"
        var fixture: FixtureTransport? = null
        try {
            keyEvent("KEYCODE_WAKEUP")
            shellCommand("wm dismiss-keyguard")
            val current = runBlocking {
                val created = newFixtureTransport(config)
                fixture = created
                createShellTabs(created, workspace, tabs)
                created
            }
            runBlocking { readWorkspace(current, workspace, tabs.size + 1) }
            driveConnect(config.hostKey)
            awaitState { it.page == DenPage.WORKSPACES && !it.busy }
            clearKeyFormState()
            viewModel.takeover(workspace)
            val attached = awaitState { it.page == DenPage.ATTACHED && !it.busy }
            clickTab(attached.tabs.single { it.session == editorSession }.title)
            awaitState { it.selectedTab == editorSession && !it.busy }
            val previousEmulator = viewModel.terminalFor(editorSession)
                ?: throw AssertionError("no termlib emulator for $editorSession")

            globalAction(AccessibilityService.GLOBAL_ACTION_HOME)
            awaitActivityBackgrounded()
            runBlocking { killRouteBridges(current) }
            awaitState(30_000) { it.errorText?.startsWith("Route ") == true }
            globalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)
            Thread.sleep(1200)
            shellCommand("input tap 160 300")
            awaitActivityState(Lifecycle.State.RESUMED)

            verifyAutomaticResume(editorSession, previousEmulator, "RECENTS_RESUME")
            captureScreenshot("shot-recents-resume.png")
        } finally {
            cleanupAfterTest(fixture, workspace, tabs)
        }
    }

    @Test
    fun staleRouteReconnectsAutomaticallyAfterLockUnlock() {
        val workspace = "android-emulator-lock-${System.currentTimeMillis()}"
        val tabs = listOf("editor")
        val editorSession = "$workspace:editor"
        var fixture: FixtureTransport? = null
        try {
            keyEvent("KEYCODE_WAKEUP")
            shellCommand("wm dismiss-keyguard")
            awaitActivityState(Lifecycle.State.RESUMED)
            val current = runBlocking {
                val created = newFixtureTransport(config)
                fixture = created
                createShellTabs(created, workspace, tabs)
                created
            }
            runBlocking { readWorkspace(current, workspace, tabs.size + 1) }
            driveConnect(config.hostKey)
            awaitState { it.page == DenPage.WORKSPACES && !it.busy }
            clearKeyFormState()
            viewModel.takeover(workspace)
            val attached = awaitState { it.page == DenPage.ATTACHED && !it.busy }
            clickTab(attached.tabs.single { it.session == editorSession }.title)
            awaitState { it.selectedTab == editorSession && !it.busy }
            val previousEmulator = viewModel.terminalFor(editorSession)
                ?: throw AssertionError("no termlib emulator for $editorSession")

            globalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)
            awaitActivityBackgrounded()
            runBlocking { killRouteBridges(current) }
            awaitState(30_000) { it.errorText?.startsWith("Route ") == true }
            keyEvent("KEYCODE_WAKEUP")
            shellCommand("wm dismiss-keyguard")
            awaitActivityState(Lifecycle.State.RESUMED)

            verifyAutomaticResume(editorSession, previousEmulator, "LOCK_RESUME")
            captureScreenshot("shot-lock-resume.png")
        } finally {
            keyEvent("KEYCODE_WAKEUP")
            shellCommand("wm dismiss-keyguard")
            cleanupAfterTest(fixture, workspace, tabs)
        }
    }

    @Test
    fun corruptAutoReconnectShowsErrorAndRetainsPayload() {
        val preferences = InstrumentationRegistry.getInstrumentation().targetContext.getSharedPreferences(
            SharedPreferencesReconnectStore.PREFERENCES_NAME,
            Context.MODE_PRIVATE,
        )
        val message = "Could not read auto reconnect; saved data was kept."
        preferences.edit().clear().commit()
        try {
            preferences.edit().putString(SharedPreferencesReconnectStore.REQUEST_KEY, "corrupt").commit()
            composeRule.activity.intent.putExtra(DenEmulatorTestActivity.EXTRA_RESTORE_ON_CREATE, true)
            composeRule.activityRule.scenario.recreate()

            assertTrue(
                composeRule.activity.intent.getBooleanExtra(
                    DenEmulatorTestActivity.EXTRA_RESTORE_ON_CREATE,
                    false,
                ),
            )
            composeRule.waitUntil(10_000) {
                composeRule.onAllNodesWithText("Error: $message", useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            composeRule.onNodeWithText("Connect to a den host").assertIsDisplayed()
            composeRule.onNodeWithText("Error: $message", useUnmergedTree = true).assertIsDisplayed()
            assertEquals("corrupt", preferences.getString(SharedPreferencesReconnectStore.REQUEST_KEY, null))
        } finally {
            composeRule.activity.intent.removeExtra(DenEmulatorTestActivity.EXTRA_RESTORE_ON_CREATE)
            preferences.edit().clear().commit()
        }
    }

    @Test
    fun wrongPinnedHostKeyShowsVisibleError() {
        driveConnect(hostKey = config.wrongHostKey)
        val failed = awaitState { it.connectError != null }
        assertEquals(DenPage.CONNECT, failed.page)
        val message = failed.connectError ?: throw AssertionError("missing connect error")
        try {
            captureScreenshot("shot-error.png")
            assertVisibleText("Error: $message")
        } finally {
            clearKeyFormState()
        }
    }

    @Test
    fun hostCloseRequestCausesVisibleAutoDetach() {
        val workspace = "android-emulator-four"
        val tabs = listOf("alpha", "editor")
        var fixture: FixtureTransport? = null
        try {
            val current = runBlocking {
                val created = newFixtureTransport(config)
                fixture = created
                createWorkspace(created, workspace, tabs)
                created
            }
            val before = runBlocking { readWorkspace(current, workspace, tabs.size + 1) }
            val namesBefore = runBlocking { readZmxNames(current) }

            driveConnect(config.hostKey)
            awaitState { it.page == DenPage.WORKSPACES && !it.busy }
            clearKeyFormState()
            viewModel.takeover(workspace)
            awaitState { it.page == DenPage.ATTACHED && !it.busy }

            val focus = runBlocking { current.exec(DenCommand.focus(workspace)) }
            assertEquals(2, focus.exitCode)
            assertTrue(focus.stderr.contains("the screen that shows this session did not answer"))

            awaitState(90_000) { it.page == DenPage.WORKSPACES && !it.busy }

            val after = runBlocking { readWorkspace(current, workspace, tabs.size + 1) }
            assertEquals(before.legs, after.legs)
            assertEquals(namesBefore, runBlocking { readZmxNames(current) })
        } finally {
            cleanupAfterTest(fixture, workspace, tabs)
        }
    }

    @Test
    fun terminalStatusMessagesStayOutOfTerminalView() {
        val workspace = "android-emulator-status-${System.currentTimeMillis()}"
        val tabs = listOf("vibe")
        val session = "$workspace:vibe"
        var fixture: FixtureTransport? = null
        try {
            val current = runBlocking {
                val created = newFixtureTransport(config)
                fixture = created
                createShellTabs(created, workspace, tabs)
                created
            }
            runBlocking { readWorkspace(current, workspace, tabs.size + 1) }
            runBlocking { awaitStatusTail(current, session) }

            driveConnect(config.hostKey)
            awaitState { it.page == DenPage.WORKSPACES && !it.busy }
            clearKeyFormState()
            viewModel.takeover(workspace)
            awaitState { it.page == DenPage.ATTACHED && !it.busy }
            viewModel.selectTab(session)
            awaitState { it.selectedTab == session && !it.busy }

            val emulator = viewModel.terminalFor(session)
                ?: throw AssertionError("no termlib emulator for $session")
            typeText(emulator, "printf '\\033]7501;working\\007'; echo STATUS_COMMAND_OK")
            emulator.dispatchKey(0, KEY_ENTER)
            awaitState { it.outputText.contains("STATUS_COMMAND_OK") }
            val status = "$session: working"
            awaitState { it.statusText == status }
            assertTrue(
                composeRule.onAllNodesWithText(status, useUnmergedTree = true)
                    .fetchSemanticsNodes().isEmpty(),
            )

            typeText(emulator, "printf '\\033]777;notify;vibe;build finished\\007'; echo NOTIFY_COMMAND_OK")
            emulator.dispatchKey(0, KEY_ENTER)
            awaitState { it.outputText.contains("NOTIFY_COMMAND_OK") }
            val notification = "$session: vibe: build finished"
            val blocked = "$session: blocked"
            awaitState { it.notifyText == notification && it.statusText == blocked }
            assertTrue(
                composeRule.onAllNodesWithText(notification, useUnmergedTree = true)
                    .fetchSemanticsNodes().isEmpty(),
            )
            assertTrue(
                composeRule.onAllNodesWithText(blocked, useUnmergedTree = true)
                    .fetchSemanticsNodes().isEmpty(),
            )
            captureScreenshot("shot-status-row.png")
        } catch (error: Throwable) {
            captureScreenshot("shot-status-row-failure.png")
            throw error
        } finally {
            cleanupAfterTest(fixture, workspace, tabs)
        }
    }

    @Test
    fun themeSelectionChangesColorsAndPersistsAfterActivityReload() {
        val preferences = InstrumentationRegistry.getInstrumentation().targetContext.getSharedPreferences(
            SharedPreferencesThemeStore.PREFERENCES_NAME,
            Context.MODE_PRIVATE,
        )
        try {
            assertTrue(
                composeRule.onAllNodesWithText("Light", useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .isEmpty(),
            )
            composeRule.onNodeWithContentDescription("Settings").performClick()
            awaitState { it.page == DenPage.SETTINGS && !it.busy }
            composeRule.onNodeWithTag("app-theme-light").performClick()
            awaitState { it.theme == DenTheme.LIGHT }
            composeRule.onNodeWithTag("app-theme-light").assertIsSelected()
            val lightLuminance = rootBackgroundLuminance()
            captureScreenshot("shot-theme-light.png")

            composeRule.onNodeWithTag("app-theme-dark").performClick()
            awaitState { it.theme == DenTheme.DARK }
            composeRule.onNodeWithTag("app-theme-dark").assertIsSelected()
            val darkLuminance = rootBackgroundLuminance()
            captureScreenshot("shot-theme-dark.png")
            captureDeviceScreenshot("shot-theme-dark-device.png")
            assertTrue(
                "light=$lightLuminance dark=$darkLuminance",
                lightLuminance > 0.5 && darkLuminance < 0.5 && darkLuminance < lightLuminance,
            )
            assertEquals(
                DenTheme.DARK.name,
                preferences.getString(SharedPreferencesThemeStore.THEME_KEY, null),
            )

            composeRule.activity.intent.removeExtra(DenEmulatorTestActivity.EXTRA_RESTORE_ON_CREATE)
            composeRule.activity.viewModelStore.clear()
            composeRule.activityRule.scenario.recreate()
            awaitState { it.theme == DenTheme.DARK && it.page == DenPage.CONNECT }
            composeRule.onNodeWithContentDescription("Settings").performClick()
            awaitState { it.page == DenPage.SETTINGS && !it.busy }
            composeRule.onNodeWithTag("app-theme-dark").assertIsSelected()
            assertTrue(rootBackgroundLuminance() < 0.5)

            composeRule.onNodeWithTag("app-theme-system").performClick()
            awaitState { it.theme == DenTheme.SYSTEM }
            composeRule.onNodeWithTag("app-theme-system").assertIsSelected()
        } finally {
            viewModel.onThemeChange(DenTheme.SYSTEM)
        }
    }

    @Test
    fun terminalSettingsApplyToExistingEmulatorAndPersist() {
        val workspace = "android-emulator-settings-${System.currentTimeMillis()}"
        var fixture: FixtureTransport? = null
        val preferences = InstrumentationRegistry.getInstrumentation().targetContext.getSharedPreferences(
            SharedPreferencesThemeStore.PREFERENCES_NAME,
            Context.MODE_PRIVATE,
        )
        try {
            viewModel.onTerminalThemeChange(TerminalTheme.DEFAULT)
            viewModel.onTerminalThemeModeChange(TerminalThemeMode.CUSTOM)
            viewModel.onFontSizeChange(11)
            val current = runBlocking {
                val created = newFixtureTransport(config)
                fixture = created
                createShellWorkspace(created, workspace)
                created
            }
            runBlocking { readWorkspace(current, workspace, 1) }
            driveConnect(config.hostKey)
            awaitState { it.page == DenPage.WORKSPACES && !it.busy }
            clearKeyFormState()
            viewModel.takeover(workspace)
            awaitState { it.page == DenPage.ATTACHED && !it.busy }
            val emulator = viewModel.terminalFor(workspace)
                ?: throw AssertionError("no termlib emulator for $workspace")
            composeRule.waitForIdle()
            val initialDimensions = emulator.dimensions
            assertTrue(
                "initial dimensions=$initialDimensions",
                initialDimensions.columns in 1..79,
            )

            composeRule.onNodeWithContentDescription("Workspace actions").performClick()
            composeRule.onNodeWithText("Settings").performClick()
            awaitState { it.page == DenPage.SETTINGS && !it.busy }
            composeRule.onNodeWithTag("terminal-theme-catppuccin").performClick()
            awaitState { it.terminalTheme == TerminalTheme.CATPPUCCIN }
            composeRule.onNodeWithText("14 sp").performClick()
            awaitState { it.fontSizeSp == 14 }
            assertEquals(
                TerminalTheme.CATPPUCCIN.name,
                preferences.getString(SharedPreferencesThemeStore.TERMINAL_THEME_KEY, null),
            )
            assertEquals(14, preferences.getInt(SharedPreferencesThemeStore.FONT_SIZE_KEY, -1))
            captureScreenshot("shot-terminal-settings.png")

            composeRule.onNodeWithText("Back").performScrollTo().performClick()
            awaitState { it.page == DenPage.ATTACHED && !it.busy }
            composeRule.waitForIdle()
            assertSame(emulator, viewModel.terminalFor(workspace))
            awaitState(30_000) {
                val dimensions = emulator.dimensions
                dimensions.rows < initialDimensions.rows ||
                    dimensions.columns < initialDimensions.columns
            }
            val background = rootCenterRightPixel()
            assertEquals(30, (background ushr 16) and 0xff)
            assertEquals(30, (background ushr 8) and 0xff)
            assertEquals(46, background and 0xff)
            captureScreenshot("shot-terminal-catppuccin.png")

            typeText(emulator, "printf 'SETTINGS_%s\\n' OK")
            emulator.dispatchKey(0, KEY_ENTER)
            awaitState(30_000) { it.outputText.contains("SETTINGS_OK") }

            viewModel.disconnect()
            awaitState { it.page == DenPage.CONNECT && !it.busy }
            composeRule.activity.viewModelStore.clear()
            composeRule.activityRule.scenario.recreate()
            awaitState { it.page == DenPage.CONNECT && !it.busy }
            composeRule.onNodeWithContentDescription("Settings").performClick()
            awaitState { it.page == DenPage.SETTINGS && !it.busy }
            composeRule.onNodeWithTag("terminal-theme-catppuccin").assertIsSelected()
            composeRule.onNodeWithText("14 sp").assertIsSelected()
        } finally {
            if (viewModel.state.value.page == DenPage.SETTINGS) {
                viewModel.closeSettings()
            }
            viewModel.onTerminalThemeChange(TerminalTheme.DEFAULT)
            viewModel.onTerminalThemeModeChange(TerminalThemeMode.CUSTOM)
            viewModel.onFontSizeChange(11)
            cleanupAfterTest(fixture, workspace, emptyList())
        }
    }

    @Test
    fun terminalThemeModeChangesExistingEmulatorAndFollowsSystem() {
        val workspace = "android-emulator-theme-mode-${System.currentTimeMillis()}"
        var fixture: FixtureTransport? = null
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val themeStore = SharedPreferencesThemeStore(context)
        val preferences = context.getSharedPreferences(
            SharedPreferencesThemeStore.PREFERENCES_NAME,
            Context.MODE_PRIVATE,
        )
        fun assertBackground(red: Int, green: Int, blue: Int) {
            composeRule.waitForIdle()
            val background = rootCenterRightPixel()
            assertEquals(red, (background ushr 16) and 0xff)
            assertEquals(green, (background ushr 8) and 0xff)
            assertEquals(blue, background and 0xff)
        }
        try {
            shellCommand("cmd uimode night no")
            awaitState { !it.systemInDarkTheme }
            viewModel.onThemeChange(DenTheme.LIGHT)
            viewModel.onTerminalThemeChange(TerminalTheme.DEFAULT)
            viewModel.onTerminalThemeModeChange(TerminalThemeMode.CUSTOM)
            val current = runBlocking {
                val created = newFixtureTransport(config)
                fixture = created
                createShellWorkspace(created, workspace)
                created
            }
            runBlocking { readWorkspace(current, workspace, 1) }
            driveConnect(config.hostKey)
            awaitState { it.page == DenPage.WORKSPACES && !it.busy }
            clearKeyFormState()
            viewModel.takeover(workspace)
            awaitState { it.page == DenPage.ATTACHED && !it.busy }
            val emulator = viewModel.terminalFor(workspace)
                ?: throw AssertionError("no termlib emulator for $workspace")

            composeRule.onNodeWithContentDescription("Workspace actions").performClick()
            composeRule.onNodeWithText("Settings").performClick()
            awaitState { it.page == DenPage.SETTINGS && !it.busy }
            composeRule.onNodeWithTag("terminal-theme-catppuccin").performClick()
            awaitState { it.terminalTheme == TerminalTheme.CATPPUCCIN }
            composeRule.onNodeWithTag("terminal-theme-mode-custom").assertIsSelected()
            composeRule.onNodeWithText("Back").performScrollTo().performClick()
            awaitState { it.page == DenPage.ATTACHED && !it.busy }
            assertSame(emulator, viewModel.terminalFor(workspace))
            assertBackground(30, 30, 46)
            captureScreenshot("shot-terminal-mode-custom.png")

            composeRule.onNodeWithContentDescription("Workspace actions").performClick()
            composeRule.onNodeWithText("Settings").performClick()
            awaitState { it.page == DenPage.SETTINGS && !it.busy }
            composeRule.onNodeWithTag("terminal-theme-mode-light").performClick()
            awaitState {
                it.terminalThemeMode == TerminalThemeMode.LIGHT &&
                    it.resolvedTerminalTheme == TerminalTheme.CATPPUCCIN_LATTE
            }
            assertEquals(
                TerminalThemeMode.LIGHT.name,
                preferences.getString(SharedPreferencesThemeStore.TERMINAL_THEME_MODE_KEY, null),
            )
            composeRule.onNodeWithText("Back").performScrollTo().performClick()
            awaitState { it.page == DenPage.ATTACHED && !it.busy }
            assertSame(emulator, viewModel.terminalFor(workspace))
            assertBackground(250, 250, 251)
            captureScreenshot("shot-terminal-mode-light.png")

            composeRule.onNodeWithContentDescription("Workspace actions").performClick()
            composeRule.onNodeWithText("Settings").performClick()
            awaitState { it.page == DenPage.SETTINGS && !it.busy }
            composeRule.onNodeWithTag("terminal-theme-mode-dark").performClick()
            awaitState {
                it.terminalThemeMode == TerminalThemeMode.DARK &&
                    it.resolvedTerminalTheme == TerminalTheme.CATPPUCCIN
            }
            composeRule.onNodeWithText("Back").performScrollTo().performClick()
            awaitState { it.page == DenPage.ATTACHED && !it.busy }
            assertSame(emulator, viewModel.terminalFor(workspace))
            assertBackground(30, 30, 46)
            captureScreenshot("shot-terminal-mode-dark.png")

            composeRule.onNodeWithContentDescription("Workspace actions").performClick()
            composeRule.onNodeWithText("Settings").performClick()
            awaitState { it.page == DenPage.SETTINGS && !it.busy }
            composeRule.onNodeWithTag("terminal-theme-mode-system").performClick()
            awaitState { it.terminalThemeMode == TerminalThemeMode.SYSTEM }
            assertEquals(
                TerminalThemeMode.SYSTEM.name,
                preferences.getString(SharedPreferencesThemeStore.TERMINAL_THEME_MODE_KEY, null),
            )
            composeRule.onNodeWithText("Back").performScrollTo().performClick()
            awaitState {
                it.page == DenPage.ATTACHED && !it.busy && !it.systemInDarkTheme &&
                    it.resolvedTerminalTheme == TerminalTheme.CATPPUCCIN_LATTE
            }
            assertSame(emulator, viewModel.terminalFor(workspace))
            assertBackground(250, 250, 251)
            captureScreenshot("shot-terminal-mode-system-light.png")

            shellCommand("cmd uimode night yes")
            awaitState(30_000) {
                it.page == DenPage.ATTACHED && !it.busy && it.systemInDarkTheme &&
                    it.resolvedTerminalTheme == TerminalTheme.CATPPUCCIN
            }
            assertSame(emulator, viewModel.terminalFor(workspace))
            assertBackground(30, 30, 46)
            captureScreenshot("shot-terminal-mode-system-dark.png")

            shellCommand("cmd uimode night no")
            awaitState(30_000) {
                it.page == DenPage.ATTACHED && !it.busy && !it.systemInDarkTheme &&
                    it.resolvedTerminalTheme == TerminalTheme.CATPPUCCIN_LATTE
            }
            assertSame(emulator, viewModel.terminalFor(workspace))
            assertBackground(250, 250, 251)

            viewModel.disconnect()
            awaitState { it.page == DenPage.CONNECT && !it.busy }
            composeRule.activity.intent.removeExtra(DenEmulatorTestActivity.EXTRA_RESTORE_ON_CREATE)
            composeRule.activity.viewModelStore.clear()
            composeRule.activityRule.scenario.recreate()
            awaitState { it.page == DenPage.CONNECT && !it.busy }
            composeRule.onNodeWithContentDescription("Settings").performClick()
            awaitState {
                it.page == DenPage.SETTINGS && !it.busy &&
                    it.terminalThemeMode == TerminalThemeMode.SYSTEM
            }
            composeRule.onNodeWithTag("terminal-theme-mode-system")
                .performScrollTo()
                .assertIsSelected()
        } finally {
            shellCommand("cmd uimode night no")
            if (viewModel.state.value.page == DenPage.SETTINGS) {
                viewModel.closeSettings()
            }
            viewModel.onTerminalThemeModeChange(TerminalThemeMode.CUSTOM)
            viewModel.onTerminalThemeChange(TerminalTheme.DEFAULT)
            viewModel.onThemeChange(DenTheme.SYSTEM)
            cleanupAfterTest(fixture, workspace, emptyList())
        }
    }

    @Test
    fun terminalNerdFontRendersGlyphAndPersists() {
        val workspace = "android-emulator-font-${System.currentTimeMillis()}"
        var fixture: FixtureTransport? = null
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val themeStore = SharedPreferencesThemeStore(context)
        val preferences = context.getSharedPreferences(
            SharedPreferencesThemeStore.PREFERENCES_NAME,
            Context.MODE_PRIVATE,
        )
        try {
            val current = runBlocking {
                val created = newFixtureTransport(config)
                fixture = created
                createShellWorkspace(created, workspace)
                created
            }
            runBlocking { readWorkspace(current, workspace, 1) }
            driveConnect(config.hostKey)
            awaitState { it.page == DenPage.WORKSPACES && !it.busy }
            clearKeyFormState()
            viewModel.takeover(workspace)
            awaitState { it.page == DenPage.ATTACHED && !it.busy }
            val emulator = viewModel.terminalFor(workspace)
                ?: throw AssertionError("no termlib emulator for $workspace")
            typeText(emulator, "python3 -c 'print(\"NF_\"+chr(0xe0b0)+\"_END\")'")
            emulator.dispatchKey(0, KEY_ENTER)
            awaitState(30_000) {
                it.outputText.contains("NF_") && it.outputText.contains("_END")
            }
            composeRule.waitForIdle()
            val systemTerminal = composeRule.onRoot().captureToImage().asAndroidBitmap()
            saveScreenshot(systemTerminal, "shot-terminal-font-system.png")

            composeRule.onNodeWithContentDescription("Workspace actions").performClick()
            composeRule.onNodeWithText("Settings").performClick()
            awaitState { it.page == DenPage.SETTINGS && !it.busy }
            composeRule.onNodeWithText("JetBrains Mono NF").performScrollTo().performClick()
            awaitState { it.terminalFont == TerminalFont.JETBRAINS_MONO_NERD }
            assertEquals(
                TerminalFont.JETBRAINS_MONO_NERD.name,
                preferences.getString(SharedPreferencesThemeStore.TERMINAL_FONT_KEY, null),
            )
            val license = context.assets.open("licenses/JetBrainsMonoNerdFont-OFL.txt")
                .bufferedReader().use { it.readText() }
            assertTrue(license.contains("SIL OPEN FONT LICENSE"))
            val typeface = TerminalFont.JETBRAINS_MONO_NERD.typeface(context)
            assertTrue(typeface !== Typeface.MONOSPACE)
            val glyph = String(Character.toChars(0xe0b0))
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = 48f
                color = Color.WHITE
                this.typeface = typeface
            }
            assertTrue(paint.hasGlyph(glyph))
            val glyphBitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
            Canvas(glyphBitmap).apply {
                drawColor(Color.BLACK)
                drawText(glyph, 8f, 64f, paint)
            }
            var litPixels = 0
            for (y in 0 until glyphBitmap.height) {
                for (x in 0 until glyphBitmap.width) {
                    if (Color.red(glyphBitmap.getPixel(x, y)) > 128) {
                        litPixels += 1
                    }
                }
            }
            assertTrue("glyph pixels=$litPixels", litPixels > 20)
            saveScreenshot(glyphBitmap, "shot-nerd-font-glyph.png")

            composeRule.onNodeWithText("Back").performScrollTo().performClick()
            awaitState { it.page == DenPage.ATTACHED && !it.busy }
            composeRule.waitForIdle()
            Thread.sleep(500)
            val nerdTerminal = composeRule.onRoot().captureToImage().asAndroidBitmap()
            saveScreenshot(nerdTerminal, "shot-terminal-font-nerd.png")
            val difference = bitmapDifference(systemTerminal, nerdTerminal, top = 72, bottom = 240)
            assertTrue("terminal font pixel difference=$difference", difference > 100)

            viewModel.disconnect()
            awaitState { it.page == DenPage.CONNECT && !it.busy }
            composeRule.activity.intent.removeExtra(DenEmulatorTestActivity.EXTRA_RESTORE_ON_CREATE)
            composeRule.activity.viewModelStore.clear()
            composeRule.activityRule.scenario.recreate()
            awaitState { it.page == DenPage.CONNECT && !it.busy }
            composeRule.onNodeWithContentDescription("Settings").performClick()
            awaitState {
                it.page == DenPage.SETTINGS && !it.busy &&
                    it.terminalFont == TerminalFont.JETBRAINS_MONO_NERD
            }
            composeRule.onNodeWithText("JetBrains Mono NF").performScrollTo().assertIsSelected()
        } finally {
            themeStore.saveTerminalFont(TerminalFont.SYSTEM)
            cleanupAfterTest(fixture, workspace, emptyList())
        }
    }

    @Test
    fun terminalKeysPasteAndResizeReachRemoteShell() {
        val workspace = "android-emulator-term"
        var fixture: FixtureTransport? = null
        try {
            val current = runBlocking {
                val created = newFixtureTransport(config)
                fixture = created
                createShellWorkspace(created, workspace)
                created
            }
            runBlocking { readWorkspace(current, workspace, 1) }

            driveConnect(config.hostKey)
            awaitState { it.page == DenPage.WORKSPACES && !it.busy }
            clearKeyFormState()
            viewModel.takeover(workspace)
            val attached = awaitState { it.page == DenPage.ATTACHED && !it.busy }
            assertEquals(workspace, attached.selectedTab)

            val emulator = viewModel.terminalFor(workspace)
                ?: throw AssertionError("no termlib emulator for $workspace")

            typeText(emulator, "printf 'KEY_%s\\n' OK")
            emulator.dispatchKey(0, KEY_ENTER)
            awaitState(30_000) { it.outputText.contains("KEY_OK") }

            viewModel.pasteTerminalInput(workspace, "printf 'PASTE_%s\\n' OK")
            emulator.dispatchKey(0, KEY_ENTER)
            awaitState(30_000) { it.outputText.contains("PASTE_OK") }
            captureScreenshot("shot-terminal-input.png")

            emulator.resize(33, 101)
            val deadline = System.currentTimeMillis() + 30_000
            var resized = false
            while (System.currentTimeMillis() < deadline && !resized) {
                typeText(emulator, "stty size")
                emulator.dispatchKey(0, KEY_ENTER)
                Thread.sleep(1500)
                resized = viewModel.state.value.outputText.contains("33 101")
            }
            assertTrue("remote pty never reported 33 101", resized)
        } finally {
            cleanupAfterTest(fixture, workspace, emptyList())
        }
    }

    @Test
    fun extraKeysEditRemoteShellInput() {
        val workspace = "android-emulator-keys-${System.currentTimeMillis()}"
        var fixture: FixtureTransport? = null
        try {
            val current = runBlocking {
                val created = newFixtureTransport(config)
                fixture = created
                createShellWorkspace(created, workspace)
                created
            }
            runBlocking { readWorkspace(current, workspace, 1) }

            driveConnect(config.hostKey)
            awaitState { it.page == DenPage.WORKSPACES && !it.busy }
            clearKeyFormState()
            viewModel.takeover(workspace)
            awaitState { it.page == DenPage.ATTACHED && !it.busy }

            val emulator = viewModel.terminalFor(workspace)
                ?: throw AssertionError("no termlib emulator for $workspace")
            typeText(emulator, "printf 'EXTRA_%s_END\\n' PASSX")
            focusTerminal()
            clickExtraKey("CTRL")
            assertEquals(StickyState.ONCE, viewModel.modifiers.ctrl)
            clickExtraKey("CTRL")
            assertEquals(StickyState.OFF, viewModel.modifiers.ctrl)
            clickExtraKey("LEFT")
            clickExtraKey("DEL")
            emulator.dispatchKey(0, KEY_ENTER)

            awaitState(30_000) { it.outputText.contains("EXTRA_PASS_END") }
            captureScreenshot("shot-extra-keys.png")
        } finally {
            cleanupAfterTest(fixture, workspace, emptyList())
        }
    }

    @Test
    fun extraKeysLayoutPersistsAndControlsTerminalRow() {
        val workspace = "android-emulator-key-layout-${System.currentTimeMillis()}"
        var fixture: FixtureTransport? = null
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val themeStore = SharedPreferencesThemeStore(context)
        try {
            val current = runBlocking {
                val created = newFixtureTransport(config)
                fixture = created
                createShellWorkspace(created, workspace)
                created
            }
            runBlocking { readWorkspace(current, workspace, 1) }
            driveConnect(config.hostKey)
            awaitState { it.page == DenPage.WORKSPACES && !it.busy }
            clearKeyFormState()
            viewModel.takeover(workspace)
            awaitState { it.page == DenPage.ATTACHED && !it.busy }
            val emulator = viewModel.terminalFor(workspace)
                ?: throw AssertionError("no termlib emulator for $workspace")

            composeRule.onNodeWithContentDescription("Workspace actions").performClick()
            composeRule.onNodeWithText("Settings").performClick()
            awaitState { it.page == DenPage.SETTINGS && !it.busy }
            composeRule.onNodeWithTag("extra-key-visible-ESC")
                .performScrollTo()
                .performClick()
            awaitState { ExtraKey.ESC !in it.extraKeys.visible }
            val tab = composeRule.onNodeWithTag("extra-key-drag-TAB").performScrollTo()
            val escape = composeRule.onNodeWithTag("extra-key-drag-ESC")
            val tabBounds = tab.getUnclippedBoundsInRoot()
            val escapeBounds = escape.getUnclippedBoundsInRoot()
            val density = context.resources.displayMetrics.density
            composeRule.onRoot().performTouchInput {
                swipe(
                    Offset(
                        (tabBounds.left.value + tabBounds.right.value) * density / 2f,
                        (tabBounds.top.value + tabBounds.bottom.value) * density / 2f,
                    ),
                    Offset(
                        (escapeBounds.left.value + escapeBounds.right.value) * density / 2f,
                        (escapeBounds.top.value + escapeBounds.bottom.value) * density / 2f,
                    ),
                    400,
                )
            }
            awaitState {
                it.extraKeys.order.take(2) == listOf(ExtraKey.TAB, ExtraKey.ESC)
            }
            captureScreenshot("shot-extra-keys-layout-settings.png")

            composeRule.onNodeWithText("Back").performScrollTo().performClick()
            awaitState { it.page == DenPage.ATTACHED && !it.busy }
            focusTerminal()
            awaitImeVisible()
            awaitExtraKey("TAB")
            assertTrue(
                composeRule.onAllNodesWithText("ESC", useUnmergedTree = true)
                    .fetchSemanticsNodes().isEmpty(),
            )
            typeText(emulator, "printf 'LAYOUT_%s_END\\n' PASSX")
            clickExtraKey("LEFT")
            clickExtraKey("DEL")
            emulator.dispatchKey(0, KEY_ENTER)
            awaitState(30_000) { it.outputText.contains("LAYOUT_PASS_END") }
            captureDeviceScreenshot("shot-extra-keys-layout.png")

            composeRule.onNodeWithContentDescription("Workspace actions").performClick()
            composeRule.onNodeWithText("Settings").performClick()
            awaitState { it.page == DenPage.SETTINGS && !it.busy }
            composeRule.onNodeWithTag("extra-keys-enabled").performScrollTo().performClick()
            awaitState { !it.extraKeys.enabled }
            composeRule.onNodeWithText("Back").performScrollTo().performClick()
            awaitState { it.page == DenPage.ATTACHED && !it.busy }
            composeRule.waitForIdle()
            assertTrue(
                composeRule.onAllNodesWithTag(EXTRA_KEYS_ROW_TAG).fetchSemanticsNodes().isEmpty(),
            )

            viewModel.disconnect()
            awaitState { it.page == DenPage.CONNECT && !it.busy }
            composeRule.activity.intent.removeExtra(DenEmulatorTestActivity.EXTRA_RESTORE_ON_CREATE)
            composeRule.activity.viewModelStore.clear()
            composeRule.activityRule.scenario.recreate()
            awaitState { it.page == DenPage.CONNECT && !it.busy }
            composeRule.onNodeWithContentDescription("Settings").performClick()
            val restored = awaitState {
                it.page == DenPage.SETTINGS && !it.busy && !it.extraKeys.enabled &&
                    it.extraKeys.order.take(2) == listOf(ExtraKey.TAB, ExtraKey.ESC) &&
                    ExtraKey.ESC !in it.extraKeys.visible
            }
            assertEquals(listOf(ExtraKey.TAB, ExtraKey.ESC), restored.extraKeys.order.take(2))
            assertEquals(themeStore.loadExtraKeys(), restored.extraKeys)
        } finally {
            themeStore.saveExtraKeys(ExtraKeysConfig())
            cleanupAfterTest(fixture, workspace, emptyList())
        }
    }

    @Test
    fun keyboardOpeningKeepsExtraKeysVisibleAndShrinksRemoteRows() {
        val workspace = "android-emulator-insets-${System.currentTimeMillis()}"
        var fixture: FixtureTransport? = null
        try {
            val current = runBlocking {
                val created = newFixtureTransport(config)
                fixture = created
                createShellWorkspace(created, workspace)
                created
            }
            runBlocking { readWorkspace(current, workspace, 1) }

            driveConnect(config.hostKey)
            awaitState { it.page == DenPage.WORKSPACES && !it.busy }
            clearKeyFormState()
            viewModel.takeover(workspace)
            awaitState { it.page == DenPage.ATTACHED && !it.busy }

            val emulator = viewModel.terminalFor(workspace)
                ?: throw AssertionError("no termlib emulator for $workspace")
            hideIme()
            println(
                "EXTRA_KEYS_NAVIGATION_BEFORE_IME imeBottom=${currentImeBottom()} " +
                    "navigationBottom=${currentNavigationBottom()}",
            )
            val initialSize = awaitRemoteSize(emulator) { rows, _ -> rows > 0 }
            focusTerminal()
            awaitImeVisible()
            awaitExtraKey("ESC")
            assertExtraKeysMeetIme()
            val reducedSize = awaitRemoteSize(emulator) { rows, _ -> rows < initialSize.first }
            captureDeviceScreenshot("shot-keyboard-insets.png")
            assertEquals(initialSize.second, reducedSize.second)
        } finally {
            cleanupAfterTest(fixture, workspace, emptyList())
        }
    }

    @Test
    fun terminalPageGesturesReachRemoteApplication() {
        val workspace = "android-emulator-page-${System.currentTimeMillis()}"
        var fixture: FixtureTransport? = null
        try {
            val current = runBlocking {
                val created = newFixtureTransport(config)
                fixture = created
                createShellWorkspace(created, workspace)
                created
            }
            runBlocking { readWorkspace(current, workspace, 1) }

            driveConnect(config.hostKey)
            awaitState { it.page == DenPage.WORKSPACES && !it.busy }
            clearKeyFormState()
            viewModel.takeover(workspace)
            awaitState { it.page == DenPage.ATTACHED && !it.busy }

            hideIme()
            startRemoteKeyReporter()
            composeRule.onRoot().performTouchInput {
                swipe(
                    Offset(center.x * 0.3f, center.y * 0.25f),
                    Offset(center.x * 0.3f, center.y * 1.75f),
                    1000,
                )
            }
            captureScreenshot("shot-page-up-gesture.png")
            awaitState(15_000) { it.outputText.contains("1b5b357e") }
            captureScreenshot("shot-page-up.png")

            startRemoteKeyReporter()
            composeRule.onRoot().performTouchInput {
                swipe(
                    Offset(center.x * 0.3f, center.y * 1.75f),
                    Offset(center.x * 0.3f, center.y * 0.25f),
                    1000,
                )
            }
            captureScreenshot("shot-page-down-gesture.png")
            awaitState(15_000) { it.outputText.contains("1b5b367e") }
            captureScreenshot("shot-page-down.png")
        } finally {
            cleanupAfterTest(fixture, workspace, emptyList())
        }
    }

    @Test
    fun terminalMouseWheelGesturesReachRemoteApplication() {
        val workspace = "android-emulator-wheel-${System.currentTimeMillis()}"
        var fixture: FixtureTransport? = null
        try {
            val current = runBlocking {
                val created = newFixtureTransport(config)
                fixture = created
                createShellWorkspace(created, workspace)
                created
            }
            runBlocking { readWorkspace(current, workspace, 1) }

            driveConnect(config.hostKey)
            awaitState { it.page == DenPage.WORKSPACES && !it.busy }
            clearKeyFormState()
            viewModel.takeover(workspace)
            awaitState { it.page == DenPage.ATTACHED && !it.busy }

            hideIme()
            startRemoteMouseReporter()
            awaitState(15_000) { it.mouseWheel }
            composeRule.onRoot().performTouchInput {
                swipe(
                    Offset(center.x, center.y * 0.35f),
                    Offset(center.x, center.y * 0.75f),
                    1000,
                )
            }
            awaitState(15_000) { it.outputText.contains("1b5b3c3634") }
            captureScreenshot("shot-mouse-wheel-up.png")

            startRemoteMouseReporter()
            awaitState(15_000) { it.mouseWheel }
            composeRule.onRoot().performTouchInput {
                swipe(
                    Offset(center.x, center.y * 0.75f),
                    Offset(center.x, center.y * 0.35f),
                    1000,
                )
            }
            awaitState(15_000) { it.outputText.contains("1b5b3c3635") }
            captureScreenshot("shot-mouse-wheel-down.png")
        } finally {
            cleanupAfterTest(fixture, workspace, emptyList())
        }
    }

    @Test
    fun terminalMouseClickGesturesReachRemoteApplication() {
        val workspace = "android-emulator-click-${System.currentTimeMillis()}"
        var fixture: FixtureTransport? = null
        try {
            val current = runBlocking {
                val created = newFixtureTransport(config)
                fixture = created
                createShellWorkspace(created, workspace)
                created
            }
            runBlocking { readWorkspace(current, workspace, 1) }
            driveConnect(config.hostKey)
            awaitState { it.page == DenPage.WORKSPACES && !it.busy }
            clearKeyFormState()
            viewModel.takeover(workspace)
            awaitState { it.page == DenPage.ATTACHED && !it.busy }
            hideIme()
            startRemoteMouseReporter()
            awaitState(15_000) { it.mouseWheel }

            val terminal = composeRule.onNodeWithTag("terminal-view")
            val bounds = terminal.fetchSemanticsNode().boundsInRoot
            val localX = bounds.width * 0.25f
            val localY = bounds.height * 0.50f
            val x = bounds.left + localX
            val y = bounds.top + localY
            val session = viewModel.state.value.selectedTab
                ?: throw AssertionError("no selected terminal")
            val dimensions = viewModel.terminalFor(session)?.dimensions
                ?: throw AssertionError("no terminal dimensions")
            val column = ((x - bounds.left) * dimensions.columns / bounds.width)
                .toInt()
                .coerceIn(0, dimensions.columns - 1) + 1
            val row = ((y - bounds.top) * dimensions.rows / bounds.height)
                .toInt()
                .coerceIn(0, dimensions.rows - 1) + 1
            val expected = sgrMouseClickReport(column, row)
                .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }

            terminal.performTouchInput { click(Offset(localX, localY)) }

            val reported = Regex("(?<![0-9a-f])${Regex.escape(expected)}(?![0-9a-f])")
            awaitState(15_000) { state -> reported.containsMatchIn(state.outputText) }

            startRemoteMouseReporter()
            awaitState(15_000) { it.mouseWheel }
            terminal.performTouchInput {
                down(Offset(localX, localY))
                advanceEventTime(700)
                up()
            }
            // long press selects text now, so no second mouse report may arrive
            awaitState(15_000) { viewModel.selectionActive() }
            assertEquals(1, reported.findAll(viewModel.state.value.outputText).count())
            captureScreenshot("shot-mouse-click.png")
        } finally {
            cleanupAfterTest(fixture, workspace, emptyList())
        }
    }

    @Test
    fun vibeTouchClickOpensModePicker() {
        val workspace = "android-emulator-vibe-${System.currentTimeMillis()}"
        val vibeSession = "$workspace:vibe"
        val tabs = listOf("vibe")
        var fixture: FixtureTransport? = null
        var workDir: String? = null
        var vibeHome: String? = null
        try {
            val current = runBlocking {
                val created = newFixtureTransport(config)
                fixture = created
                val home = created.exec(
                    ShellQuote.command(listOf("sh", "-c", "printf '%s' \"${'$'}HOME\"")),
                ).requireSuccess().stdout
                val directory = "$home/$workspace"
                val homeDir = "${config.runtimeDir}/$workspace-vibe-home"
                workDir = directory
                vibeHome = homeDir
                created.exec(
                    ShellQuote.command(listOf("mkdir", "-p", directory, homeDir)),
                ).requireSuccess()
                created.exec(
                    ShellQuote.command(listOf("sh", "-c", "command -v vibe >/dev/null 2>&1")),
                ).requireSuccess()
                writeRemoteFile(
                    created,
                    "$homeDir/config.toml",
                    """
                    enable_connectors = false
                    enable_update_checks = false
                    enable_pr_monitoring = false
                    enable_telemetry = false
                    """.trimIndent(),
                )
                created.exec(ShellQuote.command(listOf("zmx", "kill", workspace, vibeSession, "--force")))
                createShellWorkspace(created, workspace)
                startRemoteCommand(
                    created,
                    vibeSession,
                    directory,
                    listOf(
                        "env",
                        "VIBE_HOME=$homeDir",
                        "MISTRAL_API_KEY=dummy-test-key",
                        "VIBE_CLI_OIDC_ENABLED=0",
                        "VIBE_ENABLE_MOUSE_CAPTURE=true",
                        "vibe",
                        "--trust",
                        "--workdir",
                        directory,
                    ),
                )
                created.exec(
                    ShellQuote.command(
                        listOf(
                            "zmx",
                            "set",
                            vibeSession,
                            "kind=tab",
                            "workspace=$workspace",
                            "tab=vibe",
                        ),
                    ),
                ).requireSuccess()
                created
            }
            runBlocking { readWorkspace(current, workspace, 2) }
            driveConnect(config.hostKey)
            awaitState { it.page == DenPage.WORKSPACES && !it.busy }
            clearKeyFormState()
            viewModel.takeover(workspace)
            awaitState { it.page == DenPage.ATTACHED && !it.busy && it.tabs.size == 2 }
            clickTab("vibe")
            awaitState { it.selectedTab == vibeSession && !it.busy }
            runBlocking { awaitRemoteScreen(current, vibeSession, "accept edits", 60_000) }
            awaitState(30_000) { it.mouseWheel }
            composeRule.waitForIdle()
            Thread.sleep(250)
            composeRule.waitForIdle()
            val screen = runBlocking { remoteScreen(current, vibeSession) }
            val lines = screen.lines()
            val rowIndex = lines.indexOfFirst { it.contains("accept edits") }
            check(rowIndex >= 0) { "Vibe mode label is not visible" }
            val column = lines[rowIndex].indexOf("accept edits") + "accept edits".length / 2 + 1
            println("Vibe click cell=$column,${rowIndex + 1}")
            captureScreenshot("shot-vibe-before-click.png")

            clickTerminalCell(column, rowIndex + 1)

            runBlocking {
                awaitRemoteScreen(current, vibeSession, "Select Mode", 15_000)
                awaitRemoteScreen(current, vibeSession, "auto approve", 15_000)
            }
            captureScreenshot("shot-vibe-touch-mode-picker.png")
        } finally {
            cleanupAfterTest(
                fixture,
                workspace,
                tabs,
                remotePaths = listOfNotNull(workDir, vibeHome),
            )
        }
    }

    @Test
    fun terminalLongPressSelectionStillCopiesWithoutMouseMode() {
        val workspace = "android-emulator-long-press-${System.currentTimeMillis()}"
        var fixture: FixtureTransport? = null
        val clipboard = InstrumentationRegistry.getInstrumentation().targetContext
            .getSystemService(ClipboardManager::class.java)
        try {
            clipboard.setPrimaryClip(ClipData.newPlainText("test", ""))
            val current = runBlocking {
                val created = newFixtureTransport(config)
                fixture = created
                createShellWorkspace(created, workspace)
                created
            }
            runBlocking { readWorkspace(current, workspace, 1) }
            driveConnect(config.hostKey)
            awaitState { it.page == DenPage.WORKSPACES && !it.busy }
            clearKeyFormState()
            viewModel.takeover(workspace)
            awaitState { it.page == DenPage.ATTACHED && !it.busy }
            hideIme()
            assertFalse(viewModel.state.value.mouseWheel)
            val emulator = viewModel.terminalFor(workspace)
                ?: throw AssertionError("no termlib emulator")
            typeText(
                emulator,
                "echo LONGPRESS_OK; for i in \$(seq 1 100); do echo LONGPRESS_\$i; done",
            )
            emulator.dispatchKey(0, KEY_ENTER)
            awaitState(15_000) {
                it.outputText.contains("LONGPRESS_OK") && it.outputText.contains("LONGPRESS_100")
            }
            val terminal = composeRule.onNodeWithTag("terminal-view")
            val bounds = terminal.fetchSemanticsNode().boundsInRoot

            terminal.performTouchInput {
                longClick(Offset(bounds.width * 0.10f, bounds.height * 0.10f))
            }

            composeRule.waitUntil(10_000) {
                composeRule.onAllNodesWithText("Copy", useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            composeRule.onNodeWithText("Copy").performClick()
            composeRule.waitUntil(10_000) {
                !clipboard.primaryClip?.getItemAt(0)?.coerceToText(
                    InstrumentationRegistry.getInstrumentation().targetContext,
                )?.toString().isNullOrEmpty()
            }
            val copied = clipboard.primaryClip?.getItemAt(0)?.coerceToText(
                InstrumentationRegistry.getInstrumentation().targetContext,
            )?.toString()
            assertFalse(copied.isNullOrEmpty())
            captureScreenshot("shot-long-press-copy.png")
        } finally {
            cleanupAfterTest(fixture, workspace, emptyList())
        }
    }

    @Test
    fun terminalCenterSwipeKeepsLocalScrollbackWithoutMouseMode() {
        val workspace = "android-emulator-local-scroll-${System.currentTimeMillis()}"
        var fixture: FixtureTransport? = null
        try {
            val current = runBlocking {
                val created = newFixtureTransport(config)
                fixture = created
                createShellWorkspace(created, workspace)
                created
            }
            runBlocking { readWorkspace(current, workspace, 1) }

            driveConnect(config.hostKey)
            awaitState { it.page == DenPage.WORKSPACES && !it.busy }
            clearKeyFormState()
            viewModel.takeover(workspace)
            awaitState { it.page == DenPage.ATTACHED && !it.busy }

            hideIme()
            val emulator = viewModel.terminalFor(workspace)
                ?: throw AssertionError("no termlib emulator for $workspace")
            typeText(
                emulator,
                "for i in \$(seq 1 100); do if [ \$((i % 2)) -eq 0 ]; then " +
                    "echo \"EVEN-\$i-0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ\"; " +
                    "else echo \"ODD-\$i-abcdefghijklmnopqrstuvwxyz\"; fi; done",
            )
            emulator.dispatchKey(0, KEY_ENTER)
            awaitState { it.outputText.contains("EVEN-100") }
            assertFalse(viewModel.state.value.mouseWheel)
            val releaseFile = "/tmp/$workspace-key-reporter-release"
            startRemoteKeyReporter(releaseFile)
            composeRule.waitForIdle()
            val initial = composeRule.onRoot().captureToImage().asAndroidBitmap()
            Thread.sleep(120)
            val before = composeRule.onRoot().captureToImage().asAndroidBitmap()
            assertTrue(bitmapDifference(initial, before, top = 72, bottom = 240) < 200)
            captureScreenshot("shot-local-scrollback-before.png")

            composeRule.onRoot().performTouchInput {
                swipe(
                    Offset(center.x, center.y * 0.25f),
                    Offset(center.x, center.y * 1.75f),
                    1000,
                )
            }
            composeRule.waitForIdle()
            val after = composeRule.onRoot().captureToImage().asAndroidBitmap()
            val difference = bitmapDifference(before, after, top = 72, bottom = 240)
            captureScreenshot("shot-local-scrollback-after.png")
            assertTrue("local scroll bitmap difference=$difference", difference > 500)
            captureScreenshot("shot-local-scrollback.png")
            runBlocking {
                current.exec(ShellQuote.command(listOf("touch", releaseFile))).requireSuccess()
            }
            awaitState { it.outputText.contains("NO_INPUT") }
            runBlocking {
                current.exec(ShellQuote.command(listOf("rm", "-f", releaseFile))).requireSuccess()
            }

            composeRule.onRoot().performTouchInput {
                swipe(
                    Offset(center.x, center.y * 1.75f),
                    Offset(center.x, center.y * 0.25f),
                    1000,
                )
            }
            typeText(emulator, "echo LOCAL_OK")
            emulator.dispatchKey(0, KEY_ENTER)
            awaitState(15_000) { it.outputText.contains("\rLOCAL_OK\r\n") }
        } finally {
            cleanupAfterTest(fixture, workspace, emptyList())
        }
    }

    @Test
    fun menuWorkspacesKeepsSessionAndRefreshListsNewWorkspace() {
        val suffix = System.currentTimeMillis()
        val workspace = "android-emulator-back-$suffix"
        val refreshWorkspace = "android-emulator-refresh-$suffix"
        val tabs = listOf("editor")
        var fixture: FixtureTransport? = null
        try {
            val current = runBlocking {
                val created = newFixtureTransport(config)
                fixture = created
                createWorkspace(created, workspace, tabs)
                created
            }
            val before = runBlocking { readWorkspace(current, workspace, tabs.size + 1) }

            driveConnect(config.hostKey)
            awaitState { it.page == DenPage.WORKSPACES && !it.busy }
            clearKeyFormState()
            viewModel.takeover(workspace)
            awaitState { it.page == DenPage.ATTACHED && !it.busy }

            composeRule.onNodeWithContentDescription("Workspace actions").performClick()
            composeRule.onNodeWithText("Workspaces").performClick()
            val listed = awaitState { it.page == DenPage.WORKSPACES && !it.busy }
            assertNull(listed.listError)
            assertTrue(listed.workspaces.none { row -> row.name == refreshWorkspace })
            assertEquals(
                before.legs,
                runBlocking { readWorkspace(current, workspace, tabs.size + 1) }.legs,
            )

            runBlocking {
                createWorkspace(current, refreshWorkspace, emptyList())
                readWorkspace(current, refreshWorkspace, 1)
            }
            composeRule.onNodeWithText("Refresh", useUnmergedTree = true).performClick()
            val refreshed = awaitState {
                !it.busy && it.workspaces.any { row -> row.name == refreshWorkspace }
            }
            assertNull(refreshed.listError)
            assertVisibleText(refreshWorkspace)
            assertEquals(
                before.legs,
                runBlocking { readWorkspace(current, workspace, tabs.size + 1) }.legs,
            )
            val names = runBlocking { readZmxNames(current) }
            assertTrue(names.contains(workspace))
            assertTrue(names.contains(refreshWorkspace))
        } finally {
            cleanupAfterTest(fixture, workspace, tabs, refreshWorkspace)
        }
    }

    @Test
    fun tabOverviewSelectsTabDismissesAndRoutesInput() {
        val workspace = "android-emulator-overview-${System.currentTimeMillis()}"
        val tabs = listOf("editor")
        val editorSession = "$workspace:editor"
        var fixture: FixtureTransport? = null
        try {
            val current = runBlocking {
                val created = newFixtureTransport(config)
                fixture = created
                createShellTabs(created, workspace, tabs)
                created
            }
            runBlocking { readWorkspace(current, workspace, tabs.size + 1) }

            driveConnect(config.hostKey)
            awaitState { it.page == DenPage.WORKSPACES && !it.busy }
            clearKeyFormState()
            viewModel.takeover(workspace)
            val attached = awaitState { it.page == DenPage.ATTACHED && !it.busy }
            val editorTitle = attached.tabs.single { it.session == editorSession }.title
            val rootTitle = attached.tabs.single { it.session == workspace }.title
            clickTab(rootTitle)
            awaitState { it.selectedTab == workspace && !it.busy }

            composeRule.onNodeWithContentDescription("Tab overview").performClick()
            composeRule.onNodeWithText("Tabs").assertIsDisplayed()
            composeRule.onNodeWithContentDescription("Selected").assertIsDisplayed()

            composeRule.onNodeWithContentDescription("Open tab $editorTitle").performClick()
            awaitState { it.selectedTab == editorSession && !it.busy }
            composeRule.waitUntil(10_000) {
                composeRule.onAllNodesWithText("Tabs", useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .isEmpty()
            }
            val emulator = viewModel.terminalFor(editorSession)
                ?: throw AssertionError("no termlib emulator for $editorSession")
            typeText(emulator, "printf 'OVERVIEW_%s\\n' OK")
            emulator.dispatchKey(0, KEY_ENTER)
            awaitState(30_000) { it.outputText.contains("OVERVIEW_OK") }
            captureScreenshot("shot-tab-overview-selected.png")

            composeRule.onNodeWithContentDescription("Tab overview").performClick()
            composeRule.onNodeWithText("Tabs").assertIsDisplayed()
            awaitImeHidden()
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            composeRule.waitUntil(10_000) {
                composeRule.onAllNodesWithText("Tabs", useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .isEmpty()
            }
            assertEquals(editorSession, viewModel.state.value.selectedTab)

            composeRule.onNodeWithContentDescription("Tab overview").performClick()
            composeRule.onNodeWithText("Tabs").assertIsDisplayed()
            captureDeviceScreenshot("shot-tab-overview-device.png")
        } finally {
            cleanupAfterTest(fixture, workspace, tabs)
        }
    }

    @Test
    fun terminalInputFollowsSelectedTabThroughAndroidIme() {
        val workspace = "android-emulator-ime-${System.currentTimeMillis()}"
        val tabs = listOf("editor")
        var fixture: FixtureTransport? = null
        try {
            val current = runBlocking {
                val created = newFixtureTransport(config)
                fixture = created
                createShellTabs(created, workspace, tabs)
                created
            }
            runBlocking { readWorkspace(current, workspace, tabs.size + 1) }

            driveConnect(config.hostKey)
            awaitState { it.page == DenPage.WORKSPACES && !it.busy }
            clearKeyFormState()
            viewModel.takeover(workspace)
            val attached = awaitState { it.page == DenPage.ATTACHED && !it.busy }
            assertEquals(
                setOf(workspace, "$workspace:editor"),
                attached.tabs.map { tab -> tab.session }.toSet(),
            )

            val editorSession = "$workspace:editor"
            val rootTitle = attached.tabs.single { tab -> tab.session == workspace }.title
            clickTab(rootTitle)
            awaitState { it.selectedTab == workspace && !it.busy }
            focusTerminal()
            Log.i(IME_LOG_TAG, "ROOT_FOCUSED")
            awaitState(60_000) { it.outputText.split("rootimeok").size >= 3 }

            val tabTitle = attached.tabs.single { tab -> tab.session == editorSession }.title
            clickTab(tabTitle)
            awaitState { it.selectedTab == editorSession && !it.busy }
            focusTerminal()
            Log.i(IME_LOG_TAG, "TAB_FOCUSED")
            awaitState(60_000) { it.outputText.split("tabimeok").size >= 3 }

            val previousEmulator = viewModel.terminalFor(editorSession)
                ?: throw AssertionError("no termlib emulator for $editorSession")
            viewModel.reconnect()
            val restored = awaitState(90_000) {
                !it.busy && it.page == DenPage.ATTACHED && it.selectedTab == editorSession &&
                    viewModel.terminalFor(editorSession) !== previousEmulator
            }
            assertNull(restored.errorText)
            assertNull(restored.connectError)
            focusTerminal()
            Log.i(IME_LOG_TAG, "RECONNECT_FOCUSED")
            awaitState(60_000) { it.outputText.split("reconnectok").size >= 3 }
        } finally {
            cleanupAfterTest(fixture, workspace, tabs)
        }
    }

    private fun awaitExtraKey(label: String) {
        val deadline = System.currentTimeMillis() + 15_000
        while (composeRule.onAllNodesWithText(label, useUnmergedTree = true)
                .fetchSemanticsNodes().isEmpty()
        ) {
            if (System.currentTimeMillis() >= deadline) {
                captureScreenshot("shot-extra-key-missing.png")
                throw AssertionError("extra key did not compose: $label imeBottom=${currentImeBottom()}")
            }
            Thread.sleep(50)
            composeRule.waitForIdle()
        }
    }

    private fun clickExtraKey(label: String) {
        awaitExtraKey(label)
        composeRule.onNodeWithText(label, useUnmergedTree = true)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
    }

    private fun currentImeBottom(): Int {
        val insets = ViewCompat.getRootWindowInsets(composeRule.activity.window.decorView)
        return insets?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0
    }

    private fun currentNavigationBottom(): Int {
        val insets = ViewCompat.getRootWindowInsets(composeRule.activity.window.decorView)
        return insets?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0
    }

    private fun awaitImeVisible() {
        val deadline = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < deadline) {
            composeRule.waitForIdle()
            if (currentImeBottom() > 0) {
                return
            }
            Thread.sleep(100)
        }
        captureScreenshot("shot-ime-not-visible.png")
        throw AssertionError("IME did not open")
    }

    private fun awaitImeHidden() {
        val deadline = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < deadline) {
            composeRule.waitForIdle()
            if (currentImeBottom() == 0) {
                Thread.sleep(250)
                composeRule.waitForIdle()
                if (currentImeBottom() == 0) {
                    return
                }
            }
            Thread.sleep(100)
        }
        throw AssertionError("IME did not close")
    }

    private fun hideIme() {
        awaitImeVisible()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        awaitImeHidden()
    }

    private fun assertExtraKeysMeetIme() {
        awaitImeVisible()
        val deadline = System.currentTimeMillis() + 15_000
        val density = composeRule.activity.resources.displayMetrics.density
        var stableBottomInset = -1
        var stableSamples = 0
        var details = "IME bounds unavailable"
        while (System.currentTimeMillis() < deadline) {
            composeRule.waitForIdle()
            val imeBottom = currentImeBottom()
            val navigationBottom = currentNavigationBottom()
            val bottomInset = maxOf(imeBottom, navigationBottom)
            val rootBounds = composeRule.onRoot().getUnclippedBoundsInRoot()
            val visibleBottom = rootBounds.bottom.value * density - bottomInset
            val rowBounds = composeRule.onNodeWithTag(EXTRA_KEYS_ROW_TAG).getUnclippedBoundsInRoot()
            val escapeBounds = composeRule.onNodeWithTag("extra-key-ESC")
                .getUnclippedBoundsInRoot()
            val rowBottom = rowBounds.bottom.value * density
            val bottomGap = visibleBottom - rowBottom
            val keyBottomGap = rowBottom - escapeBounds.bottom.value * density
            val keyTopGap = escapeBounds.top.value * density - rowBounds.top.value * density
            details = "row=$rowBounds ESC=$escapeBounds visibleBottom=$visibleBottom " +
                "imeBottom=$imeBottom navigationBottom=$navigationBottom bottomGap=$bottomGap " +
                "keyBottomGap=$keyBottomGap keyTopGap=$keyTopGap density=$density"
            val aligned = imeBottom > 0 &&
                bottomGap >= -density && bottomGap <= 2 * density &&
                abs(keyBottomGap) <= density && abs(keyTopGap) <= density
            if (aligned) {
                if (bottomInset == stableBottomInset) {
                    stableSamples += 1
                } else {
                    stableBottomInset = bottomInset
                    stableSamples = 1
                }
                if (stableSamples >= 3) {
                    println("EXTRA_KEYS_GEOMETRY $details")
                    return
                }
            } else {
                stableBottomInset = bottomInset
                stableSamples = 0
            }
            Thread.sleep(100)
        }
        throw AssertionError(details)
    }

    private fun awaitRemoteSize(
        emulator: TerminalEmulator,
        predicate: (Int, Int) -> Boolean,
    ): Pair<Int, Int> {
        val deadline = System.currentTimeMillis() + 30_000
        var latest: Pair<Int, Int>? = null
        var previous: Pair<Int, Int>? = null
        var query = 0L
        while (System.currentTimeMillis() < deadline) {
            val token = "${System.currentTimeMillis()}_${query++}"
            typeText(emulator, "printf 'DEN_SIZE_${token}_'; stty size")
            emulator.dispatchKey(0, KEY_ENTER)
            val responseDeadline = (System.currentTimeMillis() + 2_000).coerceAtMost(deadline)
            var reported: Pair<Int, Int>? = null
            while (System.currentTimeMillis() < responseDeadline && reported == null) {
                val match = Regex("DEN_SIZE_${token}_([0-9]+) ([0-9]+)")
                    .find(viewModel.state.value.outputText)
                if (match != null) {
                    reported = match.groupValues[1].toInt() to match.groupValues[2].toInt()
                } else {
                    Thread.sleep(50)
                }
            }
            latest = reported
            val dimensions = emulator.dimensions
            val local = dimensions.rows to dimensions.columns
            if (reported != null && reported == local) {
                if (reported == previous && predicate(reported.first, reported.second)) {
                    return reported
                }
                previous = reported
            } else {
                previous = null
            }
        }
        throw AssertionError("remote size did not satisfy predicate: latest=$latest previous=$previous")
    }

    private fun startRemoteKeyReporter(releaseFile: String? = null) {
        val session = viewModel.state.value.selectedTab
            ?: throw AssertionError("no selected terminal")
        val emulator = viewModel.terminalFor(session)
            ?: throw AssertionError("no termlib emulator for $session")
        val releaseGate = if (releaseFile == null) {
            ""
        } else {
            "while not os.path.exists('$releaseFile'):\n time.sleep(0.05)\n"
        }
        val script = "import os,tty,select,time\n" +
            "settings=tty.tcgetattr(0)\n" +
            "tty.setraw(0)\n" +
            "data=b''\n" +
            "while True:\n" +
            " ready,_,_=select.select([0],[],[],1)\n" +
            " if not ready: break\n" +
            " data+=os.read(0,1024)\n" +
            "tty.tcsetattr(0,tty.TCSAFLUSH,settings)\n" +
            releaseGate +
            "print(data.hex() or \"NO_INPUT\")\n"
        val encoded = Base64.encodeToString(script.toByteArray(), Base64.NO_WRAP)
        typeText(emulator, "python3 -c \"$(echo $encoded | base64 -d)\"")
        emulator.dispatchKey(0, KEY_ENTER)
        Thread.sleep(750)
    }

    private fun startRemoteMouseReporter() {
        val session = viewModel.state.value.selectedTab
            ?: throw AssertionError("no selected terminal")
        val emulator = viewModel.terminalFor(session)
            ?: throw AssertionError("no termlib emulator for $session")
        val script = "import os,tty,select\n" +
            "settings=tty.tcgetattr(0)\n" +
            "tty.setraw(0)\n" +
            "os.write(1,b'\\x1b[?1002h\\x1b[?1006h')\n" +
            "data=b''\n" +
            "while True:\n" +
            " ready,_,_=select.select([0],[],[],1)\n" +
            " if not ready: break\n" +
            " data+=os.read(0,1024)\n" +
            "tty.tcsetattr(0,tty.TCSAFLUSH,settings)\n" +
            "os.write(1,b'\\x1b[?1006l\\x1b[?1002l')\n" +
            "print(data.hex())\n"
        val encoded = Base64.encodeToString(script.toByteArray(), Base64.NO_WRAP)
        typeText(emulator, "python3 -c \"$(echo $encoded | base64 -d)\"")
        emulator.dispatchKey(0, KEY_ENTER)
        Thread.sleep(750)
    }

    private fun bitmapDifference(
        first: Bitmap,
        second: Bitmap,
        top: Int = 0,
        bottom: Int = first.height,
    ): Int {
        if (first.width != second.width || first.height != second.height) {
            throw AssertionError("screenshot dimensions changed")
        }
        var differences = 0
        for (y in top until minOf(bottom, first.height) step 2) {
            for (x in 0 until first.width step 2) {
                if (first.getPixel(x, y) != second.getPixel(x, y)) {
                    differences += 1
                }
            }
        }
        return differences
    }

    private fun clickTab(title: String) {
        val deadline = System.currentTimeMillis() + 10_000
        while (composeRule.onAllNodesWithText(title, useUnmergedTree = true)
                .fetchSemanticsNodes().isEmpty()
        ) {
            if (System.currentTimeMillis() >= deadline) {
                throw AssertionError("tab title did not compose: $title")
            }
            Thread.sleep(50)
            composeRule.waitForIdle()
        }
        val tab = composeRule.onNodeWithText(title)
        try {
            tab.performScrollTo()
        } catch (error: AssertionError) {
            if (!error.message.orEmpty().contains("no parent layout with a Scroll SemanticsAction")) {
                throw error
            }
        }
        tab.performClick()
        composeRule.waitForIdle()
    }

    private fun shellCommand(command: String) {
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand(command)
            .close()
    }

    private fun keyEvent(name: String) {
        shellCommand("input keyevent $name")
    }

    private fun globalAction(action: Int) {
        val performed = InstrumentationRegistry.getInstrumentation().uiAutomation
            .performGlobalAction(action)
        assertTrue("global action $action was not performed", performed)
    }

    private fun awaitActivityBackgrounded() {
        val deadline = System.currentTimeMillis() + 15_000
        while (composeRule.activityRule.scenario.state == Lifecycle.State.RESUMED) {
            if (System.currentTimeMillis() >= deadline) {
                throw AssertionError("activity did not leave the resumed state")
            }
            Thread.sleep(50)
        }
    }

    private fun awaitActivityState(expected: Lifecycle.State) {
        val deadline = System.currentTimeMillis() + 15_000
        while (composeRule.activityRule.scenario.state != expected) {
            if (System.currentTimeMillis() >= deadline) {
                throw AssertionError(
                    "activity state ${composeRule.activityRule.scenario.state} did not become $expected",
                )
            }
            Thread.sleep(50)
        }
    }

    private suspend fun killRouteBridges(transport: FixtureTransport) {
        val pattern = "[d]en route-bridge ${config.runtimeDir}/den-client-"
        transport.exec(ShellQuote.command(listOf("pkill", "-f", pattern))).requireSuccess()
    }

    private fun verifyAutomaticResume(
        editorSession: String,
        previousEmulator: TerminalEmulator,
        marker: String,
    ) {
        val restored = awaitState(90_000) {
            it.page == DenPage.ATTACHED && !it.busy && it.selectedTab == editorSession &&
                viewModel.terminalFor(editorSession) !== previousEmulator
        }
        assertNull(restored.errorText)
        assertNull(restored.connectError)
        val emulator = viewModel.terminalFor(editorSession)
            ?: throw AssertionError("no resumed termlib emulator for $editorSession")
        typeText(emulator, "printf '${marker}_%s\\n' OK")
        emulator.dispatchKey(0, KEY_ENTER)
        awaitState(30_000) { it.outputText.contains("${marker}_OK") }
    }

    private fun focusTerminal() {
        composeRule.waitForIdle()
        composeRule.onRoot().performTouchInput {
            click(Offset(center.x, center.y))
        }
        composeRule.waitForIdle()
        Thread.sleep(500)
    }

    private fun typeText(emulator: TerminalEmulator, text: String) {
        for (character in text) {
            emulator.dispatchCharacter(0, character.code)
        }
    }

    private fun driveConnect(hostKey: String) {
        val target = viewModel
        target.onHostChange(config.host)
        target.onPortChange(config.port.toString())
        target.onUsernameChange(config.username)
        target.onPrivateKeyChange(config.privateKey)
        target.onHostKeyChange(hostKey)
        target.onPassphraseChange(config.passphrase)
        target.connect()
    }

    private fun clearKeyFormState() {
        viewModel.onPrivateKeyChange("")
        viewModel.onPassphraseChange("")
    }

    // Never log full state or the form: form.privateKey holds the secret until cleared and raw am instrument output is kept as evidence.
    private fun awaitState(timeoutMs: Long = 60_000, predicate: (DenUiState) -> Boolean): DenUiState {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val state = viewModel.state.value
            if (predicate(state)) {
                Thread.sleep(50)
                val settled = viewModel.state.value
                if (predicate(settled)) {
                    return settled
                }
            }
            if (System.currentTimeMillis() >= deadline) {
                throw AssertionError(
                    "timed out after ${timeoutMs}ms: page=${state.page} busy=${state.busy} " +
                        "connectError=${state.connectError} listError=${state.listError} " +
                        "errorText=${state.errorText}",
                )
            }
            Thread.sleep(50)
        }
    }

    private fun assertVisibleText(text: String) {
        composeRule.waitForIdle()
        val node = composeRule.onNodeWithText(text, useUnmergedTree = true)
        try {
            node.performScrollTo()
        } catch (error: AssertionError) {
            if (!error.message.orEmpty().contains("no parent layout with a Scroll SemanticsAction")) {
                throw error
            }
        }
        node.assertIsDisplayed()
    }

    private fun rootBackgroundLuminance(): Double {
        composeRule.waitForIdle()
        val image = composeRule.onRoot().captureToImage().asAndroidBitmap()
        val pixel = image.getPixel(2, image.height / 2)
        val red = (pixel ushr 16) and 0xff
        val green = (pixel ushr 8) and 0xff
        val blue = pixel and 0xff
        return (0.2126 * red + 0.7152 * green + 0.0722 * blue) / 255.0
    }

    private fun rootCenterRightPixel(): Int {
        composeRule.waitForIdle()
        val image = composeRule.onRoot().captureToImage().asAndroidBitmap()
        return image.getPixel(image.width - 3, image.height / 2)
    }

    private fun captureScreenshot(name: String) {
        composeRule.waitForIdle()
        saveScreenshot(composeRule.onRoot().captureToImage().asAndroidBitmap(), name)
    }

    private fun captureDeviceScreenshot(name: String) {
        composeRule.waitForIdle()
        saveScreenshot(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot(), name)
    }

    private fun saveScreenshot(image: Bitmap, name: String) {
        val directory = File(externalFilesDir(), EVIDENCE_DIR_NAME)
        if (!directory.isDirectory && !directory.mkdirs()) {
            throw IllegalStateException("cannot create evidence dir: ${directory.absolutePath}")
        }
        File(directory, name).outputStream().use { output ->
            if (!image.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                throw IllegalStateException("cannot encode screenshot: $name")
            }
        }
    }

    private suspend fun writeRemoteFile(
        transport: FixtureTransport,
        path: String,
        content: String,
    ) {
        val command = "cat > ${ShellQuote.quote(path)}"
        transport.exec(
            ShellQuote.command(listOf("sh", "-c", command)),
            content.encodeToByteArray(),
        ).requireSuccess()
    }

    private suspend fun startRemoteCommand(
        transport: FixtureTransport,
        session: String,
        cwd: String,
        command: List<String>,
    ) {
        val script = "cd ${ShellQuote.quote(cwd)} && exec ${ShellQuote.command(command)}"
        transport.exec(
            ShellQuote.command(listOf("zmx", "run", session, "-d", "sh", "-c", script)),
        ).requireSuccess()
    }

    private suspend fun remoteScreen(transport: FixtureTransport, session: String): String {
        return transport.exec(
            ShellQuote.command(listOf("zmx", "history", session, "--screen")),
        ).requireSuccess().stdout
    }

    private suspend fun awaitRemoteScreen(
        transport: FixtureTransport,
        session: String,
        text: String,
        timeoutMs: Long = 30_000,
    ): String {
        val deadline = System.currentTimeMillis() + timeoutMs
        var lastScreen = ""
        while (true) {
            val result = transport.exec(
                ShellQuote.command(listOf("zmx", "history", session, "--screen")),
            )
            if (result.exitCode == 0) {
                lastScreen = result.stdout
                if (lastScreen.contains(text)) {
                    return lastScreen
                }
            }
            if (System.currentTimeMillis() >= deadline) {
                throw AssertionError(
                    "timed out after ${timeoutMs}ms waiting for $text in $session: $lastScreen",
                )
            }
            delay(100)
        }
    }

    private fun clickTerminalCell(column: Int, row: Int) {
        val session = viewModel.state.value.selectedTab
            ?: throw AssertionError("no selected terminal")
        val dimensions = viewModel.terminalFor(session)?.dimensions
            ?: throw AssertionError("no terminal dimensions")
        require(column in 1..dimensions.columns && row in 1..dimensions.rows) {
            "cell $column,$row is outside ${dimensions.columns}x${dimensions.rows}"
        }
        val terminal = composeRule.onNodeWithTag("terminal-view")
        val bounds = terminal.fetchSemanticsNode().boundsInRoot
        val x = (column - 0.5f) * bounds.width / dimensions.columns
        val y = (row - 0.5f) * bounds.height / dimensions.rows
        terminal.performTouchInput { click(Offset(x, y)) }
    }

    private fun cleanupAfterTest(
        fixture: FixtureTransport?,
        workspace: String,
        tabs: List<String>,
        additionalWorkspace: String? = null,
        remotePaths: List<String> = emptyList(),
    ) {
        try {
            viewModel.detach()
            awaitState(15_000) { it.page == DenPage.CONNECT }
        } catch (_: Throwable) {
        }
        runBlocking {
            if (fixture != null) {
                try {
                    cleanupWorkspace(fixture, workspace, tabs)
                } catch (_: Throwable) {
                }
                if (additionalWorkspace != null) {
                    try {
                        cleanupWorkspace(fixture, additionalWorkspace, emptyList())
                    } catch (_: Throwable) {
                    }
                }
                if (remotePaths.isNotEmpty()) {
                    try {
                        fixture.exec(ShellQuote.command(listOf("chmod", "-R", "u+w") + remotePaths))
                        fixture.exec(ShellQuote.command(listOf("rm", "-r", "-f", "--") + remotePaths))
                    } catch (_: Throwable) {
                    }
                }
                try {
                    fixture.close()
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun externalFilesDir(): File {
        return InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null)
            ?: throw IllegalStateException("external files dir unavailable")
    }

    private suspend fun newFixtureTransport(config: EmuConfig): FixtureTransport {
        val delegate = CbsshWorkspaceTransport.connect(
            DenSshConfig(
                host = config.host,
                username = config.username,
                privateKeyData = config.privateKey,
                hostKey = OpenSshPublicKey.parse(config.hostKey),
                port = config.port,
                passphrase = config.passphrase.takeIf { it.isNotEmpty() },
            ),
        )
        return FixtureTransport(delegate, commandPrefix(config))
    }

    private fun commandPrefix(config: EmuConfig): String {
        return ShellQuote.command(
            listOf(
                "env",
                "PATH=${config.binDir}:/usr/local/bin:/usr/bin:/bin",
                "XDG_RUNTIME_DIR=${config.runtimeDir}",
                "ZMX_DIR=${config.runtimeDir}/zmx",
                "XDG_CONFIG_HOME=${config.runtimeDir}/config",
                "XDG_STATE_HOME=${config.runtimeDir}/state",
                "XDG_CACHE_HOME=${config.runtimeDir}/cache",
            ),
        ) + " "
    }

    private suspend fun createWorkspace(transport: FixtureTransport, workspace: String, tabs: List<String>) {
        val names = listOf(workspace) + tabs.map { tab -> "$workspace:$tab" }
        transport.exec(ShellQuote.command(listOf("zmx", "kill") + names + "--force"))
        for (name in names) {
            transport.exec(ShellQuote.command(listOf("zmx", "run", name, "-d", "sleep", "300")))
                .requireSuccess()
        }
        transport.exec(ShellQuote.command(listOf("zmx", "set", workspace, "kind=workspace")))
            .requireSuccess()
        for (tab in tabs) {
            transport.exec(
                ShellQuote.command(
                    listOf("zmx", "set", "$workspace:$tab", "kind=tab", "workspace=$workspace", "tab=$tab"),
                ),
            ).requireSuccess()
        }
    }

    private suspend fun createShellTabs(
        transport: FixtureTransport,
        workspace: String,
        tabs: List<String>,
    ) {
        val names = listOf(workspace) + tabs.map { tab -> "$workspace:$tab" }
        transport.exec(ShellQuote.command(listOf("zmx", "kill") + names + "--force"))
        transport.exec(ShellQuote.command(listOf("zmx", "run", workspace, "-d", "sh"))).requireSuccess()
        transport.exec(ShellQuote.command(listOf("zmx", "set", workspace, "kind=workspace"))).requireSuccess()
        for (tab in tabs) {
            val name = "$workspace:$tab"
            transport.exec(ShellQuote.command(listOf("zmx", "run", name, "-d", "sh"))).requireSuccess()
            transport.exec(
                ShellQuote.command(
                    listOf("zmx", "set", name, "kind=tab", "workspace=$workspace", "tab=$tab"),
                ),
            ).requireSuccess()
        }
    }

    private suspend fun createShellWorkspace(transport: FixtureTransport, workspace: String) {
        transport.exec(ShellQuote.command(listOf("zmx", "kill", workspace, "--force")))
        transport.exec(ShellQuote.command(listOf("zmx", "run", workspace, "-d", "sh"))).requireSuccess()
        transport.exec(ShellQuote.command(listOf("zmx", "set", workspace, "kind=workspace"))).requireSuccess()
    }

    private suspend fun cleanupWorkspace(transport: FixtureTransport, workspace: String, tabs: List<String>) {
        val names = listOf(workspace) + tabs.map { tab -> "$workspace:$tab" }
        transport.exec(ShellQuote.command(listOf("zmx", "kill") + names + "--force"))
    }

    private suspend fun awaitStatusTail(transport: FixtureTransport, session: String) {
        val row = Regex("name=${Regex.escape(session)}\\s+pid=\\d+\\s+clients=(\\d+)")
        withTimeout(15_000) {
            while (true) {
                val listing = transport.exec(ShellQuote.command(listOf("zmx", "list")))
                    .requireSuccess().stdout
                val clients = row.find(listing)?.groupValues?.get(1)?.toIntOrNull()
                if (clients != null && clients >= 1) {
                    return@withTimeout
                }
                delay(100)
            }
        }
    }

    private suspend fun readWorkspace(
        transport: FixtureTransport,
        workspace: String,
        legCount: Int,
    ): WorkspaceAttach {
        val controller = WorkspaceController(transport)
        return withTimeout(30_000) {
            while (true) {
                val plan = controller.listWorkspaces()
                    .firstOrNull { candidate -> candidate.workspace == workspace }
                if (plan != null && plan.legs.size == legCount) {
                    return@withTimeout plan
                }
                delay(100)
            }
            throw IllegalStateException("unreachable")
        }
    }

    private suspend fun readZmxNames(transport: FixtureTransport): Set<String> {
        return ZmxList.parseNames(
            transport.exec(ShellQuote.command(listOf("zmx", "list", "--short"))).requireSuccess().stdout,
        )
    }
}

private class EmuConfig(
    val host: String,
    val port: Int,
    val username: String,
    val privateKey: String,
    val hostKey: String,
    val wrongHostKey: String,
    val passphrase: String,
    val runtimeDir: String,
    val binDir: String,
) {
    companion object {
        fun load(): EmuConfig {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val file = File(context.filesDir, CONFIG_FILE_NAME)
            if (!file.isFile) {
                throw IllegalStateException("missing emulator test config: ${file.absolutePath}")
            }
            val properties = Properties()
            file.inputStream().use { input -> properties.load(input) }
            fun required(key: String): String {
                val value = properties.getProperty(key)?.trim()
                if (value.isNullOrEmpty()) {
                    throw IllegalStateException("missing emulator test config key: $key")
                }
                return value
            }
            val port = required("port").toIntOrNull()
                ?: throw IllegalStateException("invalid emulator test config key: port")
            val privateKey = String(
                Base64.decode(required("privateKeyBase64"), Base64.DEFAULT),
                Charsets.UTF_8,
            )
            return EmuConfig(
                host = required("host"),
                port = port,
                username = required("username"),
                privateKey = privateKey,
                hostKey = required("hostKey"),
                wrongHostKey = required("wrongHostKey"),
                passphrase = properties.getProperty("passphrase")?.trim().orEmpty(),
                runtimeDir = required("runtimeDir"),
                binDir = required("binDir"),
            )
        }
    }
}

private class FixtureTransport(
    private val delegate: CbsshWorkspaceTransport,
    private val prefix: String,
) : StdinWorkspaceTransport {
    override val supportsModeHistory: Boolean
        get() = delegate.supportsModeHistory
    override suspend fun exec(command: String): CommandResult {
        return delegate.exec(prefix + command)
    }

    override suspend fun exec(command: String, stdin: ByteArray): CommandResult {
        return delegate.exec(prefix + command, stdin)
    }

    override suspend fun attach(command: String, identity: SessionIdentity): AttachLeg {
        return delegate.attach(prefix + command, identity)
    }

    override suspend fun attachSession(command: String, identity: SessionIdentity): AttachLeg {
        return delegate.attachSession(prefix + command, identity)
    }

    override suspend fun close() {
        delegate.close()
    }
}
