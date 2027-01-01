package com.motarjama.app.audio

/**
 * Total-silence transmission gate to prevent Gemini Live from repeating old text during silence.
 *
 * - Only pauses sending when `newAmp < 0.004f` for MORE than 8 consecutive chunks.
 * - Immediately resumes sending on any chunk with `newAmp >= 0.004f` (preserves whispers).
 * - Maintains a compact pre-speech lookback buffer while paused so the first whispered syllable
 *   after a quiet pause is flushed immediately upon resume and never clipped.
 */
class SilenceGate(
    private val threshold: Float = SILENCE_AMP_THRESHOLD,
    private val maxSilentChunks: Int = MAX_CONSECUTIVE_SILENT_CHUNKS,
    private val preRollChunkCapacity: Int = DEFAULT_PRE_ROLL_CHUNKS
) {
    private var consecutiveSilentChunks = 0
    private var paused = false
    private val preRollBuffer = ArrayDeque<ByteArray>(preRollChunkCapacity.coerceAtLeast(1))

    val isPaused: Boolean
        get() = paused

    val silentChunkCount: Int
        get() = consecutiveSilentChunks

    /**
     * Evaluates whether audio should be transmitted for this chunk.
     *
     * @return List of chunks to send (empty when paused in silence; contains pre-roll chunks
     *         plus [pcmBytes] on the exact chunk that wakes up from silence; otherwise just [pcmBytes]).
     */
    fun filterForSend(newAmp: Float, pcmBytes: ByteArray): List<ByteArray> {
        if (pcmBytes.size <= 4) {
            return emptyList()
        }

        if (newAmp >= threshold) {
            val wasPaused = paused
            consecutiveSilentChunks = 0
            paused = false
            return if (wasPaused && preRollBuffer.isNotEmpty()) {
                val out = ArrayList<ByteArray>(preRollBuffer.size + 1)
                while (preRollBuffer.isNotEmpty()) {
                    val buffered = preRollBuffer.removeFirst()
                    if (!isAllZero(buffered)) {
                        out.add(buffered)
                    }
                }
                if (!isAllZero(pcmBytes)) {
                    out.add(pcmBytes)
                }
                out
            } else {
                preRollBuffer.clear()
                if (isAllZero(pcmBytes)) emptyList() else listOf(pcmBytes)
            }
        }

        // newAmp < threshold
        consecutiveSilentChunks++
        if (consecutiveSilentChunks > maxSilentChunks) {
            paused = true
            pushPreRoll(pcmBytes)
            return emptyList()
        }

        // Still inside the 8-chunk trailing grace window: send normally so word endings finish cleanly.
        return if (isAllZero(pcmBytes)) emptyList() else listOf(pcmBytes)
    }

    /** Convenience check matching the raw boolean gate rule. */
    fun shouldSend(newAmp: Float): Boolean {
        return if (newAmp >= threshold) {
            consecutiveSilentChunks = 0
            paused = false
            true
        } else {
            consecutiveSilentChunks++
            if (consecutiveSilentChunks > maxSilentChunks) {
                paused = true
                false
            } else {
                true
            }
        }
    }

    fun reset() {
        consecutiveSilentChunks = 0
        paused = false
        preRollBuffer.clear()
    }

    private fun pushPreRoll(chunk: ByteArray) {
        if (preRollChunkCapacity <= 0 || isAllZero(chunk)) return
        if (preRollBuffer.size >= preRollChunkCapacity) {
            preRollBuffer.removeFirst()
        }
        preRollBuffer.addLast(chunk.copyOf())
    }

    companion object {
        const val SILENCE_AMP_THRESHOLD = 0.004f
        const val MAX_CONSECUTIVE_SILENT_CHUNKS = 8
        const val DEFAULT_PRE_ROLL_CHUNKS = 8 // ~160 ms lookback @ 20 ms/chunk

        fun isAllZero(bytes: ByteArray): Boolean {
            for (b in bytes) {
                if (b.toInt() != 0) return false
            }
            return true
        }
    }
}
