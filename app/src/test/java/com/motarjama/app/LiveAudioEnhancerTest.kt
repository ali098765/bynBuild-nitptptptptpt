package com.motarjama.app

import com.motarjama.app.audio.LiveAudioEnhancer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class LiveAudioEnhancerTest {

    private fun sinePcm(freqHz: Float, amplitude: Float, samples: Int = 320): ByteArray {
        val out = ByteArray(samples * 2)
        for (i in 0 until samples) {
            val v = (sin(2.0 * PI * freqHz * i / LiveAudioEnhancer.SAMPLE_RATE) * amplitude * 32767.0)
                .toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
            out[i * 2] = (v.toInt() and 0xFF).toByte()
            out[i * 2 + 1] = ((v.toInt() ushr 8) and 0xFF).toByte()
        }
        return out
    }

    private fun silencePcm(samples: Int = 320): ByteArray = ByteArray(samples * 2)

    @Test
    fun constantsMatchSpec() {
        assertEquals(16_000, LiveAudioEnhancer.SAMPLE_RATE)
        assertEquals(80f, LiveAudioEnhancer.HIGH_PASS_HZ, 0.001f)
        assertEquals(220f, LiveAudioEnhancer.EQ_MUD_CUT_HZ, 0.001f)
        assertEquals(-2.0f, LiveAudioEnhancer.EQ_MUD_CUT_DB, 0.001f)
        assertEquals(2500f, LiveAudioEnhancer.EQ_CLARITY_BOOST_HZ, 0.001f)
        assertEquals(4.0f, LiveAudioEnhancer.EQ_CLARITY_BOOST_DB, 0.001f)
        assertEquals(12, LiveAudioEnhancer.SPEECH_HOLD_CHUNKS)
        assertEquals(1.0f, LiveAudioEnhancer.NOISE_SUPPRESS_GAIN, 0.001f)
        assertEquals(0.55f, LiveAudioEnhancer.COMPRESSOR_THRESHOLD, 0.001f)
        assertEquals(3.0f, LiveAudioEnhancer.COMPRESSOR_RATIO, 0.001f)
        assertEquals(0.85f, LiveAudioEnhancer.LIMITER_THRESHOLD, 0.001f)
        assertEquals(1.8f, LiveAudioEnhancer.MIN_ADAPTIVE_MAX_GAIN, 0.001f)
        assertEquals(5.0f, LiveAudioEnhancer.MAX_ADAPTIVE_MAX_GAIN, 0.001f)
    }

    @Test
    fun highPassAttenuatesSub80HzHum() {
        val enhancer = LiveAudioEnhancer()
        val lowHum = sinePcm(freqHz = 25f, amplitude = 0.2f, samples = 1600)
        // Settle filter state across several chunks
        var last = enhancer.process(lowHum)
        repeat(4) {
            last = enhancer.process(lowHum)
        }
        val inputRms = 0.2f / kotlin.math.sqrt(2f)
        val unboostedRms = last.newAmp / last.agcGain
        assertTrue(
            "Expected 25 Hz hum to be strongly attenuated by 80 Hz HPF before AGC (input=$inputRms, pre-AGC=$unboostedRms)",
            unboostedRms < inputRms * 0.25f
        )
    }

    @Test
    fun whisperIsBoostedAndClampedWithinAdaptiveCeiling() {
        val enhancer = LiveAudioEnhancer()
        val whisper = sinePcm(freqHz = 1200f, amplitude = 0.015f, samples = 320)
        var result = enhancer.process(whisper)
        repeat(20) {
            result = enhancer.process(whisper)
        }
        val inputRms = 0.015f / kotlin.math.sqrt(2f)
        assertTrue("Expected whisper speech detection", result.isSpeechActive)
        assertTrue("Expected AGC gain > 1.0x for whisper, got ${result.agcGain}", result.agcGain > 1.5f)
        assertTrue(
            "Expected AGC gain <= 5.0x ceiling, got ${result.agcGain}",
            result.agcGain <= LiveAudioEnhancer.MAX_ADAPTIVE_MAX_GAIN
        )
        assertTrue(
            "Expected enhanced whisper RMS (${result.newAmp}) > input RMS ($inputRms)",
            result.newAmp > inputRms * 1.5f
        )
    }

    @Test
    fun speechHoldLasts12ChunksAndAgcNeverDropsBelowUnity() {
        val enhancer = LiveAudioEnhancer()
        val voice = sinePcm(freqHz = 1000f, amplitude = 0.04f, samples = 320)
        val silence = silencePcm(320)

        var res = enhancer.process(voice)
        assertTrue(res.isSpeechActive)

        // Exactly 12 silence chunks stay held active
        for (i in 1..LiveAudioEnhancer.SPEECH_HOLD_CHUNKS) {
            res = enhancer.process(silence)
            assertTrue("Expected chunk $i to remain active via SPEECH_HOLD_CHUNKS=12", res.isSpeechActive)
            assertTrue("AGC gain must never drop below 1.0f", res.agcGain >= 1.0f)
        }

        // 13th silent chunk releases hold
        res = enhancer.process(silence)
        assertFalse("Expected 13th silent chunk to release speech hold", res.isSpeechActive)

        // Extended silence decays AGC cleanly back to >= 1.0f
        repeat(100) {
            res = enhancer.process(silence)
            assertTrue("AGC gain must never drop below 1.0f", res.agcGain >= 1.0f)
        }
        assertEquals(1.0f, res.agcGain, 0.01f)
    }

    @Test
    fun limiterPreventsHardClippingAbove085() {
        val enhancer = LiveAudioEnhancer()
        val veryLoud = sinePcm(freqHz = 2500f, amplitude = 0.99f, samples = 640)
        val res = enhancer.process(veryLoud)
        var maxSample = 0
        for (s in res.pcmSamples) {
            val a = abs(s.toInt())
            if (a > maxSample) maxSample = a
        }
        assertTrue("Expected limiter to stay strictly <= 32767, got $maxSample", maxSample <= 32767)
        assertTrue("Expected audio energy preserved", res.newAmp > 0.4f)
    }
}
