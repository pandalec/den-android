package de.pandale.den.android.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StickyModifierManagerTest {
    @Test
    fun tapCyclesOffOnceOff() {
        val modifiers = StickyModifierManager()

        assertEquals(StickyState.OFF, modifiers.ctrl)
        assertFalse(modifiers.isCtrlActive())

        modifiers.tapCtrl()
        assertEquals(StickyState.ONCE, modifiers.ctrl)
        assertTrue(modifiers.isCtrlActive())

        modifiers.tapCtrl()
        assertEquals(StickyState.OFF, modifiers.ctrl)
        assertFalse(modifiers.isCtrlActive())
    }

    @Test
    fun clearTransientsDropsOnceButKeepsLocked() {
        val modifiers = StickyModifierManager()
        modifiers.tapCtrl()
        modifiers.longPressAlt()
        modifiers.tapShift()

        modifiers.clearTransients()

        assertEquals(StickyState.OFF, modifiers.ctrl)
        assertEquals(StickyState.LOCKED, modifiers.alt)
        assertEquals(StickyState.OFF, modifiers.shift)
        assertFalse(modifiers.isCtrlActive())
        assertTrue(modifiers.isAltActive())
        assertFalse(modifiers.isShiftActive())
    }

    @Test
    fun longPressLocksAndTapReleasesLock() {
        val modifiers = StickyModifierManager()

        modifiers.longPressCtrl()
        assertEquals(StickyState.LOCKED, modifiers.ctrl)

        modifiers.clearTransients()
        assertEquals(StickyState.LOCKED, modifiers.ctrl)

        modifiers.tapCtrl()
        assertEquals(StickyState.OFF, modifiers.ctrl)
    }

    @Test
    fun longPressAgainUnlocks() {
        val modifiers = StickyModifierManager()
        modifiers.longPressShift()
        assertEquals(StickyState.LOCKED, modifiers.shift)

        modifiers.longPressShift()
        assertEquals(StickyState.OFF, modifiers.shift)
    }

    @Test
    fun modifierMaskCombinesActiveModifiers() {
        val modifiers = StickyModifierManager()
        assertEquals(0, modifiers.modifierMask())

        modifiers.tapCtrl()
        assertEquals(4, modifiers.modifierMask())

        modifiers.longPressAlt()
        assertEquals(4 or 2, modifiers.modifierMask())

        modifiers.tapShift()
        assertEquals(4 or 2 or 1, modifiers.modifierMask())

        modifiers.clearTransients()
        assertEquals(2, modifiers.modifierMask())
    }
}
