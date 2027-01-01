package com.motarjama.app.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Always-on, UI-hidden real-time 6-stage audio enhancement pipeline tuned for
 * film/video dialogue, whispers, and low-latency 16 kHz PCM16 speech translation.
 *
 * Stage 1: 80 Hz high-pass filter (removes hum & low electrical rumble).
 * Stage 2: Smart vocal clarity EQ (-2 dB @ 220 Hz mud cut, +4 dB @ 2.5 kHz consonant boost).
 * Stage 3: Adaptive speech/whisper detector & noise floor estimator (SPEECH_HOLD_CHUNKS = 12),
 *          assisted by a side-chain 300–3400 Hz speech-band detector so explosions/music bass
 *          never crush whisper gain.
 * Stage 4: Noise suppression strictly disabled (NOISE_SUPPRESS_GAIN = 1.0f, targetNoiseGain = 1.0f)
 *          so pauses and quiet word endings are never clipped.
 * Stage 5: Automatic whisper boost (speech-linked AGC with click-free gain ramp + 3:1 compressor
 *          above 0.55f, adaptive ceiling 1.8x–5.0x driven by speech loudness, gently decaying back
 *          to 1.0f in silence and never below 1.0f).
 * Stage 6: Soft tanh limiter above 0.85f to prevent clipping/distortion.
 */
