package de.pandale.den.android.ui

import java.util.Collections
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

class OrderedEventPumpTest {
    @Test
    fun preservesOrderAndContinuesAfterEventCancellation() = runBlocking {
        val received = Collections.synchronizedList(mutableListOf<Int>())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pump = OrderedEventPump<Int>(scope) { value ->
            if (value == 17) {
                throw CancellationException("event canceled")
            }
            received.add(value)
        }
        try {
            for (value in 0 until 128) {
                pump.send(value)
            }
            withTimeout(5_000) {
                while (received.size < 127) {
                    delay(10)
                }
            }
            assertEquals((0 until 128).filter { it != 17 }, received)
        } finally {
            pump.close()
            scope.cancel()
        }
    }
}
