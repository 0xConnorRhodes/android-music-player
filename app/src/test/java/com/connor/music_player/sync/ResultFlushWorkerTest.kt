package com.connor.music_player.sync

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The result-flush retry decision: the WorkManager retry keeps
 * going while any result/ack doc is still queued and reports
 * success only once both queues have drained.
 */
class ResultFlushWorkerTest {

    @Test
    fun `retries while docs remain queued`() {
        assertTrue(ResultFlushWorker.shouldRetry(1))
        assertTrue(ResultFlushWorker.shouldRetry(3))
    }

    @Test
    fun `succeeds once the queues drain`() {
        assertFalse(ResultFlushWorker.shouldRetry(0))
    }
}
