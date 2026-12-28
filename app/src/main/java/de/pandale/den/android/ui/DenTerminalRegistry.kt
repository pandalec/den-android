package de.pandale.den.android.ui

import de.pandale.den.android.core.AttachLeg
import org.connectbot.terminal.TerminalDimensions
import org.connectbot.terminal.TerminalEmulator
import org.connectbot.terminal.TerminalEmulatorFactory

interface DenTerminal {
    val emulator: TerminalEmulator?
    fun writeInput(data: ByteArray)
    fun pasteText(text: String)
    fun dispatchCharacter(modifierMask: Int, codePoint: Int)
    fun resize(dimensions: TerminalDimensions)
    fun close()
}

fun interface DenTerminalFactory {
    fun create(
        session: String,
        onKeyboardInput: (ByteArray) -> Unit,
        onResize: (TerminalDimensions) -> Unit,
        onClipboardCopy: (String) -> Unit,
    ): DenTerminal
}

private class TermlibTerminal(
    override val emulator: TerminalEmulator,
) : DenTerminal {
    override fun writeInput(data: ByteArray) {
        emulator.writeInput(data)
    }

    override fun pasteText(text: String) {
        emulator.pasteText(text)
    }

    override fun dispatchCharacter(modifierMask: Int, codePoint: Int) {
        emulator.dispatchCharacter(modifierMask, codePoint)
    }

    override fun resize(dimensions: TerminalDimensions) {
        emulator.resize(dimensions.rows, dimensions.columns)
    }

    override fun close() {
        emulator.close()
    }
}

class TermlibTerminalFactory : DenTerminalFactory {
    override fun create(
        session: String,
        onKeyboardInput: (ByteArray) -> Unit,
        onResize: (TerminalDimensions) -> Unit,
        onClipboardCopy: (String) -> Unit,
    ): DenTerminal {
        val emulator = TerminalEmulatorFactory.create(
            onKeyboardInput = onKeyboardInput,
            onResize = onResize,
            onClipboardCopy = onClipboardCopy,
            autoDetectUrls = true,
        )
        return TermlibTerminal(emulator)
    }
}

private class RegistryEntry(
    val leg: AttachLeg,
    val terminal: DenTerminal,
    val preview: DenTerminal,
)

class DenTerminalRegistry(
    private val factory: DenTerminalFactory,
    private val onKeyboardInput: (String, ByteArray) -> Unit,
    private val onResize: (String, TerminalDimensions) -> Unit,
    private val terminalTheme: () -> TerminalTheme = { TerminalTheme.DEFAULT },
    private val onClipboardCopy: (String, String) -> Unit = { _, _ -> },
) {
    private val entries = mutableMapOf<String, RegistryEntry>()
    private val dimensions = mutableMapOf<String, TerminalDimensions>()

    @Synchronized
    fun sync(legs: List<AttachLeg>) {
        val desired = legs.associateBy { it.identity.name }
        dimensions.keys.retainAll(desired.keys)
        val iterator = entries.iterator()
        while (iterator.hasNext()) {
            val current = iterator.next()
            val entry = current.value
            if (desired[current.key] !== entry.leg) {
                iterator.remove()
                entry.terminal.close()
                entry.preview.close()
            }
        }
        for ((session, leg) in desired) {
            if (entries[session]?.leg === leg) {
                continue
            }
            val terminal = factory.create(
                session = session,
                onKeyboardInput = { data -> onKeyboardInput(session, data) },
                onResize = { dimensions -> onResize(session, dimensions) },
                onClipboardCopy = { text -> onClipboardCopy(session, text) },
            )
            val preview = factory.create(
                session = session,
                onKeyboardInput = { },
                onResize = { },
                onClipboardCopy = { },
            )
            entries[session] = RegistryEntry(leg, terminal, preview)
            val theme = terminalTheme()
            if (theme != TerminalTheme.DEFAULT) {
                terminal.emulator?.let(theme::applyTo)
                preview.emulator?.let(theme::applyTo)
            }
            dimensions[session]?.let {
                terminal.resize(it)
                preview.resize(it)
            }
        }
    }

    @Synchronized
    fun applyTheme(theme: TerminalTheme) {
        entries.values.forEach { entry ->
            entry.terminal.emulator?.let(theme::applyTo)
            entry.preview.emulator?.let(theme::applyTo)
        }
    }

    @Synchronized
    fun append(session: String, data: ByteArray): Boolean {
        val entry = entries[session] ?: return false
        entry.terminal.writeInput(data)
        entry.preview.writeInput(data)
        return true
    }

    @Synchronized
    fun paste(session: String, text: String): Boolean {
        val terminal = entries[session]?.terminal ?: return false
        terminal.pasteText(text)
        return true
    }

    @Synchronized
    fun dispatchCharacter(session: String, modifierMask: Int, codePoint: Int): Boolean {
        val terminal = entries[session]?.terminal ?: return false
        terminal.dispatchCharacter(modifierMask, codePoint)
        return true
    }

    @Synchronized
    fun terminal(session: String): TerminalEmulator? = entries[session]?.terminal?.emulator

    @Synchronized
    fun previewTerminal(session: String): TerminalEmulator? = entries[session]?.preview?.emulator

    @Synchronized
    fun resizePreview(session: String, newDimensions: TerminalDimensions) {
        dimensions[session] = newDimensions
        entries[session]?.preview?.resize(newDimensions)
    }

    @Synchronized
    fun dimensions(session: String): TerminalDimensions? = dimensions[session]

    @Synchronized
    fun remove(session: String) {
        dimensions.remove(session)
        entries.remove(session)?.let { entry ->
            entry.terminal.close()
            entry.preview.close()
        }
    }

    @Synchronized
    fun clear() {
        val terminals = entries.values.flatMap { listOf(it.terminal, it.preview) }
        entries.clear()
        dimensions.clear()
        terminals.forEach { it.close() }
    }

    @Synchronized
    fun sessionCount(): Int = entries.size
}
