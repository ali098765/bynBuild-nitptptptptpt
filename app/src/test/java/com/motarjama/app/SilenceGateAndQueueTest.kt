package com.motarjama.app

import com.motarjama.app.audio.AudioChunker
import com.motarjama.app.audio.LatencyBoundedQueue
import com.motarjama.app.audio.SilenceGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SilenceGateAndQueueTest {

    private fun nonZeroChunk(size: Int = 640): ByteArray = ByteArray(size) { 7 }

    @Test
    fun pausesAfterMoreThan8ConsecutiveSilentChunksAndResumesImmediately() {
        val gate = SilenceGate()
        val chunk = nonZeroChunk()

        // First 8 silent chunks (< 0.004f) continue sending
        for (i in 1..8) {
            val out = gate.filterForSend(0.001f, chunk)
            assertEquals("Expected chunk $i to still send", 1, out.size)
            assertFalse(gate.isPaused)
        }

        // 9th consecutive silent chunk pauses sending
        val ninth = gate.filterForSend(0.0039f, chunk)
        assertTrue("Expected 9th silent chunk to pause sending", ninth.isEmpty())
        assertTrue(gate.isPaused)

        // 10th silent chunk remains paused (stored in pre-roll lookback buffer)
        val tenth = gate.filterForSend(0.002f, chunk)
        assertTrue(tenth.isEmpty())
        assertTrue(gate.isPaused)

        // Exact threshold 0.004f resumes immediately (and flushes pre-roll + current chunk)
        val resume = gate.filterForSend(0.004f, chunk)
        assertFalse("Expected immediate resume at 0.004f", gate.isPaused)
        assertTrue("Expected pre-roll plus current chunk on wake-up", resume.size >= 2)
    }

    @Test
    fun silenceGateBooleanApiMatchesRuleExactly() {
        val gate = SilenceGate()
        repeat(8) {
            assertTrue(gate.shouldSend(0.0f))
        }
        assertFalse(gate.shouldSend(0.00399f))
        assertTrue(gate.shouldSend(0.004f))
        assertEquals(0, gate.silentChunkCount)
    }

    @Test
    fun chunkerSizeZeroSendsImmediately() {
        val chunker = AudioChunker(0)
        val input = nonZeroChunk(640)
        val out = chunker.push(input)
        assertEquals(1, out.size)
        assertEquals(640, out[0].size)
    }

    @Test
    fun chunkerAggregatesWhenCustomSizeConfigured() {
        val chunker = AudioChunker(1280)
        assertTrue(chunker.push(nonZeroChunk(640)).isEmpty())
        val out = chunker.push(nonZeroChunk(640))
        assertEquals(1, out.size)
        assertEquals(1280, out[0].size)
    }

    @Test
    fun latencyQueueDropsStaleChunksWhenEnabledAndPassesDirectWhenZero() {
        var now = 1000L
        val directQueue = LatencyBoundedQueue(maxLatencyMs = 0, clockMs = { now })
        assertFalse(directQueue.isEnabled)
        assertEquals(1, directQueue.enqueueAndDrain(nonZeroChunk(64)).size)

        val bounded = LatencyBoundedQueue(maxLatencyMs = 200, clockMs = { now })
        assertTrue(bounded.isEnabled)
        bounded.enqueueOnly(ByteArray(64) { 1 })
        now = 1250L // 250 ms old -> stale
        bounded.enqueueOnly(ByteArray(64) { 2 })
        val fresh = bounded.drainFresh()
        assertEquals(1, fresh.size)
        assertEquals(2.toByte(), fresh[0][0])
    }
}
