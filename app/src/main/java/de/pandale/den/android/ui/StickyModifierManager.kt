package de.pandale.den.android.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.connectbot.terminal.ModifierManager

// Bit values mirror libvterm vterm_modifier; wrong bits dispatch the wrong modifier.
private const val MOD_SHIFT = 1
private const val MOD_ALT = 2
internal const val MOD_CTRL = 4

enum class StickyState {
    OFF,
    ONCE,
    LOCKED,
}

class StickyModifierManager : ModifierManager {
    var ctrl by mutableStateOf(StickyState.OFF)
        private set
    var alt by mutableStateOf(StickyState.OFF)
        private set
    var shift by mutableStateOf(StickyState.OFF)
        private set

    override fun isCtrlActive(): Boolean = ctrl != StickyState.OFF

    override fun isAltActive(): Boolean = alt != StickyState.OFF

    override fun isShiftActive(): Boolean = shift != StickyState.OFF

    override fun clearTransients() {
        if (ctrl == StickyState.ONCE) ctrl = StickyState.OFF
        if (alt == StickyState.ONCE) alt = StickyState.OFF
        if (shift == StickyState.ONCE) shift = StickyState.OFF
    }

    fun tapCtrl() {
        ctrl = tapped(ctrl)
    }

    fun tapAlt() {
        alt = tapped(alt)
    }

    fun tapShift() {
        shift = tapped(shift)
    }

    fun longPressCtrl() {
        ctrl = longPressed(ctrl)
    }

    fun longPressAlt() {
        alt = longPressed(alt)
    }

    fun longPressShift() {
        shift = longPressed(shift)
    }

    fun modifierMask(): Int {
        var mask = 0
        if (isCtrlActive()) mask = mask or MOD_CTRL
        if (isAltActive()) mask = mask or MOD_ALT
        if (isShiftActive()) mask = mask or MOD_SHIFT
        return mask
    }

    private fun tapped(state: StickyState): StickyState = when (state) {
        StickyState.OFF -> StickyState.ONCE
        StickyState.ONCE -> StickyState.OFF
        StickyState.LOCKED -> StickyState.OFF
    }

    private fun longPressed(state: StickyState): StickyState = when (state) {
        StickyState.LOCKED -> StickyState.OFF
        else -> StickyState.LOCKED
    }
}
