package de.pandale.den.android.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalViewConfiguration
import org.connectbot.terminal.TerminalEmulator
import kotlin.math.abs

internal fun sgrWheelReport(column: Int, row: Int, up: Boolean): ByteArray {
    require(column > 0 && row > 0)
    val button = if (up) 64 else 65
    return "\u001b[<$button;$column;${row}M".encodeToByteArray()
}

internal fun sgrMouseClickReport(column: Int, row: Int): ByteArray {
    require(column > 0 && row > 0)
    return "\u001b[<0;$column;${row}M\u001b[<0;$column;${row}m".encodeToByteArray()
}

internal class WheelStepAccumulator(rowHeight: Float) {
    private val rowHeight = rowHeight.also { require(it > 0f) }
    private var pending = 0f

    fun advance(deltaY: Float): Int {
        pending += deltaY
        val steps = (pending / rowHeight).toInt()
        pending -= steps * rowHeight
        return steps
    }
}

@Composable
internal fun Modifier.terminalMouseWheel(
    terminal: TerminalEmulator,
    enabled: Boolean,
    onWheel: (column: Int, row: Int, up: Boolean) -> Unit,
    onClick: ((column: Int, row: Int) -> Unit)? = null,
): Modifier {
    if (!enabled) return this
    val currentOnWheel by rememberUpdatedState(onWheel)
    val currentOnClick by rememberUpdatedState(onClick)
    val viewConfiguration = LocalViewConfiguration.current
    return pointerInput(terminal, enabled) {
        val touchSlopSquared = viewConfiguration.touchSlop * viewConfiguration.touchSlop
        awaitEachGesture {
            val down = awaitFirstDown(
                requireUnconsumed = false,
                pass = PointerEventPass.Initial,
            )
            val pointerId = down.id
            var pan = Offset.Zero
            var dragging = false
            var column = 1
            var row = 1
            var accumulator: WheelStepAccumulator? = null
            val dimensions = terminal.dimensions
            val cellValid = dimensions.columns > 0 && dimensions.rows > 0 &&
                size.width > 0 && size.height > 0
            if (cellValid) {
                column = (down.position.x * dimensions.columns / size.width)
                    .toInt()
                    .coerceIn(0, dimensions.columns - 1) + 1
                row = (down.position.y * dimensions.rows / size.height)
                    .toInt()
                    .coerceIn(0, dimensions.rows - 1) + 1
            }

            fun emit(steps: Int) {
                repeat(abs(steps)) {
                    currentOnWheel(column, row, steps > 0)
                }
            }

            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.changes.any { it.isConsumed }) {
                    return@awaitEachGesture
                }
                if (event.changes.count { it.pressed } > 1) {
                    return@awaitEachGesture
                }
                val change = event.changes.firstOrNull { it.id == pointerId }
                    ?: return@awaitEachGesture
                val delta = change.positionChange()
                if (!dragging) {
                    pan += delta
                    if (pan.getDistanceSquared() > touchSlopSquared) {
                        if (abs(pan.y) <= abs(pan.x)) {
                            return@awaitEachGesture
                        }
                        if (!cellValid) {
                            return@awaitEachGesture
                        }
                        accumulator = WheelStepAccumulator(size.height.toFloat() / dimensions.rows)
                        dragging = true
                        emit(accumulator.advance(pan.y))
                    }
                } else {
                    emit(accumulator!!.advance(delta.y))
                }
                if (dragging) {
                    event.changes.forEach { it.consume() }
                }
                if (!dragging && cellValid && pan.getDistanceSquared() <= touchSlopSquared &&
                    event.changes.any { it.id == pointerId && !it.pressed }
                ) {
                    val click = currentOnClick
                    if (click != null) {
                        click(column, row)
                        event.changes.forEach { it.consume() }
                    }
                }
            } while (event.changes.any { it.pressed })
        }
    }
}
