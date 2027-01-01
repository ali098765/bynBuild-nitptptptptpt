package com.motarjama.app.gemini

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

object GeminiProtocol {
    const val MODEL_ID = "models/gemini-3.5-live-translate-preview"
    const val MODEL_DISPLAY_NAME = "Gemini 3.5 Live Translate (Preview)"
    const val DEFAULT_LANGUAGE_TAG = "ar-STANDARD"
    const val TARGET_LANGUAGE_CODE = "ar"
    const val INPUT_AUDIO_MIME_TYPE = "audio/pcm;rate=16000"

    const val SYSTEM_INSTRUCTION =
        "Translate every spoken sentence completely and faithfully without summarizing or cutting off mid-sentence. During silence or no speech, stay silent and never repeat previous text. Use simplified Modern Standard Arabic (Netflix subtitle style); strictly avoid Egyptian or other regional dialects."

    private const val WS_BASE_URL =
        "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"

    fun buildWebSocketUrl(apiKey: String): String {
        val encodedKey = URLEncoder.encode(apiKey.trim(), StandardCharsets.UTF_8.name())
        return "$WS_BASE_URL?key=$encodedKey"
    }

    /**
     * Builds the initial `BidiGenerateContent` setup JSON message.
     *
     * When [includeAdvancedLiveOptions] is true, adds server-side whisper-sensitive VAD
     * (`realtimeInputConfig.automaticActivityDetection`) and `contextWindowCompression`
     * so long movies never hit session context limits and soft film dialogue is never clipped.
     * If the preview endpoint rejects those optional fields before `setupComplete`, the client
     * retries cleanly with [includeAdvancedLiveOptions] = false.
     *
     * Note: `sessionResumption` never emits `handle: null`. It emits `{}` on fresh sessions,
     * or `{"handle": "<token>"}` only when reconnecting with a valid resumable handle.
     */
    fun buildSetupMessage(
        resumptionHandle: String? = null,
        includeAdvancedLiveOptions: Boolean = true
    ): String {
        val translationConfig = JSONObject()
            .put("targetLanguageCode", TARGET_LANGUAGE_CODE)
            .put("echoTargetLanguage", true)

        val generationConfig = JSONObject()
            .put("responseModalities", JSONArray().put("AUDIO"))
            .put("translationConfig", translationConfig)

        val systemInstruction = JSONObject().put(
            "parts",
            JSONArray().put(JSONObject().put("text", SYSTEM_INSTRUCTION))
        )

        val sessionResumption = JSONObject()
        if (!resumptionHandle.isNullOrBlank()) {
            sessionResumption.put("handle", resumptionHandle)
        }

        val setup = JSONObject()
            .put("model", MODEL_ID)
            .put("generationConfig", generationConfig)
            .put("inputAudioTranscription", JSONObject())
            .put("outputAudioTranscription", JSONObject())
            .put("sessionResumption", sessionResumption)
            .put("systemInstruction", systemInstruction)

        if (includeAdvancedLiveOptions) {
            // Tuned for movies/films: fast whisper start detection, patient mid-sentence pauses,
            // and 300 ms pre-speech lookback to avoid clipping soft opening consonants.
            val automaticActivityDetection = JSONObject()
                .put("disabled", false)
                .put("startOfSpeechSensitivity", "START_SENSITIVITY_HIGH")
                .put("endOfSpeechSensitivity", "END_SENSITIVITY_LOW")
                .put("prefixPaddingMs", 300)
                .put("silenceDurationMs", 600)

            setup.put(
                "realtimeInputConfig",
                JSONObject().put("automaticActivityDetection", automaticActivityDetection)
            )

            // Sliding window compression allows continuous multi-hour movie translation.
            setup.put(
                "contextWindowCompression",
                JSONObject().put("slidingWindow", JSONObject())
            )
        }

        return JSONObject().put("setup", setup).toString()
    }

    /** Builds the real-time PCM16 16 kHz audio input message using the non-deprecated `audio` field. */
    fun buildAudioInputMessage(base64Pcm: String): String {
        val audio = JSONObject()
            .put("mimeType", INPUT_AUDIO_MIME_TYPE)
            .put("data", base64Pcm)
        return JSONObject()
            .put("realtimeInput", JSONObject().put("audio", audio))
            .toString()
    }

    sealed class ServerEvent {
        data object SetupComplete : ServerEvent()
        data class OutputTranscription(val text: String, val isFinished: Boolean) : ServerEvent()
        data class ModelTextFallback(val text: String) : ServerEvent()
        data object TurnComplete : ServerEvent()
        data object Interrupted : ServerEvent()
        data class SessionResumptionUpdate(val resumable: Boolean, val newHandle: String?) : ServerEvent()
        data class GoAway(val timeLeft: String?) : ServerEvent()
        data class ApiError(val code: Int?, val message: String) : ServerEvent()
        data object Ignored : ServerEvent()
    }

    /**
     * Parses incoming WebSocket JSON messages.
     * Any `inlineData` audio bytes from the model are intentionally ignored (text-only overlay app).
     */
    fun parseServerMessage(rawJson: String): ServerEvent {
        val root = try {
            JSONObject(rawJson)
        } catch (_: Exception) {
            return ServerEvent.Ignored
        }

        root.optJSONObject("error")?.let { err ->
            val code = if (err.has("code") && !err.isNull("code")) err.optInt("code") else null
            val message = err.optString("message").ifBlank { "خطأ غير معروف من خادم Gemini" }
            return ServerEvent.ApiError(code, message)
        }

        if (root.has("setupComplete")) {
            return ServerEvent.SetupComplete
        }

        root.optJSONObject("sessionResumptionUpdate")?.let { upd ->
            val resumable = upd.optBoolean("resumable", false)
            val newHandle = if (upd.has("newHandle") && !upd.isNull("newHandle")) {
                upd.optString("newHandle").takeIf { it.isNotBlank() }
            } else {
                null
            }
            return ServerEvent.SessionResumptionUpdate(resumable, newHandle)
        }

        root.optJSONObject("goAway")?.let { goAway ->
            val timeLeft = goAway.optString("timeLeft").takeIf { it.isNotBlank() }
            return ServerEvent.GoAway(timeLeft)
        }

        val serverContent = root.optJSONObject("serverContent") ?: return ServerEvent.Ignored

        val outputTranscription = serverContent.optJSONObject("outputTranscription")
            ?: serverContent.optJSONObject("outputAudioTranscription")
        if (outputTranscription != null) {
            val text = outputTranscription.optString("text", "")
            val finished = outputTranscription.optBoolean("finished", false)
            if (text.isNotEmpty() || finished) {
                return ServerEvent.OutputTranscription(text, finished)
            }
        }

        if (serverContent.optBoolean("interrupted", false)) {
            return ServerEvent.Interrupted
        }

        if (serverContent.optBoolean("turnComplete", false)) {
            return ServerEvent.TurnComplete
        }

        // Fallback only if text parts are emitted directly; ignore all inlineData audio chunks.
        val modelTurn = serverContent.optJSONObject("modelTurn")
        val parts = modelTurn?.optJSONArray("parts")
        if (parts != null) {
            val sb = StringBuilder()
            for (i in 0 until parts.length()) {
                val part = parts.optJSONObject(i) ?: continue
                if (part.optBoolean("thought", false)) continue
                if (part.has("text") && !part.isNull("text")) {
                    val t = part.optString("text", "")
                    if (t.isNotEmpty()) sb.append(t)
                }
            }
            if (sb.isNotEmpty()) {
                return ServerEvent.ModelTextFallback(sb.toString())
            }
        }

        return ServerEvent.Ignored
    }
}
