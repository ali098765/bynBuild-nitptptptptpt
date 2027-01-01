package com.motarjama.app

import com.motarjama.app.overlay.TwoLineLocker
import org.junit.Assert.assertEquals
import org.junit.Test

class TwoLineLockerTest {

    // Deterministic width measurer: 1 unit per character.
    private val charMeasurer = TwoLineLocker.TextMeasurer { it.length.toFloat() }

    @Test
    fun fillsBottomLineThenPromotesCompletedLineToTopAndDropsOldTop() {
        val locker = TwoLineLocker(availableWidthPx = 10f, measurer = charMeasurer)

        locker.appendDelta("واحد ")
        assertEquals("", locker.topLine)
        assertEquals("واحد", locker.bottomLine)

        locker.appendDelta("اثنان ")
        assertEquals("", locker.topLine)
        assertEquals("واحد اثنان", locker.bottomLine)

        // Adding "ثلاثة" (10 + 1 + 5 > 10) moves "واحد اثنان" UP and starts fresh bottom line.
        locker.appendDelta("ثلاثة")
        assertEquals("واحد اثنان", locker.topLine)
        assertEquals("ثلاثة", locker.bottomLine)

        // Fill bottom line: "ثلاثة أربع" (10 chars)
        locker.appendDelta(" أربع")
        assertEquals("واحد اثنان", locker.topLine)
        assertEquals("ثلاثة أربع", locker.bottomLine)

        // Next word pushes "ثلاثة أربع" UP and discards old top line "واحد اثنان"!
        locker.appendDelta(" خمسة")
        assertEquals("ثلاثة أربع", locker.topLine)
        assertEquals("خمسة", locker.bottomLine)
    }

    @Test
    fun joinsStreamingSubWordFragmentsWithoutStraySpaces() {
        val locker = TwoLineLocker(availableWidthPx = 12f, measurer = charMeasurer)
        locker.appendDelta("مرحبا ")
        locker.appendDelta("بالف")
        locker.appendDelta("يلم")
        // "مرحبا بالفيلم" length is 13 > 12 -> "مرحبا" promoted, "بالفيلم" stays intact on bottom line!
        assertEquals("مرحبا", locker.topLine)
        assertEquals("بالفيلم", locker.bottomLine)
    }

    @Test
    fun handlesExplicitNewlineAndClear() {
        val locker = TwoLineLocker(availableWidthPx = 20f, measurer = charMeasurer)
        locker.appendDelta("السطر الأول\nالسطر الثاني")
        assertEquals("السطر الأول", locker.topLine)
        assertEquals("السطر الثاني", locker.bottomLine)
        assertEquals("السطر الأول\nالسطر الثاني", locker.getDisplayText())

        locker.clear()
        assertEquals("", locker.topLine)
        assertEquals("", locker.bottomLine)
        assertEquals("", locker.getDisplayText())
    }

    @Test
    fun breaksSingleOversizedWordSafelyByCharacter() {
        val locker = TwoLineLocker(availableWidthPx = 4f, measurer = charMeasurer)
        locker.appendDelta("abcdefghij")
        assertEquals("efgh", locker.topLine)
        assertEquals("ij", locker.bottomLine)
    }
}
