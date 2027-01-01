package com.motarjama.app

import com.motarjama.app.gemini.GeminiProtocol
import com.motarjama.app.gemini.TranscriptDeduplicator
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiProtocolAndDedupeTest {

    @Test
    fun setupJsonMatchesRequiredModelAndFieldsWithoutNullHandle() {
        val jsonStr = GeminiProtocol.buildSetupMessage(resumptionHandle = null, includeAdvancedLiveOptions = true)
        val root = JSONObject(jsonStr)
        val setup = root.getJSONObject("setup")

        assertEquals("models/gemini-3.5-live-translate-preview", setup.getString("model"))

        val translation = setup.getJSONObject("generationConfig").getJSONObject("translationConfig")
        assertEquals("ar", translation.getString("targetLanguageCode"))
        assertTrue(translation.getBoolean("echoTargetLanguage"))

        assertTrue(setup.has("inputAudioTranscription"))
        assertTrue(setup.has("outputAudioTranscription"))

        val resumption = setup.getJSONObject("sessionResumption")
        assertFalse("sessionResumption must NOT contain handle: null", resumption.has("handle"))

        val sysText = setup.getJSONObject("systemInstruction")
            .getJSONArray("parts")
            .getJSONObject(0)
            .getString("text")
        assertEquals(GeminiProtocol.SYSTEM_INSTRUCTION, sysText)

        // Advanced film optimizations present when enabled
        assertTrue(setup.has("realtimeInputConfig"))
        assertTrue(setup.has("contextWindowCompression"))
    }

    @Test
    fun coreFallbackSetupOmitsOptionalFieldsAndIncludesValidHandleWhenProvided() {
        val jsonStr = GeminiProtocol.buildSetupMessage(
            resumptionHandle = "tok_abc123",
            includeAdvancedLiveOptions = false
        )
        val setup = JSONObject(jsonStr).getJSONObject("setup")
        assertEquals("tok_abc123", setup.getJSONObject("sessionResumption").getString("handle"))
        assertFalse(setup.has("realtimeInputConfig"))
        assertFalse(setup.has("contextWindowCompression"))
    }

    @Test
    fun audioInputUsesRecommendedRealtimeAudioField() {
        val msg = JSONObject(GeminiProtocol.buildAudioInputMessage("AAAA"))
        val audio = msg.getJSONObject("realtimeInput").getJSONObject("audio")
        assertEquals("audio/pcm;rate=16000", audio.getString("mimeType"))
        assertEquals("AAAA", audio.getString("data"))
    }

    @Test
    fun deduplicatorExtractsCumulativeDeltasAndIgnoresRepeatedLongText() {
        val dedupe = TranscriptDeduplicator()

        // Cumulative streaming updates -> delta only!
        assertEquals("مرحباً بكم", dedupe.processIncoming("مرحباً بكم"))
        assertEquals(" في هذا الفيلم", dedupe.processIncoming("مرحباً بكم في هذا الفيلم"))
        assertEquals("", dedupe.processIncoming("مرحباً بكم في هذا الفيلم"))
        dedupe.onTurnComplete()

        // Exact repeated sentence (>= 8 normalized chars) right after -> suppressed!
        assertEquals("", dedupe.processIncoming("مرحبا بكم في هذا الفيلم."))

        // Distinct sentence -> emitted normally!
        assertEquals("لنبدأ المشاهدة الآن", dedupe.processIncoming("لنبدأ المشاهدة الآن"))
    }

    @Test
    fun deduplicatorAllowsShortUniqueTokensUnder8Chars() {
        val dedupe = TranscriptDeduplicator()
        assertEquals("نعم", dedupe.processIncoming("نعم", isFinished = true))
        assertEquals("نعم", dedupe.processIncoming("نعم", isFinished = true))
    }

    @Test
    fun parserIgnoresAudioBytesAndReadsOutputTranscriptionAndResumption() {
        val transcriptJson = """
            {"serverContent":{"outputTranscription":{"text":"مرحباً","finished":false}}}
        """.trimIndent()
        val ev1 = GeminiProtocol.parseServerMessage(transcriptJson)
        assertTrue(ev1 is GeminiProtocol.ServerEvent.OutputTranscription)
        assertEquals("مرحباً", (ev1 as GeminiProtocol.ServerEvent.OutputTranscription).text)

        val audioOnlyJson = """
            {"serverContent":{"modelTurn":{"parts":[{"inlineData":{"mimeType":"audio/pcm;rate=24000","data":"AAAA"}}]}}}
        """.trimIndent()
        assertEquals(GeminiProtocol.ServerEvent.Ignored, GeminiProtocol.parseServerMessage(audioOnlyJson))

        val resumptionJson = """
            {"sessionResumptionUpdate":{"resumable":true,"newHandle":"handle_xyz"}}
        """.trimIndent()
        val ev3 = GeminiProtocol.parseServerMessage(resumptionJson)
        assertTrue(ev3 is GeminiProtocol.ServerEvent.SessionResumptionUpdate)
        assertEquals("handle_xyz", (ev3 as GeminiProtocol.ServerEvent.SessionResumptionUpdate).newHandle)
    }
}