class LiveAudioEnhancer(
    private val sampleRate: Int = SAMPLE_RATE
) {
    data class EnhancedAudio(
        val pcmBytes: ByteArray,
        val pcmSamples: ShortArray,
        val newAmp: Float,
        val isSpeechActive: Boolean,
        val agcGain: Float,
        val adaptiveMaxGain: Float,
        val noiseFloor: Float
    )

    // Stage 1: 80 Hz 2nd-order Butterworth high-pass filter
    private val highPass80Hz = BiquadFilter.highPass(sampleRate.toFloat(), HIGH_PASS_HZ, 0.70710678f)

    // Stage 2: Smart vocal clarity EQ
    private val eqMudCut220Hz = BiquadFilter.peaking(sampleRate.toFloat(), EQ_MUD_CUT_HZ, EQ_MUD_CUT_DB, 1.2f)
    private val eqClarityBoost2500Hz = BiquadFilter.peaking(sampleRate.toFloat(), EQ_CLARITY_BOOST_HZ, EQ_CLARITY_BOOST_DB, 1.0f)

    // Side-chain speech-band filters (300–3400 Hz) used strictly for Stage 3 VAD/loudness tracking
    private val sidechainHighPass = BiquadFilter.highPass(sampleRate.toFloat(), 300f, 0.70710678f)
    private val sidechainLowPass = BiquadFilter.lowPass(sampleRate.toFloat(), 3400f, 0.70710678f)

    // Stage 3 & 5 adaptive state
    private var noiseFloor = INITIAL_NOISE_FLOOR
    private var speechHoldRemaining = 0
    private var videoLoudness = INITIAL_VIDEO_LOUDNESS
    private var agcGain = MIN_AGC_GAIN
    private var adaptiveMaxGain = MAX_ADAPTIVE_MAX_GAIN

    fun reset() {
        highPass80Hz.reset()
        eqMudCut220Hz.reset()
        eqClarityBoost2500Hz.reset()
        sidechainHighPass.reset()
        sidechainLowPass.reset()
        noiseFloor = INITIAL_NOISE_FLOOR
        speechHoldRemaining = 0
        videoLoudness = INITIAL_VIDEO_LOUDNESS
        agcGain = MIN_AGC_GAIN
        adaptiveMaxGain = MAX_ADAPTIVE_MAX_GAIN
    }

    fun process(pcmBytes: ByteArray): EnhancedAudio {
        val sampleCount = pcmBytes.size / 2
        if (sampleCount <= 0) {
            return EnhancedAudio(
                pcmBytes = ByteArray(0),
                pcmSamples = ShortArray(0),
                newAmp = 0f,
                isSpeechActive = speechHoldRemaining > 0,
                agcGain = agcGain,
                adaptiveMaxGain = adaptiveMaxGain,
                noiseFloor = noiseFloor
            )
        }

        val samples = FloatArray(sampleCount)
        var sumSqFull = 0.0
        var sumSqBand = 0.0

        for (i in 0 until sampleCount) {
            val lo = pcmBytes[i * 2].toInt() and 0xFF
            val hi = pcmBytes[i * 2 + 1].toInt()
            val pcmShort = ((hi shl 8) or lo).toShort()
            var x = pcmShort / 32768.0f

            // Stage 1: High-pass filter at 80 Hz
            x = highPass80Hz.process(x)

            // Stage 2: Vocal clarity EQ (-2 dB @ 220 Hz, +4 dB @ 2.5 kHz)
            x = eqMudCut220Hz.process(x)
            x = eqClarityBoost2500Hz.process(x)

            samples[i] = x
            sumSqFull += (x * x).toDouble()

            // Side-chain speech-band energy for resilient film dialogue / whisper detection
            val band = sidechainLowPass.process(sidechainHighPass.process(x))
            sumSqBand += (band * band).toDouble()
        }

        val preRms = sqrt(sumSqFull / sampleCount).toFloat()
        val bandRms = sqrt(sumSqBand / sampleCount).toFloat()
        val detectionEnergy = maxOf(bandRms, preRms * 0.75f)

        // Stage 3: Adaptive speech/whisper detector and noise floor estimator
        val wasHolding = speechHoldRemaining > 0
        if (detectionEnergy < noiseFloor) {
            noiseFloor = (noiseFloor * 0.85f + detectionEnergy * 0.15f)
                .coerceIn(MIN_NOISE_FLOOR, MAX_NOISE_FLOOR)
        } else if (!wasHolding && detectionEnergy < noiseFloor * 2.2f) {
            noiseFloor = (noiseFloor * 0.985f + detectionEnergy * 0.015f)
                .coerceIn(MIN_NOISE_FLOOR, MAX_NOISE_FLOOR)
        }

        val speechThreshold = maxOf(noiseFloor * 1.6f, MIN_SPEECH_DETECT_RMS)
        val isSpeechActive: Boolean
        if (detectionEnergy >= speechThreshold) {
            speechHoldRemaining = SPEECH_HOLD_CHUNKS
            isSpeechActive = true
        } else if (speechHoldRemaining > 0) {
            speechHoldRemaining--
            isSpeechActive = true
        } else {
            isSpeechActive = false
        }

        // Stage 4: Noise suppression strictly disabled (never clip pauses or word endings)
        val targetNoiseGain = 1.0f
        val noiseGain = NOISE_SUPPRESS_GAIN * targetNoiseGain

        // Stage 5: Automatic whisper boost (speech-linked AGC + 3:1 compressor above 0.55f)
        if (isSpeechActive && detectionEnergy > MIN_SPEECH_DETECT_RMS * 0.6f) {
            val loudnessAlpha = if (detectionEnergy > videoLoudness) 0.09f else 0.04f
            videoLoudness = (videoLoudness + (detectionEnergy - videoLoudness) * loudnessAlpha)
                .coerceIn(0.005f, 0.5f)
        }

        val normalizedLoudness = ((videoLoudness - QUIET_VIDEO_RMS) / (LOUD_VIDEO_RMS - QUIET_VIDEO_RMS))
            .coerceIn(0f, 1f)
        adaptiveMaxGain = MAX_ADAPTIVE_MAX_GAIN -
            normalizedLoudness * (MAX_ADAPTIVE_MAX_GAIN - MIN_ADAPTIVE_MAX_GAIN)

        val startAgcGain = agcGain
        val targetAgcGain = if (isSpeechActive && preRms > MIN_AGC_INPUT_RMS) {
            // Blend speech-band RMS and broadband RMS so whispers get lifted while loud music stays tamed
            val levelForAgc = maxOf(preRms, bandRms)
            val desired = (TARGET_SPEECH_RMS / levelForAgc).coerceIn(MIN_AGC_GAIN, adaptiveMaxGain)
            val alpha = if (desired < agcGain) AGC_ATTACK_ALPHA else AGC_BOOST_ALPHA
            (agcGain + (desired - agcGain) * alpha).coerceIn(MIN_AGC_GAIN, adaptiveMaxGain)
        } else {
            // Gently relax toward 1.0f during silence; never drop below 1.0f
            (agcGain + (MIN_AGC_GAIN - agcGain) * AGC_SILENCE_RELEASE_ALPHA)
                .coerceAtLeast(MIN_AGC_GAIN)
        }
        agcGain = targetAgcGain.coerceAtLeast(MIN_AGC_GAIN)

        val outBytes = ByteArray(sampleCount * 2)
        val outSamples = ShortArray(sampleCount)
        var sumSqOut = 0.0
        val invCount = 1.0f / sampleCount

        for (i in 0 until sampleCount) {
            // Smooth per-sample gain interpolation to prevent zipper noise / clicks on whisper lift
            val interpGain = startAgcGain + (agcGain - startAgcGain) * (i * invCount)

            // Apply Stage 4 unity noise gain (1.0f) + Stage 5 AGC gain
            var y = samples[i] * noiseGain * interpGain

            // Stage 5: 3:1 compressor above 0.55f
            val absComp = abs(y)
            if (absComp > COMPRESSOR_THRESHOLD) {
                y = sign(y) * (COMPRESSOR_THRESHOLD + (absComp - COMPRESSOR_THRESHOLD) / COMPRESSOR_RATIO)
            }

            // Stage 6: Soft tanh limiter above 0.85f
            val absLim = abs(y)
            if (absLim > LIMITER_THRESHOLD) {
                val headroom = 1.0f - LIMITER_THRESHOLD
                val compressed = tanh(((absLim - LIMITER_THRESHOLD) / headroom).toDouble()).toFloat()
                y = sign(y) * (LIMITER_THRESHOLD + headroom * compressed)
            }

            y = y.coerceIn(-1.0f, 1.0f)
            sumSqOut += (y * y).toDouble()

            val s = (y * 32767.0f).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            outSamples[i] = s
            outBytes[i * 2] = (s.toInt() and 0xFF).toByte()
            outBytes[i * 2 + 1] = ((s.toInt() ushr 8) and 0xFF).toByte()
        }

        val newAmp = sqrt(sumSqOut / sampleCount).toFloat()
        return EnhancedAudio(
            pcmBytes = outBytes,
            pcmSamples = outSamples,
            newAmp = newAmp,
            isSpeechActive = isSpeechActive,
            agcGain = agcGain,
            adaptiveMaxGain = adaptiveMaxGain,
            noiseFloor = noiseFloor
        )
    }

    /** Direct Form II Transposed 2nd-order biquad filter. */
    class BiquadFilter private constructor(
        private val b0: Float,
        private val b1: Float,
        private val b2: Float,
        private val a1: Float,
        private val a2: Float
    ) {
        private var z1 = 0f
        private var z2 = 0f

        fun process(input: Float): Float {
            val out = b0 * input + z1
            z1 = b1 * input - a1 * out + z2
            z2 = b2 * input - a2 * out
            return out
        }

        fun reset() {
            z1 = 0f
            z2 = 0f
        }

        companion object {
            fun highPass(sampleRate: Float, freqHz: Float, q: Float): BiquadFilter {
                val w0 = (2.0 * PI * freqHz / sampleRate)
                val cosW0 = cos(w0)
                val alpha = sin(w0) / (2.0 * q)
                val b0 = (1.0 + cosW0) / 2.0
                val b1 = -(1.0 + cosW0)
                val b2 = (1.0 + cosW0) / 2.0
                val a0 = 1.0 + alpha
                val a1 = -2.0 * cosW0
                val a2 = 1.0 - alpha
                return BiquadFilter(
                    (b0 / a0).toFloat(),
                    (b1 / a0).toFloat(),
                    (b2 / a0).toFloat(),
                    (a1 / a0).toFloat(),
                    (a2 / a0).toFloat()
                )
            }

            fun lowPass(sampleRate: Float, freqHz: Float, q: Float): BiquadFilter {
                val w0 = (2.0 * PI * freqHz / sampleRate)
                val cosW0 = cos(w0)
                val alpha = sin(w0) / (2.0 * q)
                val b0 = (1.0 - cosW0) / 2.0
                val b1 = 1.0 - cosW0
                val b2 = (1.0 - cosW0) / 2.0
                val a0 = 1.0 + alpha
                val a1 = -2.0 * cosW0
                val a2 = 1.0 - alpha
                return BiquadFilter(
                    (b0 / a0).toFloat(),
                    (b1 / a0).toFloat(),
                    (b2 / a0).toFloat(),
                    (a1 / a0).toFloat(),
                    (a2 / a0).toFloat()
                )
            }

            fun peaking(sampleRate: Float, freqHz: Float, gainDb: Float, q: Float): BiquadFilter {
                val a = 10.0.pow(gainDb / 40.0)
                val w0 = (2.0 * PI * freqHz / sampleRate)
                val cosW0 = cos(w0)
                val alpha = sin(w0) / (2.0 * q)
                val b0 = 1.0 + alpha * a
                val b1 = -2.0 * cosW0
                val b2 = 1.0 - alpha * a
                val a0 = 1.0 + alpha / a
                val a1 = -2.0 * cosW0
                val a2 = 1.0 - alpha / a
                return BiquadFilter(
                    (b0 / a0).toFloat(),
                    (b1 / a0).toFloat(),
                    (b2 / a0).toFloat(),
                    (a1 / a0).toFloat(),
                    (a2 / a0).toFloat()
                )
            }
        }
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val HIGH_PASS_HZ = 80f
        const val EQ_MUD_CUT_HZ = 220f
        const val EQ_MUD_CUT_DB = -2.0f
        const val EQ_CLARITY_BOOST_HZ = 2500f
        const val EQ_CLARITY_BOOST_DB = 4.0f
        const val SPEECH_HOLD_CHUNKS = 12
        const val NOISE_SUPPRESS_GAIN = 1.0f

        const val MIN_AGC_GAIN = 1.0f
        const val MIN_ADAPTIVE_MAX_GAIN = 1.8f
        const val MAX_ADAPTIVE_MAX_GAIN = 5.0f
        const val COMPRESSOR_THRESHOLD = 0.55f
        const val COMPRESSOR_RATIO = 3.0f
        const val LIMITER_THRESHOLD = 0.85f

        private const val TARGET_SPEECH_RMS = 0.18f
        private const val MIN_AGC_INPUT_RMS = 0.0008f
        private const val QUIET_VIDEO_RMS = 0.03f
        private const val LOUD_VIDEO_RMS = 0.28f
        private const val INITIAL_VIDEO_LOUDNESS = 0.06f
        private const val INITIAL_NOISE_FLOOR = 0.002f
        private const val MIN_NOISE_FLOOR = 0.0002f
        private const val MAX_NOISE_FLOOR = 0.04f
        private const val MIN_SPEECH_DETECT_RMS = 0.0022f

        private const val AGC_ATTACK_ALPHA = 0.35f
        private const val AGC_BOOST_ALPHA = 0.18f
        private const val AGC_SILENCE_RELEASE_ALPHA = 0.08f
    }
}
