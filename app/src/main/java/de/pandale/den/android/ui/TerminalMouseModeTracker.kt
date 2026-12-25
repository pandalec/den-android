package de.pandale.den.android.ui

private const val ESC_BYTE = 0x1b
private const val BEL_BYTE = 0x07
private const val CAN_BYTE = 0x18
private const val SUB_BYTE = 0x1a
private const val MODE_1000 = 1 shl 0
private const val MODE_1002 = 1 shl 1
private const val MODE_1003 = 1 shl 2
private const val MODE_1006 = 1 shl 3
private const val TRACKING_MODES = MODE_1000 or MODE_1002 or MODE_1003

internal class TerminalMouseModeTracker {
    private val states = mutableMapOf<String, SessionState>()

    @Synchronized
    fun accept(session: String, data: ByteArray): Boolean {
        val state = states.getOrPut(session) { SessionState() }
        for (byte in data) {
            state.accept(byte.toInt() and 0xff)
        }
        return state.enabled()
    }

    @Synchronized
    fun enabled(session: String): Boolean = states[session]?.enabled() ?: false

    @Synchronized
    fun reset(session: String) {
        states.remove(session)
    }

    @Synchronized
    fun retain(sessions: Set<String>) {
        val iterator = states.keys.iterator()
        while (iterator.hasNext()) {
            if (!sessions.contains(iterator.next())) {
                iterator.remove()
            }
        }
    }

    @Synchronized
    fun clear() {
        states.clear()
    }

    private enum class ParseState {
        GROUND,
        ESCAPE,
        CSI,
        OSC,
        DCS,
        OSC_ESCAPE,
        DCS_ESCAPE,
    }

    private class SessionState {
        private var modes = 0
        private var parseState = ParseState.GROUND
        private var csiPrivate = false
        private var csiAtStart = true
        private var csiValid = true
        private var csiParameter = 0
        private var csiParameterOverflow = false
        private var csiHasDigits = false
        private var pendingModes = 0

        fun enabled(): Boolean =
            modes and MODE_1006 != 0 && modes and TRACKING_MODES != 0

        fun accept(byte: Int) {
            when (parseState) {
                ParseState.GROUND -> acceptGround(byte)
                ParseState.ESCAPE -> acceptEscape(byte)
                ParseState.CSI -> acceptCsi(byte)
                ParseState.OSC -> acceptOsc(byte)
                ParseState.DCS -> acceptDcs(byte)
                ParseState.OSC_ESCAPE -> acceptOscEscape(byte)
                ParseState.DCS_ESCAPE -> acceptDcsEscape(byte)
            }
        }

        private fun acceptGround(byte: Int) {
            if (byte == ESC_BYTE) {
                parseState = ParseState.ESCAPE
            }
        }

        private fun acceptEscape(byte: Int) {
            when (byte) {
                ESC_BYTE -> parseState = ParseState.ESCAPE
                '['.code -> startCsi()
                ']'.code -> parseState = ParseState.OSC
                'P'.code -> parseState = ParseState.DCS
                'c'.code -> resetTerminal()
                else -> enterGround()
            }
        }

        private fun acceptCsi(byte: Int) {
            when {
                byte == ESC_BYTE -> {
                    clearCsi()
                    parseState = ParseState.ESCAPE
                }
                byte == CAN_BYTE || byte == SUB_BYTE -> enterGround()
                byte == 0x7f -> Unit
                byte in '0'.code..'9'.code -> acceptDigit(byte)
                byte == ';'.code -> {
                    csiAtStart = false
                    finishParameter()
                }
                byte == '?'.code && csiAtStart -> {
                    csiPrivate = true
                    csiAtStart = false
                }
                byte in 0x40..0x7e -> finishCsi(byte)
                byte in 0x20..0x3f -> {
                    csiValid = false
                    csiAtStart = false
                }
                byte < 0x20 -> Unit
                else -> {
                    csiValid = false
                    csiAtStart = false
                }
            }
        }

        private fun acceptDigit(byte: Int) {
            csiAtStart = false
            csiHasDigits = true
            if (!csiParameterOverflow) {
                val digit = byte - '0'.code
                if (csiParameter > (Int.MAX_VALUE - digit) / 10) {
                    csiParameterOverflow = true
                } else {
                    csiParameter = csiParameter * 10 + digit
                }
            }
        }

        private fun finishParameter() {
            if (csiHasDigits && !csiParameterOverflow) {
                pendingModes = pendingModes or modeBit(csiParameter)
            }
            csiParameter = 0
            csiParameterOverflow = false
            csiHasDigits = false
        }

        private fun finishCsi(byte: Int) {
            if (byte == 'h'.code || byte == 'l'.code) {
                finishParameter()
                if (csiValid && csiPrivate) {
                    if (byte == 'h'.code) {
                        modes = modes or pendingModes
                    } else {
                        modes = modes and pendingModes.inv()
                    }
                }
            }
            enterGround()
        }

        private fun acceptOsc(byte: Int) {
            when (byte) {
                ESC_BYTE -> parseState = ParseState.OSC_ESCAPE
                BEL_BYTE -> enterGround()
                else -> Unit
            }
        }

        private fun acceptOscEscape(byte: Int) {
            when (byte) {
                ESC_BYTE -> parseState = ParseState.OSC_ESCAPE
                '\\'.code -> enterGround()
                BEL_BYTE -> enterGround()
                else -> parseState = ParseState.OSC
            }
        }

        private fun acceptDcs(byte: Int) {
            if (byte == ESC_BYTE) {
                parseState = ParseState.DCS_ESCAPE
            }
        }

        private fun acceptDcsEscape(byte: Int) {
            when (byte) {
                ESC_BYTE -> parseState = ParseState.DCS_ESCAPE
                '\\'.code -> enterGround()
                else -> parseState = ParseState.DCS
            }
        }

        private fun startCsi() {
            clearCsi()
            parseState = ParseState.CSI
        }

        private fun enterGround() {
            parseState = ParseState.GROUND
            clearCsi()
        }

        private fun resetTerminal() {
            modes = 0
            enterGround()
        }

        private fun clearCsi() {
            csiPrivate = false
            csiAtStart = true
            csiValid = true
            csiParameter = 0
            csiParameterOverflow = false
            csiHasDigits = false
            pendingModes = 0
        }

        private fun modeBit(parameter: Int): Int = when (parameter) {
            1000 -> MODE_1000
            1002 -> MODE_1002
            1003 -> MODE_1003
            1006 -> MODE_1006
            else -> 0
        }
    }
}
