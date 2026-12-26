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
)

class DenTerminalRegistry(
    private val factory: DenTerminalFactory,
    private val onKeyboardInput: (String, ByteArray) -> Unit,
    private val onResize: (String, TerminalDimensions) -> Unit,
    private val terminalTheme: () -> TerminalTheme = { TerminalTheme.DEFAULT },
    private val onClipboardCopy: (String, String) -> Unit = { _, _ -> },
) {
    private val entries = mutableMapOf<String, RegistryEntry>()

    @Synchronized
    fun sync(legs: List<AttachLeg>) {
        val desired = legs.associateBy { it.identity.name }
        val iterator = entries.iterator()
        while (iterator.hasNext()) {
            val current = iterator.next()
            val entry = current.value
            if (desired[current.key] !== entry.leg) {
                iterator.remove()
                entry.terminal.close()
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
            entries[session] = RegistryEntry(leg, terminal)
            val theme = terminalTheme()
            if (theme != TerminalTheme.DEFAULT) {
                terminal.emulator?.let(theme::applyTo)
            }
        }
    }

    @Synchronized
    fun applyTheme(theme: TerminalTheme) {
        entries.values.forEach { entry ->
            entry.terminal.emulator?.let(theme::applyTo)
        }
    }

    @Synchronized
    fun append(session: String, data: ByteArray): Boolean {
        val terminal = entries[session]?.terminal ?: return false
        terminal.writeInput(data)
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
    fun remove(session: String) {
        entries.remove(session)?.terminal?.close()
    }

    @Synchronized
    fun clear() {
        val terminals = entries.values.map { it.terminal }
        entries.clear()
        terminals.forEach { it.close() }
    }

    @Synchronized
    fun sessionCount(): Int = entries.size
}
