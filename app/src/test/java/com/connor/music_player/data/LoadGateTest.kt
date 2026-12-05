package com.connor.music_player.data

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The cold-start library gate behind LibraryStore.awaitIndexLoaded:
 * a caller that arrives before the load finishes waits, the wait
 * resolves when the load lands, and a load that never lands reads as
 * a timeout, never as "loaded". This is the seam the remote-command
 * path uses so a cold play_track no longer mistakes a still-loading
 * library for an empty one.
 */
class LoadGateTest {

    @Test
    fun `awaitLoaded times out while the load has not finished`() = runBlocking {
        val gate = LoadGate()
        assertFalse(gate.awaitLoaded(100))
        assertFalse(gate.loaded.value)
    }

    @Test
    fun `awaitLoaded resolves when the load lands mid-wait`() = runBlocking {
        val gate = LoadGate()
        val waiting = async { gate.awaitLoaded(5_000) }
        delay(100)
        assertFalse(waiting.isCompleted)
        gate.markLoaded()
        assertTrue(waiting.await())
        assertTrue(gate.loaded.value)
    }

    @Test
    fun `awaitLoaded returns at once once the load has finished`() = runBlocking {
        val gate = LoadGate()
        gate.markLoaded()
        assertTrue(gate.awaitLoaded(0))
    }
}
