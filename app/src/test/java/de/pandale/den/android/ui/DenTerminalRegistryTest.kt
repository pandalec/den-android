package de.pandale.den.android.ui

import de.pandale.den.android.core.AttachLeg
import de.pandale.den.android.core.SessionIdentity
import kotlinx.coroutines.channels.Channel
import org.connectbot.terminal.TerminalDimensions
import org.connectbot.terminal.TerminalEmulator
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

private data class FakeLeg(val name: String) : AttachLeg {
    override val identity = SessionIdentity(name, 0, 0)
    override val output = Channel<ByteArray>(Channel.UNLIMITED)

    override suspend fun writeInput(data: ByteArray) {
    }

    override suspend fun resize(
        widthChars: Int,
        heightRows: Int,
        widthPixels: Int,
        heightPixels: Int,
    ): Boolean = true

    override suspend fun close() {
    }
}

private class FakeTerminal : DenTerminal {
    override val emulator: TerminalEmulator? = null
    val inputs = mutableListOf<ByteArray>()
    val pastes = mutableListOf<String>()
    val characterDispatches = mutableListOf<Pair<Int, Int>>()
    var closeCount = 0
        private set

    override fun writeInput(data: ByteArray) {
        inputs += data
    }

    override fun pasteText(text: String) {
        pastes += text
    }

    override fun dispatchCharacter(modifierMask: Int, codePoint: Int) {
        characterDispatches += modifierMask to codePoint
    }

    override fun close() {
        closeCount++
    }
}

private class FakeCreation(
    val session: String,
    val onKeyboardInput: (ByteArray) -> Unit,
    val onResize: (TerminalDimensions) -> Unit,
    val onClipboardCopy: (String) -> Unit,
    val terminal: FakeTerminal,
)

private class FakeFactory : DenTerminalFactory {
    val creations = mutableListOf<FakeCreation>()

    override fun create(
        session: String,
        onKeyboardInput: (ByteArray) -> Unit,
        onResize: (TerminalDimensions) -> Unit,
        onClipboardCopy: (String) -> Unit,
    ): DenTerminal {
        val terminal = FakeTerminal()
        creations += FakeCreation(session, onKeyboardInput, onResize, onClipboardCopy, terminal)
        return terminal
    }
}

private fun newRegistry(
    factory: FakeFactory,
    onKeyboardInput: (String, ByteArray) -> Unit = { _, _ -> },
    onResize: (String, TerminalDimensions) -> Unit = { _, _ -> },
    onClipboardCopy: (String, String) -> Unit = { _, _ -> },
): DenTerminalRegistry = DenTerminalRegistry(
    factory,
    onKeyboardInput,
    onResize,
    onClipboardCopy = onClipboardCopy,
)

class DenTerminalRegistryTest {
    @Test
    fun syncCreatesRetainsAndRoutesAppend() {
        val factory = FakeFactory()
        val registry = newRegistry(factory)
        val one = FakeLeg("one")
        val two = FakeLeg("two")

        registry.sync(listOf(one, two))

        assertEquals(2, registry.sessionCount())
        assertEquals(listOf("one", "two"), factory.creations.map { it.session })
        val oneTerminal = factory.creations[0].terminal
        val twoTerminal = factory.creations[1].terminal

        registry.sync(listOf(one, two))

        assertEquals(2, factory.creations.size)
        assertEquals(2, registry.sessionCount())
        assertEquals(0, oneTerminal.closeCount)
        assertEquals(0, twoTerminal.closeCount)

        val oneInput = byteArrayOf(1, 2)
        val twoInput = byteArrayOf(3, 4)
        assertTrue(registry.append("one", oneInput))
        assertTrue(registry.append("two", twoInput))

        assertArrayEquals(oneInput, oneTerminal.inputs.single())
        assertArrayEquals(twoInput, twoTerminal.inputs.single())
        assertNull(registry.terminal("one"))
        assertNull(registry.terminal("missing"))
    }

