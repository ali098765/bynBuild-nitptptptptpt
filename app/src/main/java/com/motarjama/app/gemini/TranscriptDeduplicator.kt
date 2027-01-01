package com.motarjama.app.gemini

/**
 * Extracts strictly NEW delta segments from incoming Gemini `outputTranscription` chunks
 * (whether the server streams incremental tokens or cumulative turn strings) and suppresses
 * consecutive duplicate emissions by keeping `lastEmittedNorm` (normalized length >= 8).
 */
class TranscriptDeduplicator {
    private val currentTurnBuffer = StringBuilder()
    private var lastEmittedNorm: String = ""

    val lastNormalizedEmitted: String
        get() = lastEmittedNorm

    /**
     * Feeds an incoming transcription chunk and returns ONLY the new delta text to pass to
     * `CaptionOverlayView.setOutput(delta)`, or `""` if empty or duplicated.
     */
    @Synchronized
    fun processIncoming(incoming: String, isFinished: Boolean = false): String {
        if (incoming.isEmpty()) {
            if (isFinished) commitTurnBoundaryLocked()
            return ""
        }

        val current = currentTurnBuffer.toString()
        val delta = extractDelta(current, incoming)

        if (delta.isEmpty()) {
            if (isFinished) commitTurnBoundaryLocked()
            return ""
        }

        // Check against last emitted normalized text when cleaned length >= 8.
        val deltaNorm = normalize(delta)
        if (deltaNorm.length >= MIN_DEDUPE_NORM_LENGTH && deltaNorm == lastEmittedNorm) {
            if (isFinished) currentTurnBuffer.clear()
            return ""
        }

        // Also guard against a full repeated turn being emitted piecewise starting identically
        // when the full incoming string matches the previous completed normalized phrase.
        if (current.isEmpty()) {
            val incomingNorm = normalize(incoming)
            if (incomingNorm.length >= MIN_DEDUPE_NORM_LENGTH && incomingNorm == lastEmittedNorm) {
                if (isFinished) currentTurnBuffer.clear()
                return ""
            }
        }

        currentTurnBuffer.append(delta)
        val updatedNorm = normalize(currentTurnBuffer.toString())

        if (deltaNorm.length >= MIN_DEDUPE_NORM_LENGTH) {
            lastEmittedNorm = deltaNorm
        } else if (isFinished && updatedNorm.length >= MIN_DEDUPE_NORM_LENGTH) {
            if (updatedNorm == lastEmittedNorm) {
                currentTurnBuffer.clear()
                return ""
            }
            lastEmittedNorm = updatedNorm
        }

        if (isFinished) {
            currentTurnBuffer.clear()
        }
        return delta
    }

    @Synchronized
    fun onTurnComplete() {
        commitTurnBoundaryLocked()
    }

    @Synchronized
    fun resetAll() {
        currentTurnBuffer.clear()
        lastEmittedNorm = ""
    }

    private fun commitTurnBoundaryLocked() {
        if (currentTurnBuffer.isNotEmpty()) {
            val norm = normalize(currentTurnBuffer.toString())
            if (norm.length >= MIN_DEDUPE_NORM_LENGTH) {
                lastEmittedNorm = norm
            }
            currentTurnBuffer.clear()
        }
    }

    private fun extractDelta(current: String, incoming: String): String {
        if (current.isEmpty()) return incoming
        if (incoming == current) return ""

        // Cumulative update: incoming starts with everything already emitted in this turn.
        if (incoming.startsWith(current)) {
            return incoming.substring(current.length)
        }

        // Check trimmed cumulative prefix match (handles minor whitespace normalization by server).
        val currentTrimEnd = current.trimEnd()
        if (currentTrimEnd.isNotEmpty() && incoming.startsWith(currentTrimEnd)) {
            val suffix = incoming.substring(currentTrimEnd.length)
            val alreadyConsumedWhitespace = current.length - currentTrimEnd.length
            return if (alreadyConsumedWhitespace > 0 && suffix.startsWith(" ")) {
                suffix.substring(1)
            } else {
                suffix
            }
        }

        // Check boundary overlap so overlapping incremental chunks never repeat words.
        val maxOverlap = minOf(current.length, incoming.length)
        for (len in maxOverlap downTo MIN_BOUNDARY_OVERLAP) {
            if (current.endsWith(incoming.substring(0, len))) {
                return incoming.substring(len)
            }
        }

        // Pure incremental chunk.
        return incoming
    }

    companion object {
        const val MIN_DEDUPE_NORM_LENGTH = 8
        private const val MIN_BOUNDARY_OVERLAP = 4

        private val ARABIC_DIACRITICS_AND_TATWEEL = Regex("[\\u064B-\\u065F\\u0670\\u0640]")
        private val NON_CONTENT_CHARS = Regex("[^\\p{L}\\p{N}\\s]")
        private val MULTI_SPACE = Regex("\\s+")

        /** Cleans Arabic/Latin text for stable consecutive-duplicate detection. */
        fun normalize(text: String): String {
            return text
                .replace(ARABIC_DIACRITICS_AND_TATWEEL, "")
                .replace(NON_CONTENT_CHARS, " ")
                .replace(MULTI_SPACE, " ")
                .trim()
                .lowercase()
        }
    }
}
