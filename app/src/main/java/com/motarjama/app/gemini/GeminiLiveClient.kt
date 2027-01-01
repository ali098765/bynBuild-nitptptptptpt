package com.motarjama.app.gemini

import android.util.Base64
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.net.InetAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.SocketFactory

/**
 * Low-latency Gemini Live WebSocket client (`BidiGenerateContent`) locked to
 * `models/gemini-3.5-live-translate-preview`.
 *
 * Key film-translation optimizations:
 * - Custom `TCP_NODELAY` socket factory so 20 ms PCM WebSocket frames leave immediately.
 * - Automatic `sessionResumption` handle tracking and seamless reconnect on `goAway` or drop.
 * - Small reconnect PCM ring buffer so words spoken during a brief rollover are not lost.
 * - Automatic fallback to minimal core setup if a preview backend rejects optional VAD/compression fields.
 * - Strictly text-only output: ignores all returned `inlineData` audio bytes and emits deltas only.
 */
class GeminiLiveClient(
    private val apiKey: String,
    private val scope: CoroutineScope,
    private val listener: Listener
) {
    enum class ConnectionState {
        DISCONNECTED,
        CONNECTING,
        READY,
        RECONNECTING,
        ERROR
    }

    interface Listener {
        fun onStateChanged(state: ConnectionState, message: String? = null)
        fun onCaptionDelta(delta: String)
        fun onTurnBoundary()
    }

    private val deduplicator = TranscriptDeduplicator()
    private val client: OkHttpClient = OkHttpClient.Builder()
        .socketFactory(TcpNoDelaySocketFactory())
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS) // Required for persistent WebSockets
        .writeTimeout(15, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var webSocket: WebSocket? = null

    @Volatile
    private var readyForAudio = false

    @Volatile
    private var closedByUser = false

    @Volatile
    private var useAdvancedLiveOptions = true

    @Volatile
    private var setupCompletedOnce = false

    @Volatile
    private var savedResumptionHandle: String? = null

    private var reconnectAttempt = 0
    private var reconnectJob: Job? = null
    private val reconnectLock = Any()
    private val reconnectBuffer = ArrayDeque<ByteArray>(MAX_RECONNECT_BUFFER_CHUNKS)
    private val connecting = AtomicBoolean(false)

    fun connect() {
        closedByUser = false
        reconnectAttempt = 0
        deduplicator.resetAll()
        openSocket(isReconnect = false)
    }

    fun disconnect() {
        closedByUser = true
        readyForAudio = false
        reconnectJob?.cancel()
        reconnectJob = null
        synchronized(reconnectLock) {
            reconnectBuffer.clear()
        }
        val socket = webSocket
        webSocket = null
        socket?.close(1000, "Client stopped")
        listener.onStateChanged(ConnectionState.DISCONNECTED)
    }

    fun resetTranscriptState() {
        deduplicator.resetAll()
    }

    fun sendAudio(pcmBytes: ByteArray) {
        if (closedByUser || pcmBytes.isEmpty()) return
        val socket = webSocket
        if (!readyForAudio || socket == null) {
            // Buffer a tiny tail during brief reconnects so film words are preserved.
            if (setupCompletedOnce) {
                synchronized(reconnectLock) {
                    if (reconnectBuffer.size >= MAX_RECONNECT_BUFFER_CHUNKS) {
                        reconnectBuffer.removeFirst()
                    }
                    reconnectBuffer.addLast(pcmBytes.copyOf())
                }
            }
            return
        }

        val base64 = Base64.encodeToString(pcmBytes, Base64.NO_WRAP)
        val payload = GeminiProtocol.buildAudioInputMessage(base64)
        socket.send(payload)
    }

    private fun openSocket(isReconnect: Boolean) {
        if (closedByUser) return
        if (!connecting.compareAndSet(false, true)) return

        readyForAudio = false
        listener.onStateChanged(
            if (isReconnect) ConnectionState.RECONNECTING else ConnectionState.CONNECTING
        )

        val url = GeminiProtocol.buildWebSocketUrl(apiKey)
        val request = Request.Builder().url(url).build()

        var receivedSetupCompleteInThisSocket = false

        webSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                connecting.set(false)
                val setupJson = GeminiProtocol.buildSetupMessage(
                    resumptionHandle = savedResumptionHandle,
                    includeAdvancedLiveOptions = useAdvancedLiveOptions
                )
                ws.send(setupJson)
            }

            override fun onMessage(ws: WebSocket, text: String) {
                handleServerJson(ws, text) {
                    receivedSetupCompleteInThisSocket = true
                }
            }

            override fun onMessage(ws: WebSocket, bytes: ByteString) {
                val text = bytes.string(StandardCharsets.UTF_8)
                handleServerJson(ws, text) {
                    receivedSetupCompleteInThisSocket = true
                }
            }

            override fun onClosing(ws: WebSocket, code: Int, reason: String) {
                ws.close(code, reason)
            }

            override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                connecting.set(false)
                if (webSocket === ws) {
                    webSocket = null
                }
                readyForAudio = false
                if (closedByUser) return

                // Auth/billing error: never spin reconnect loop.
                if (isFatalAuthError(code, reason)) {
                    listener.onStateChanged(
                        ConnectionState.ERROR,
                        "مفتاح Gemini API غير صالح أو غير مصرح به: $reason"
                    )
                    return
                }

                // If the preview backend rejected optional setup fields on the initial connect,
                // retry immediately once with the strict minimal setup schema.
                if (!setupCompletedOnce && !receivedSetupCompleteInThisSocket && useAdvancedLiveOptions && code == 1007) {
                    Log.w(TAG, "Advanced setup fields rejected ($reason); retrying with core setup.")
                    useAdvancedLiveOptions = false
                    scheduleReconnect(immediate = true)
                    return
                }

                // If a stale resumption handle was rejected before setupComplete, clear and reconnect.
                if (setupCompletedOnce && !receivedSetupCompleteInThisSocket && savedResumptionHandle != null && code == 1007) {
                    savedResumptionHandle = null
                    scheduleReconnect(immediate = true)
                    return
                }

                scheduleReconnect(immediate = false)
            }

            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                connecting.set(false)
                if (webSocket === ws) {
                    webSocket = null
                }
                readyForAudio = false
                if (closedByUser) return

                val httpCode = response?.code
                if (httpCode == 401 || httpCode == 403 || httpCode == 400) {
                    listener.onStateChanged(
                        ConnectionState.ERROR,
                        "تعذّر المصادقة مع Gemini ($httpCode): تحقّق من مفتاح API"
                    )
                    return
                }

                Log.w(TAG, "WebSocket failure (http=$httpCode): ${t.message}")
                scheduleReconnect(immediate = false)
            }
        })
    }

    private fun handleServerJson(
        ws: WebSocket,
        rawJson: String,
        markSetupComplete: () -> Unit
    ) {
        when (val event = GeminiProtocol.parseServerMessage(rawJson)) {
            GeminiProtocol.ServerEvent.SetupComplete -> {
                markSetupComplete()
                setupCompletedOnce = true
                reconnectAttempt = 0
                readyForAudio = true
                listener.onStateChanged(ConnectionState.READY)
                flushReconnectBuffer(ws)
            }

            is GeminiProtocol.ServerEvent.OutputTranscription -> {
                val delta = deduplicator.processIncoming(event.text, event.isFinished)
                if (delta.isNotEmpty()) {
                    listener.onCaptionDelta(delta)
                }
                if (event.isFinished) {
                    listener.onTurnBoundary()
                }
            }

            is GeminiProtocol.ServerEvent.ModelTextFallback -> {
                val delta = deduplicator.processIncoming(event.text, isFinished = false)
                if (delta.isNotEmpty()) {
                    listener.onCaptionDelta(delta)
                }
            }

            GeminiProtocol.ServerEvent.TurnComplete,
            GeminiProtocol.ServerEvent.Interrupted -> {
                deduplicator.onTurnComplete()
                listener.onTurnBoundary()
            }

            is GeminiProtocol.ServerEvent.SessionResumptionUpdate -> {
                if (event.resumable && !event.newHandle.isNullOrBlank()) {
                    savedResumptionHandle = event.newHandle
                }
            }

            is GeminiProtocol.ServerEvent.GoAway -> {
                Log.i(TAG, "Server requested GoAway (timeLeft=${event.timeLeft}); rotating socket cleanly.")
                readyForAudio = false
                ws.close(1000, "Rotating session")
                scheduleReconnect(immediate = true)
            }

            is GeminiProtocol.ServerEvent.ApiError -> {
                Log.e(TAG, "Gemini API error ${event.code}: ${event.message}")
                if (event.code == 401 || event.code == 403) {
                    closedByUser = true
                    listener.onStateChanged(ConnectionState.ERROR, event.message)
                } else {
                    listener.onStateChanged(ConnectionState.RECONNECTING, event.message)
                }
            }

            GeminiProtocol.ServerEvent.Ignored -> Unit
        }
    }

    private fun flushReconnectBuffer(ws: WebSocket) {
        val pending = synchronized(reconnectLock) {
            if (reconnectBuffer.isEmpty()) {
                emptyList()
            } else {
                val list = ArrayList<ByteArray>(reconnectBuffer.size)
                while (reconnectBuffer.isNotEmpty()) {
                    list.add(reconnectBuffer.removeFirst())
                }
                list
            }
        }
        for (chunk in pending) {
            val base64 = Base64.encodeToString(chunk, Base64.NO_WRAP)
            ws.send(GeminiProtocol.buildAudioInputMessage(base64))
        }
    }

    private fun scheduleReconnect(immediate: Boolean) {
        if (closedByUser) return
        reconnectJob?.cancel()
        val delayMs = if (immediate) {
            150L
        } else {
            val exp = (1000L * (1L shl reconnectAttempt.coerceAtMost(4)))
            reconnectAttempt++
            exp.coerceAtMost(MAX_RECONNECT_BACKOFF_MS)
        }
        listener.onStateChanged(ConnectionState.RECONNECTING)
        reconnectJob = scope.launch {
            delay(delayMs)
            if (!closedByUser) {
                openSocket(isReconnect = true)
            }
        }
    }

    private fun isFatalAuthError(code: Int, reason: String): Boolean {
        if (code == 1008) return true
        val lower = reason.lowercase()
        return lower.contains("api key") || lower.contains("unauthenticated") || lower.contains("permission")
    }

    /** Ensures TCP_NODELAY is enabled on every WebSocket TCP connection for lowest audio latency. */
    private class TcpNoDelaySocketFactory : SocketFactory() {
        private val delegate = getDefault()

        private fun configure(socket: Socket): Socket {
            try {
                socket.tcpNoDelay = true
            } catch (_: Exception) {
                // Best-effort tuning.
            }
            return socket
        }

        override fun createSocket(): Socket = configure(delegate.createSocket())

        override fun createSocket(host: String, port: Int): Socket =
            configure(delegate.createSocket(host, port))

        override fun createSocket(
            host: String,
            port: Int,
            localHost: InetAddress,
            localPort: Int
        ): Socket = configure(delegate.createSocket(host, port, localHost, localPort))

        override fun createSocket(host: InetAddress, port: Int): Socket =
            configure(delegate.createSocket(host, port))

        override fun createSocket(
            address: InetAddress,
            port: Int,
            localAddress: InetAddress,
            localPort: Int
        ): Socket = configure(delegate.createSocket(address, port, localAddress, localPort))
    }

    companion object {
        private const val TAG = "GeminiLiveClient"
        private const val MAX_RECONNECT_BACKOFF_MS = 15_000L
        private const val MAX_RECONNECT_BUFFER_CHUNKS = 20 // ~400 ms @ 20 ms chunks
    }
}
