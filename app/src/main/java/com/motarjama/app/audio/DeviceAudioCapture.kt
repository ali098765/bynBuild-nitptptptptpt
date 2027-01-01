package com.motarjama.app.audio

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.os.Process
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive

/**
 * Captures internal device playback audio (YouTube, Telegram, browser, local videos)
 * using MediaProjection + AudioPlaybackCaptureConfiguration in 16 kHz, 16-bit mono PCM.
 *
 * Reads in 20 ms frames (640 bytes) for minimum end-to-end subtitle latency while sizing
 * the AudioRecord ring buffer safely above hardware minimums to prevent overruns.
 */
class DeviceAudioCapture(
    private val mediaProjection: MediaProjection
) {
    private var audioRecord: AudioRecord? = null

    @SuppressLint("MissingPermission")
    fun prepare(): Result<Unit> = runCatching {
        val captureConfig = AudioPlaybackCaptureConfiguration.Builder(mediaProjection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .excludeUid(Process.myUid())
            .build()

        val audioFormat = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(LiveAudioEnhancer.SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()

        val minBuffer = AudioRecord.getMinBufferSize(
            LiveAudioEnhancer.SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        require(minBuffer > 0) {
            "تعذّر تهيئة حجم مخزن الصوت المؤقت (minBuffer=$minBuffer)"
        }

        // Keep internal AudioFlinger buffer safe against overruns during heavy video decoding.
        val bufferSizeBytes = maxOf(minBuffer * 2, READ_FRAME_BYTES * 10)

        val record = AudioRecord.Builder()
            .setAudioPlaybackCaptureConfig(captureConfig)
            .setAudioFormat(audioFormat)
            .setBufferSizeInBytes(bufferSizeBytes)
            .build()

        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            error("فشل تهيئة AudioRecord لالتقاط صوت الجهاز")
        }
        audioRecord = record
    }

    suspend fun startCaptureLoop(onPcmFrame: (ByteArray) -> Unit) {
        val record = audioRecord ?: error("لم تتم تهيئة التقاط الصوت")
        // Elevated priority keeps audio capture rock-steady during 4K video decoding.
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        record.startRecording()

        val readBuffer = ByteArray(READ_FRAME_BYTES)
        try {
            while (currentCoroutineContext().isActive) {
                val read = record.read(readBuffer, 0, readBuffer.size, AudioRecord.READ_BLOCKING)
                if (read > 0) {
                    val evenRead = if (read % 2 == 0) read else read - 1
                    if (evenRead >= 2) {
                        onPcmFrame(readBuffer.copyOf(evenRead))
                    }
                } else if (read == AudioRecord.ERROR_DEAD_OBJECT) {
                    error("توقّف مسار التقاط الصوت من النظام (ERROR_DEAD_OBJECT)")
                } else if (read < 0) {
                    error("خطأ في قراءة صوت الجهاز ($read)")
                }
            }
        } catch (e: CancellationException) {
            throw e
        } finally {
            stop()
        }
    }

    fun stop() {
        val record = audioRecord ?: return
        audioRecord = null
        try {
            if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                record.stop()
            }
        } catch (_: IllegalStateException) {
            // Ignore if already stopped.
        } finally {
            record.release()
        }
    }

    companion object {
        /** 20 ms at 16 kHz, 16-bit mono = 320 samples = 640 bytes (Gemini Live optimal range: 20–40 ms). */
        const val READ_FRAME_BYTES = 640
    }
}
