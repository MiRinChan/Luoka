package io.github.libreluoka.naruru.scripts

import io.github.libreluoka.naruru.RishBinderReceiver
import io.github.libreluoka.naruru.RishProvider
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class RishStateTest {
    @Test fun coldRequestsWaitUntilSeedingCompletes() {
        val ready = CountDownLatch(1)
        val state = RishState(ready)
        assertFalse(state.await(false, 5000))
        state.sync({ true }) { _, _ -> }
        assertFalse(state.await(true, 0))
        val request = FutureTask { state.await(true, 5000) }
        Thread(request).start()
        assertThrows(java.util.concurrent.TimeoutException::class.java) { request.get(50, TimeUnit.MILLISECONDS) }
        ready.countDown()
        assertTrue(request.get(2, TimeUnit.SECONDS))
    }

    @Test fun bothComponentsAreCommittedTogetherAndErrorsFailClosed() {
        val state = RishState(CountDownLatch(0))
        val batches = mutableListOf<Boolean>()
        fun apply(target: Boolean, fail: Boolean) {
            state.sync({ target }) { components, enabled ->
                assertEquals(listOf(RishProvider::class.java, RishBinderReceiver::class.java), components)
                batches += enabled
                if (fail) error("PackageManager")
            }
        }
        assertThrows(IllegalStateException::class.java) { apply(true, true) }
        assertFalse(state.await(true, 0))
        assertTrue(state.dirty)
        apply(true, false)
        assertFalse(state.dirty)
        assertTrue(state.await(true, 0))
        assertThrows(IllegalStateException::class.java) { apply(false, true) }
        assertFalse(state.await(true, 0))
        assertTrue(state.dirty)
        assertEquals(listOf(true, true, false), batches)
    }

    @Test fun interruptedWaitRestoresTheInterruptFlag() {
        val state = RishState(CountDownLatch(1))
        Thread.currentThread().interrupt()
        try {
            assertFalse(state.await(true, 5000))
            assertTrue(Thread.currentThread().isInterrupted)
        } finally {
            Thread.interrupted()
        }
    }
}
