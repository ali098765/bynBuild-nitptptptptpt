package com.motarjama.app.audio

import java.io.ByteArrayOutputStream

/**
 * Optional audio chunker controlled by the "Audio Chunk Size" setting.
 *
 * When [targetChunkBytes] is `0`, emits every incoming buffer immediately without forcing a custom size.
 * When `> 0`, aggregates incoming PCM16 bytes and emits exact even-byte chunks.
 */
class AudioChunker(
    targetChunkBytes: Int = 0
) {
    private var targetBytes: Int = normalize(targetChunkBytes)
    private val buffer = ByteArrayOutputStream()

    fun updateTargetSize(newTargetBytes: Int) {
        targetBytes = normalize(newTargetBytes)
        if (targetBytes == 0) {
            buffer.reset()
        }
    }

    fun push(input: ByteArray): List<ByteArray> {
        if (input.isEmpty()) return emptyList()
        if (targetBytes == 0) {
            return listOf(input)
        }

        buffer.write(input)
        val combined = buffer.toByteArray()
        if (combined.size < targetBytes) {
            return emptyList()
        }

        val chunks = ArrayList<ByteArray>()
        var offset = 0
        while (offset + targetBytes <= combined.size) {
            chunks.add(combined.copyOfRange(offset, offset + targetBytes))
            offset += targetBytes
        }

        buffer.reset()
        if (offset < combined.size) {
            buffer.write(combined, offset, combined.size - offset)
        }
        return chunks
    }

    fun flush(): ByteArray? {
        val remaining = buffer.toByteArray()
        buffer.reset()
        return if (remaining.size >= 2) remaining else null
    }

    fun reset() {
        buffer.reset()
    }

    private fun normalize(value: Int): Int {
        if (value <= 0) return 0
        return if (value % 2 == 0) value else value - 1
    }
}

/**
 * Optional latency-bounded PCM queue controlled by the "Maximum Latency Queue" setting.
 *
 * When [maxLatencyMs] is `0`, the queue is completely disabled and chunks bypass buffering.
 * When `> 0`, drops stale chunks older than [maxLatencyMs] so movie subtitles stay synchronized.
 */
class LatencyBoundedQueue(
    maxLatencyMs: Int = 0,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    data class TimedChunk(val data: ByteArray, val timestampMs: Long)

    @Volatile
    private var limitMs: Long = maxLatencyMs.coerceAtLeast(0).toLong()
    private val queue = ArrayDeque<TimedChunk>()

    val isEnabled: Boolean
        get() = limitMs > 0L

    fun updateMaxLatencyMs(newMaxLatencyMs: Int) {
        synchronized(queue) {
            limitMs = newMaxLatencyMs.coerceAtLeast(0).toLong()
            if (limitMs == 0L) {
                queue.clear()
            } else {
                pruneLocked(clockMs())
            }
        }
    }

    /**
     * Enqueues [chunk] and returns all non-stale chunks ready to send right now.
     * Drops any queued chunks older than [limitMs].
     */
    fun enqueueAndDrain(chunk: ByteArray): List<ByteArray> {
        if (chunk.isEmpty()) return emptyList()
        val currentLimit = limitMs
        if (currentLimit <= 0L) {
            return listOf(chunk)
        }
        val now = clockMs()
        synchronized(queue) {
            queue.addLast(TimedChunk(chunk, now))
            pruneLocked(now)
            val result = ArrayList<ByteArray>(queue.size)
            while (queue.isNotEmpty()) {
                result.add(queue.removeFirst().data)
            }
            return result
        }
    }

    fun enqueueOnly(chunk: ByteArray) {
        if (chunk.isEmpty()) return
        val currentLimit = limitMs
        if (currentLimit <= 0L) return
        val now = clockMs()
        synchronized(queue) {
            queue.addLast(TimedChunk(chunk, now))
            pruneLocked(now)
        }
    }

    fun drainFresh(): List<ByteArray> {
        val now = clockMs()
        synchronized(queue) {
            pruneLocked(now)
            val result = ArrayList<ByteArray>(queue.size)
            while (queue.isNotEmpty()) {
                result.add(queue.removeFirst().data)
            }
            return result
        }
    }

    fun clear() {
        synchronized(queue) {
            queue.clear()
        }
    }

    private fun pruneLocked(nowMs: Long) {
        val currentLimit = limitMs
        if (currentLimit <= 0L) {
            queue.clear()
            return
        }
        while (queue.isNotEmpty() && (nowMs - queue.first().timestampMs) > currentLimit) {
            queue.removeFirst()
        }
    }
}
