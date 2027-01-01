package com.motarjama.app.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class MotarjamaConfig(
    val apiKey: String = "",
    /** 0 = إرسال فوري بدون فرض حجم مخصص (مقفل) */
    val audioChunkSizeBytes: Int = DEFAULT_AUDIO_CHUNK_SIZE_BYTES,
    /** 0 = تعطيل طابور الانتظار (مقفل) */
    val maxLatencyQueueMs: Int = DEFAULT_MAX_LATENCY_QUEUE_MS,
    /** حجم الخط ثابت ومقفل على 25sp */
    val captionFontSizeSp: Float = DEFAULT_FONT_SIZE_SP,
    /** شفافية الخلفية ثابتة ومقفلة على 0% */
    val overlayOpacity: Float = DEFAULT_OVERLAY_OPACITY,
    val overlayX: Int = DEFAULT_OVERLAY_X,
    val overlayY: Int = DEFAULT_OVERLAY_Y,
    val overlayWidth: Int = DEFAULT_OVERLAY_WIDTH,
    val overlayHeight: Int = DEFAULT_OVERLAY_HEIGHT
) {
    companion object {
        const val DEFAULT_AUDIO_CHUNK_SIZE_BYTES = 0
        const val MAX_AUDIO_CHUNK_SIZE_BYTES = 6400
        const val AUDIO_CHUNK_STEP_BYTES = 320 // 10 ms @ 16 kHz, 16-bit mono

        const val DEFAULT_MAX_LATENCY_QUEUE_MS = 0
        const val MAX_LATENCY_QUEUE_MS = 1000
        const val LATENCY_QUEUE_STEP_MS = 50

        const val DEFAULT_FONT_SIZE_SP = 25f
        const val MIN_FONT_SIZE_SP = 14f
        const val MAX_FONT_SIZE_SP = 34f

        const val DEFAULT_OVERLAY_OPACITY = 0.0f
        const val DEFAULT_OVERLAY_X = -1
        const val DEFAULT_OVERLAY_Y = -1
        const val DEFAULT_OVERLAY_WIDTH = -1
        const val DEFAULT_OVERLAY_HEIGHT = -1
    }
}

class AppSettings(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _config = MutableStateFlow(load())
    val config: StateFlow<MotarjamaConfig> = _config.asStateFlow()

    private fun load(): MotarjamaConfig {
        // Hard-lock audio chunk size (0), latency queue (0), font size (25sp), and opacity (0%).
        prefs.edit()
            .putInt(KEY_AUDIO_CHUNK_SIZE_BYTES, MotarjamaConfig.DEFAULT_AUDIO_CHUNK_SIZE_BYTES)
            .putInt(KEY_MAX_LATENCY_QUEUE_MS, MotarjamaConfig.DEFAULT_MAX_LATENCY_QUEUE_MS)
            .putFloat(KEY_FONT_SIZE_SP, MotarjamaConfig.DEFAULT_FONT_SIZE_SP)
            .putFloat(KEY_OVERLAY_OPACITY, MotarjamaConfig.DEFAULT_OVERLAY_OPACITY)
            .apply()

        return MotarjamaConfig(
            apiKey = prefs.getString(KEY_API_KEY, "")?.trim().orEmpty(),
            audioChunkSizeBytes = MotarjamaConfig.DEFAULT_AUDIO_CHUNK_SIZE_BYTES,
            maxLatencyQueueMs = MotarjamaConfig.DEFAULT_MAX_LATENCY_QUEUE_MS,
            captionFontSizeSp = MotarjamaConfig.DEFAULT_FONT_SIZE_SP,
            overlayOpacity = MotarjamaConfig.DEFAULT_OVERLAY_OPACITY,
            overlayX = prefs.getInt(KEY_OVERLAY_X, MotarjamaConfig.DEFAULT_OVERLAY_X),
            overlayY = prefs.getInt(KEY_OVERLAY_Y, MotarjamaConfig.DEFAULT_OVERLAY_Y),
            overlayWidth = prefs.getInt(KEY_OVERLAY_WIDTH, MotarjamaConfig.DEFAULT_OVERLAY_WIDTH),
            overlayHeight = prefs.getInt(KEY_OVERLAY_HEIGHT, MotarjamaConfig.DEFAULT_OVERLAY_HEIGHT)
        )
    }

    fun current(): MotarjamaConfig = _config.value

    fun setApiKey(value: String) {
        val cleaned = value.trim()
        prefs.edit().putString(KEY_API_KEY, cleaned).apply()
        _config.value = _config.value.copy(apiKey = cleaned)
    }

    fun setAudioChunkSizeBytes(@Suppress("UNUSED_PARAMETER") bytes: Int) {
        // Locked at 0 (instant streaming).
    }

    fun setMaxLatencyQueueMs(@Suppress("UNUSED_PARAMETER") ms: Int) {
        // Locked at 0 ms (queue disabled).
    }

    fun setCaptionFontSizeSp(@Suppress("UNUSED_PARAMETER") sp: Float) {
        // Locked at 25sp.
    }

    fun setOverlayOpacity(@Suppress("UNUSED_PARAMETER") opacity: Float) {
        // Locked at 0% (transparent).
    }

    fun setOverlayBounds(x: Int, y: Int, width: Int, height: Int) {
        prefs.edit()
            .putInt(KEY_OVERLAY_X, x)
            .putInt(KEY_OVERLAY_Y, y)
            .putInt(KEY_OVERLAY_WIDTH, width)
            .putInt(KEY_OVERLAY_HEIGHT, height)
            .apply()
        _config.value = _config.value.copy(
            overlayX = x,
            overlayY = y,
            overlayWidth = width,
            overlayHeight = height
        )
    }

    companion object {
        private const val PREFS_NAME = "motarjama_settings"
        private const val KEY_API_KEY = "gemini_api_key"
        private const val KEY_AUDIO_CHUNK_SIZE_BYTES = "audio_chunk_size_bytes"
        private const val KEY_MAX_LATENCY_QUEUE_MS = "max_latency_queue_ms"
        private const val KEY_FONT_SIZE_SP = "caption_font_size_sp"
        private const val KEY_OVERLAY_OPACITY = "overlay_opacity"
        private const val KEY_OVERLAY_X = "overlay_x"
        private const val KEY_OVERLAY_Y = "overlay_y"
        private const val KEY_OVERLAY_WIDTH = "overlay_width"
        private const val KEY_OVERLAY_HEIGHT = "overlay_height"
    }
}
