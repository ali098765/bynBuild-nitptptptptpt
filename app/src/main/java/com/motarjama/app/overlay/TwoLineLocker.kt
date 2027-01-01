package com.motarjama.app.overlay

/**
 * Strict two-line subtitle locker for real-time Arabic captions.
 *
 * Behavior:
 * - Only accepts incremental delta strings via [appendDelta].
 * - Fills [bottomLine] word by word until it reaches [availableWidthPx].
 * - When the next word would overflow [availableWidthPx], the completed [bottomLine] moves UP
 *   into [topLine], the previous [topLine] disappears, and the new word starts a fresh [bottomLine].
 * - Joins streaming sub-word deltas cleanly into the trailing word without injecting stray spaces,
 *   and never splits a word across lines unless that single word alone exceeds [availableWidthPx].
 */
class TwoLineLocker(
    availableWidthPx: Float,
    private val measurer: TextMeasurer
) {
    fun interface TextMeasurer {
        fun measure(text: String): Float
    }

    var availableWidthPx: Float = availableWidthPx.coerceAtLeast(1f)
        private set

    var topLine: String = ""
        private set

    var bottomLine: String = ""
        private set

    private var lastEndedWithWhitespace: Boolean = true
    private var lastEndedWithNewline: Boolean = false

    fun appendDelta(delta: String): Pair<String, String> {
        if (delta.isEmpty()) return topLine to bottomLine

        var index = 0
        while (index < delta.length) {
            val ch = delta[index]
            when {
                ch == '\r' -> {
                    index++
                }

                ch == '\n' -> {
                    if (!lastEndedWithNewline && bottomLine.isNotEmpty()) {
                        promoteBottomLine()
                    }
                    lastEndedWithWhitespace = true
                    lastEndedWithNewline = true
                    index++
                }

                ch.isWhitespace() -> {
                    lastEndedWithWhitespace = true
                    lastEndedWithNewline = false
                    index++
                }

                else -> {
                    val start = index
                    while (index < delta.length && !delta[index].isWhitespace()) {
                        index++
                    }
                    val token = delta.substring(start, index)
                    val attachToCurrentWord = !lastEndedWithWhitespace && bottomLine.isNotEmpty()
                    if (attachToCurrentWord) {
                        appendFragmentToLastWord(token)
                    } else {
                        appendNewWord(token)
                    }
                    lastEndedWithWhitespace = false
                    lastEndedWithNewline = false
                }
            }
        }

        return topLine to bottomLine
    }

    fun updateWidth(newWidthPx: Float): Pair<String, String> {
        val clamped = newWidthPx.coerceAtLeast(1f)
        if (kotlin.math.abs(clamped - availableWidthPx) < 0.5f) {
            return topLine to bottomLine
        }
        availableWidthPx = clamped

        val combined = buildList {
            if (topLine.isNotEmpty()) add(topLine)
            if (bottomLine.isNotEmpty()) add(bottomLine)
        }.joinToString(" ").trim()

        val prevEndedSpace = lastEndedWithWhitespace
        topLine = ""
        bottomLine = ""
        lastEndedWithWhitespace = true
        lastEndedWithNewline = false
        if (combined.isNotEmpty()) {
            appendDelta(combined)
            lastEndedWithWhitespace = prevEndedSpace
        }
        return topLine to bottomLine
    }

    fun clear() {
        topLine = ""
        bottomLine = ""
        lastEndedWithWhitespace = true
        lastEndedWithNewline = false
    }

    fun getDisplayText(): String {
        return when {
            topLine.isEmpty() -> bottomLine
            bottomLine.isEmpty() -> topLine
            else -> "$topLine\n$bottomLine"
        }
    }

    private fun appendNewWord(word: String) {
        if (bottomLine.isEmpty()) {
            placeWordOnEmptyBottomLine(word)
            return
        }

        val candidate = "$bottomLine $word"
        if (measurer.measure(candidate) <= availableWidthPx) {
            bottomLine = candidate
        } else {
            promoteBottomLine()
            placeWordOnEmptyBottomLine(word)
        }
    }

    private fun appendFragmentToLastWord(fragment: String) {
        val lastSpace = bottomLine.lastIndexOf(' ')
        if (lastSpace < 0) {
            val merged = bottomLine + fragment
            if (measurer.measure(merged) <= availableWidthPx) {
                bottomLine = merged
            } else {
                bottomLine = ""
                placeWordOnEmptyBottomLine(merged)
            }
            return
        }

        val prefix = bottomLine.substring(0, lastSpace)
        val lastWord = bottomLine.substring(lastSpace + 1)
        val mergedWord = lastWord + fragment
        val candidate = "$prefix $mergedWord"

        if (measurer.measure(candidate) <= availableWidthPx) {
            bottomLine = candidate
        } else {
            // Keep the preceding completed words intact on the top line and move the whole
            // growing word onto a fresh bottom line.
            topLine = prefix
            bottomLine = ""
            placeWordOnEmptyBottomLine(mergedWord)
        }
    }

    private fun placeWordOnEmptyBottomLine(word: String) {
        if (measurer.measure(word) <= availableWidthPx) {
            bottomLine = word
            return
        }

        // Single word exceeds the full width: break safely by character so nothing clips off-screen.
        var cursor = 0
        while (cursor < word.length) {
            var end = cursor + 1
            while (end < word.length && measurer.measure(word.substring(cursor, end + 1)) <= availableWidthPx) {
                end++
            }
            val slice = word.substring(cursor, end)
            if (bottomLine.isNotEmpty()) {
                promoteBottomLine()
            }
            bottomLine = slice
            cursor = end
        }
    }

    private fun promoteBottomLine() {
        topLine = bottomLine
        bottomLine = ""
    }
}