    @Test
    fun callbacksCarrySessionAndExactDimensions() {
        val factory = FakeFactory()
        val keyboardInputs = mutableListOf<Pair<String, ByteArray>>()
        val resizes = mutableListOf<Pair<String, TerminalDimensions>>()
        val clipboardCopies = mutableListOf<Pair<String, String>>()
        val registry = newRegistry(
            factory,
            onKeyboardInput = { session, data -> keyboardInputs += session to data },
            onResize = { session, dimensions -> resizes += session to dimensions },
            onClipboardCopy = { session, text -> clipboardCopies += session to text },
        )
        registry.sync(listOf(FakeLeg("one"), FakeLeg("two")))
        val oneInput = byteArrayOf(1)
        val twoInput = byteArrayOf(2)
        val oneDimensions = TerminalDimensions(24, 80, 640, 384)
        val twoDimensions = TerminalDimensions(40, 100, 800, 640)

        factory.creations[0].onKeyboardInput(oneInput)
        factory.creations[1].onKeyboardInput(twoInput)
        factory.creations[1].onResize(twoDimensions)
        factory.creations[0].onResize(oneDimensions)
        factory.creations[0].onClipboardCopy("first")
        factory.creations[1].onClipboardCopy("second")

        assertEquals(listOf("one", "two"), keyboardInputs.map { it.first })
        assertSame(oneInput, keyboardInputs[0].second)
        assertSame(twoInput, keyboardInputs[1].second)
        assertEquals(listOf("two", "one"), resizes.map { it.first })
        assertSame(twoDimensions, resizes[0].second)
        assertSame(oneDimensions, resizes[1].second)
        assertEquals(TerminalDimensions(40, 100, 800, 640), resizes[0].second)
        assertEquals(TerminalDimensions(24, 80, 640, 384), resizes[1].second)
        assertEquals(listOf("one" to "first", "two" to "second"), clipboardCopies)
    }

    @Test
    fun pasteReturnsTrueOnlyForKnownSession() {
        val factory = FakeFactory()
        val registry = newRegistry(factory)
        assertFalse(registry.paste("missing", "ignored"))
        registry.sync(listOf(FakeLeg("one")))
        val terminal = factory.creations.single().terminal

        assertTrue(registry.paste("one", "hello"))
        assertFalse(registry.paste("missing", "ignored"))

        assertEquals(listOf("hello"), terminal.pastes)
    }

    @Test
    fun replacementWithSameNameClosesOldAndCreatesNew() {
        val factory = FakeFactory()
        val registry = newRegistry(factory)
        val original = FakeLeg("one")
        val replacement = FakeLeg("one")
        assertEquals(original, replacement)
        assertNotSame(original, replacement)
        registry.sync(listOf(original))
        val oldTerminal = factory.creations.single().terminal

        registry.sync(listOf(replacement))

        assertEquals(1, oldTerminal.closeCount)
        assertEquals(2, factory.creations.size)
        assertEquals(listOf("one", "one"), factory.creations.map { it.session })
        val newTerminal = factory.creations[1].terminal
        assertNotSame(oldTerminal, newTerminal)
        assertEquals(0, newTerminal.closeCount)
        assertEquals(1, registry.sessionCount())

        val input = byteArrayOf(7)
        assertTrue(registry.append("one", input))
        assertEquals(0, oldTerminal.inputs.size)
        assertArrayEquals(input, newTerminal.inputs.single())
    }

    @Test
    fun syncRemovesMissingLegsAndClosesTheirTerminals() {
        val factory = FakeFactory()
        val registry = newRegistry(factory)
        val one = FakeLeg("one")
        val two = FakeLeg("two")
        registry.sync(listOf(one, two))
        val oneTerminal = factory.creations[0].terminal
        val twoTerminal = factory.creations[1].terminal

        registry.sync(listOf(one))

        assertEquals(0, oneTerminal.closeCount)
        assertEquals(1, twoTerminal.closeCount)
        assertEquals(1, registry.sessionCount())
        assertFalse(registry.append("two", byteArrayOf(2)))

        registry.sync(emptyList())

        assertEquals(1, oneTerminal.closeCount)
        assertEquals(1, twoTerminal.closeCount)
        assertEquals(0, registry.sessionCount())
        assertEquals(2, factory.creations.size)
    }

    @Test
    fun clearClosesEveryTerminalAndIsIdempotent() {
        val factory = FakeFactory()
        val registry = newRegistry(factory)
        registry.sync(listOf(FakeLeg("one"), FakeLeg("two")))
        val oneTerminal = factory.creations[0].terminal
        val twoTerminal = factory.creations[1].terminal

        registry.clear()

        assertEquals(0, registry.sessionCount())
        assertEquals(1, oneTerminal.closeCount)
        assertEquals(1, twoTerminal.closeCount)
        assertFalse(registry.append("one", byteArrayOf(1)))
        assertFalse(registry.paste("two", "ignored"))
        assertNull(registry.terminal("one"))

        registry.clear()

        assertEquals(1, oneTerminal.closeCount)
        assertEquals(1, twoTerminal.closeCount)
        assertEquals(0, registry.sessionCount())
    }

    @Test
    fun unknownAppendReturnsFalseWithoutTouchingExistingTerminal() {
        val factory = FakeFactory()
        val registry = newRegistry(factory)
        registry.sync(listOf(FakeLeg("one")))
        val terminal = factory.creations.single().terminal

        assertFalse(registry.append("missing", byteArrayOf(1)))

        assertEquals(0, terminal.inputs.size)
        assertEquals(1, registry.sessionCount())
    }
}
