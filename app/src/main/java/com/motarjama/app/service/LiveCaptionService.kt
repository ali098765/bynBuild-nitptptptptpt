package com.motarjama.app.service

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Color
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.motarjama.app.MainActivity
import com.motarjama.app.MotarjamaApplication
import com.motarjama.app.R
import com.motarjama.app.audio.AudioChunker
import com.motarjama.app.audio.DeviceAudioCapture
import com.motarjama.app.audio.LatencyBoundedQueue
import com.motarjama.app.audio.LiveAudioEnhancer
import com.motarjama.app.audio.SilenceGate
import com.motarjama.app.data.AppSettings
import com.motarjama.app.gemini.GeminiLiveClient
import com.motarjama.app.overlay.CaptionOverlayView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Foreground service hosting:
 * - MediaProjection + AudioPlaybackCaptureConfiguration (16 kHz, 16-bit mono PCM)
 * - Always-on, UI-hidden [LiveAudioEnhancer]
 * - Total-silence pause gate (`newAmp < 0.004f` for `> 8` chunks, instant resume at `>= 0.004f`)
 * - Optional [AudioChunker] (`0` = immediate) and [LatencyBoundedQueue] (`0 ms` = disabled)
 * - [GeminiLiveClient] (`models/gemini-3.5-live-translate-preview`)
 * - Text-only floating [CaptionOverlayView] (zero audio playback / dubbing)
 */
class LiveCaptionService : Service() {

    enum class Status {
        STOPPED,
        CONNECTING,
        ACTIVE,
        SILENCE_PAUSED,
        RECONNECTING,
        ERROR
    }

    data class ServiceUiState(
        val isRunning: Boolean = false,
        val status: Status = Status.STOPPED,
        val message: String = "جاهز للبدء",
        val touchPassThrough: Boolean = false
    )

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var settings: AppSettings
    private lateinit var notificationManager: NotificationManager

    private var mediaProjection: MediaProjection? = null
    private var mediaProjectionCallback: MediaProjection.Callback? = null
    private var audioCapture: DeviceAudioCapture? = null
    private var geminiClient: GeminiLiveClient? = null
    private var overlayView: CaptionOverlayView? = null

    private val enhancer = LiveAudioEnhancer()
    private val silenceGate = SilenceGate()
    private val chunker = AudioChunker(0)
    private val latencyQueue = LatencyBoundedQueue(0)

    private var captureJob: Job? = null
    private var settingsJob: Job? = null
    private var lastConnectionState: GeminiLiveClient.ConnectionState =
        GeminiLiveClient.ConnectionState.DISCONNECTED

    override fun onCreate() {
        super.onCreate()
        settings = (application as MotarjamaApplication).settings
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        ensureNotificationChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        mainHandler.post {
            overlayView?.refreshBoundsForOrientation()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSession()
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_CLEAR -> {
                clearCaptions()
                return START_NOT_STICKY
            }

            ACTION_TOGGLE_PASSTHROUGH -> {
                mainHandler.post {
                    overlayView?.let { overlay ->
                        overlay.setTouchPassThrough(!overlay.isTouchPassThroughEnabled())
                    }
                }
                return START_NOT_STICKY
            }

            ACTION_START -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val dataIntent = getParcelableIntentCompat(intent, EXTRA_PROJECTION_DATA)
                if (resultCode != Activity.RESULT_OK || dataIntent == null) {
                    updateUiState(false, Status.ERROR, "لم يتم منح إذن التقاط صوت الجهاز")
                    stopSelf()
                    return START_NOT_STICKY
                }
                startForegroundInternal()
                startSession(resultCode, dataIntent)
                return START_NOT_STICKY
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopSession()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startForegroundInternal() {
        val notification = buildNotification(
            statusText = "جاري تهيئة الترجمة النصية...",
            passThrough = false
        )
        val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, serviceType)
    }

    private fun startSession(resultCode: Int, dataIntent: Intent) {
        stopSession(updateToStopped = false)

        val currentConfig = settings.current()
        if (currentConfig.apiKey.isBlank()) {
            updateUiState(false, Status.ERROR, "أدخل مفتاح Gemini API في شاشة الإعدادات أولاً")
            stopSelf()
            return
        }

        enhancer.reset()
        silenceGate.reset()
        chunker.reset()
        chunker.updateTargetSize(currentConfig.audioChunkSizeBytes)
        latencyQueue.clear()
        latencyQueue.updateMaxLatencyMs(currentConfig.maxLatencyQueueMs)

        updateUiState(true, Status.CONNECTING, "جاري الاتصال بنموذج Gemini Live...")

        // Attach floating caption overlay on the main thread.
        mainHandler.post {
            val overlay = CaptionOverlayView(
                context = this@LiveCaptionService,
                initialX = currentConfig.overlayX,
                initialY = currentConfig.overlayY,
                initialWidth = currentConfig.overlayWidth,
                initialHeight = currentConfig.overlayHeight,
                initialFontSizeSp = currentConfig.captionFontSizeSp,
                initialOpacity = currentConfig.overlayOpacity,
                callbacks = object : CaptionOverlayView.Callbacks {
                    override fun onCloseRequested() {
                        stopSession()
                        stopSelf()
                    }

                    override fun onClearRequested() {
                        geminiClient?.resetTranscriptState()
                    }

                    override fun onSettingsRequested() {
                        val openIntent = Intent(this@LiveCaptionService, MainActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            putExtra(MainActivity.EXTRA_OPEN_SETTINGS, true)
                        }
                        startActivity(openIntent)
                    }

                    override fun onTouchPassThroughChanged(enabled: Boolean) {
                        val current = _uiState.value
                        _uiState.value = current.copy(touchPassThrough = enabled)
                        refreshNotification(current.message, enabled)
                    }

                    override fun onBoundsChanged(x: Int, y: Int, width: Int, height: Int) {
                        settings.setOverlayBounds(x, y, width, height)
                    }
                }
            )
            overlayView = overlay
            overlay.setStatusColor(COLOR_CONNECTING)
            overlay.show()
        }

        // Observe live setting updates so slider/appearance changes take effect immediately.
        settingsJob = serviceScope.launch {
            settings.config.collectLatest { cfg ->
                chunker.updateTargetSize(cfg.audioChunkSizeBytes)
                latencyQueue.updateMaxLatencyMs(cfg.maxLatencyQueueMs)
                mainHandler.post {
                    overlayView?.updateAppearance(cfg.captionFontSizeSp, cfg.overlayOpacity)
                }
            }
        }

        // Initialize Gemini Live WebSocket client.
        val client = GeminiLiveClient(
            apiKey = currentConfig.apiKey,
            scope = serviceScope,
            listener = object : GeminiLiveClient.Listener {
                override fun onStateChanged(
                    state: GeminiLiveClient.ConnectionState,
                    message: String?
                ) {
                    lastConnectionState = state
                    when (state) {
                        GeminiLiveClient.ConnectionState.CONNECTING -> {
                            updateUiState(true, Status.CONNECTING, "جاري الاتصال بالخادم...")
                            postOverlayDot(COLOR_CONNECTING)
                        }

                        GeminiLiveClient.ConnectionState.READY -> {
                            updateUiState(true, Status.ACTIVE, "الترجمة النصية الفورية نشطة")
                            postOverlayDot(COLOR_ACTIVE)
                        }

                        GeminiLiveClient.ConnectionState.RECONNECTING -> {
                            updateUiState(
                                true,
                                Status.RECONNECTING,
                                message ?: "إعادة الاتصال بالجلسة تلقائياً..."
                            )
                            postOverlayDot(COLOR_CONNECTING)
                        }

                        GeminiLiveClient.ConnectionState.ERROR -> {
                            updateUiState(
                                false,
                                Status.ERROR,
                                message ?: "تعذّر الاتصال بخادم Gemini"
                            )
                            postOverlayDot(COLOR_ERROR)
                            mainHandler.post {
                                stopSession(updateToStopped = false)
                                stopSelf()
                            }
                        }

                        GeminiLiveClient.ConnectionState.DISCONNECTED -> Unit
                    }
                }

                override fun onCaptionDelta(delta: String) {
                    // Strictly forward delta text only — never cumulative strings.
                    mainHandler.post {
                        overlayView?.setOutput(delta)
                    }
                }

                override fun onTurnBoundary() {
                    // Turn boundary handled cleanly inside TranscriptDeduplicator.
                }
            }
        )
        geminiClient = client
        client.connect()

        // Obtain MediaProjection and register callback (required on Android 14+).
        val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = try {
            projectionManager.getMediaProjection(resultCode, dataIntent)
        } catch (e: Exception) {
            updateUiState(false, Status.ERROR, "تعذّر بدء التقاط صوت الجهاز: ${e.message}")
            stopSession(updateToStopped = false)
            stopSelf()
            return
        }

        if (projection == null) {
            updateUiState(false, Status.ERROR, "لم يتوفر كائن MediaProjection")
            stopSession(updateToStopped = false)
            stopSelf()
            return
        }

        val callback = object : MediaProjection.Callback() {
            override fun onStop() {
                mainHandler.post {
                    stopSession()
                    stopSelf()
                }
            }
        }
        projection.registerCallback(callback, mainHandler)
        mediaProjection = projection
        mediaProjectionCallback = callback

        val capture = DeviceAudioCapture(projection)
        val prepareResult = capture.prepare()
        if (prepareResult.isFailure) {
            val errMsg = prepareResult.exceptionOrNull()?.message ?: "تعذّر تهيئة التقاط الصوت"
            updateUiState(false, Status.ERROR, errMsg)
            stopSession(updateToStopped = false)
            stopSelf()
            return
        }
        audioCapture = capture

        captureJob = serviceScope.launch {
            try {
                capture.startCaptureLoop { rawPcm ->
                    // 1. Always-on hidden DSP pipeline (HPF 80 Hz, EQ, whisper VAD, unity noise, AGC, tanh limiter)
                    val enhanced = enhancer.process(rawPcm)

                    // 2. Total-silence gate: pause when newAmp < 0.004f for > 8 consecutive chunks,
                    //    resume immediately when newAmp >= 0.004f (flushing tiny pre-roll for whispers).
                    val wasPaused = silenceGate.isPaused
                    val gatedChunks = silenceGate.filterForSend(enhanced.newAmp, enhanced.pcmBytes)
                    val nowPaused = silenceGate.isPaused

                    if (wasPaused != nowPaused && lastConnectionState == GeminiLiveClient.ConnectionState.READY) {
                        if (nowPaused) {
                            updateUiState(true, Status.SILENCE_PAUSED, "صمت — إرسال الصوت متوقف مؤقتاً")
                            postOverlayDot(COLOR_SILENCE)
                        } else {
                            updateUiState(true, Status.ACTIVE, "الترجمة النصية الفورية نشطة")
                            postOverlayDot(COLOR_ACTIVE)
                        }
                    }

                    // 3. Optional chunk size (0 = immediate) -> optional latency queue (0 ms = disabled) -> send.
                    for (gated in gatedChunks) {
                        val sizedChunks = chunker.push(gated)
                        for (sized in sizedChunks) {
                            val readyToSend = latencyQueue.enqueueAndDrain(sized)
                            for (chunk in readyToSend) {
                                geminiClient?.sendAudio(chunk)
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                if (isActiveService()) {
                    updateUiState(false, Status.ERROR, e.message ?: "توقّف التقاط الصوت")
                    mainHandler.post {
                        stopSession(updateToStopped = false)
                        stopSelf()
                    }
                }
            }
        }
    }

    private fun clearCaptions() {
        geminiClient?.resetTranscriptState()
        mainHandler.post {
            overlayView?.clearCaption()
        }
    }

    private fun stopSession(updateToStopped: Boolean = true) {
        settingsJob?.cancel()
        settingsJob = null

        captureJob?.cancel()
        captureJob = null

        audioCapture?.stop()
        audioCapture = null

        val proj = mediaProjection
        val cb = mediaProjectionCallback
        mediaProjection = null
        mediaProjectionCallback = null
        if (proj != null) {
            try {
                if (cb != null) proj.unregisterCallback(cb)
                proj.stop()
            } catch (_: Exception) {
            }
        }

        geminiClient?.disconnect()
        geminiClient = null

        chunker.reset()
        latencyQueue.clear()
        silenceGate.reset()
        enhancer.reset()

        val overlayToHide = overlayView
        overlayView = null
        if (Looper.myLooper() == Looper.getMainLooper()) {
            overlayToHide?.hide()
        } else {
            mainHandler.post { overlayToHide?.hide() }
        }

        if (updateToStopped) {
            if (_uiState.value.status != Status.ERROR) {
                updateUiState(false, Status.STOPPED, "جاهز للبدء")
            }
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        }
    }

    private fun isActiveService(): Boolean = _uiState.value.isRunning

    private fun postOverlayDot(color: Int) {
        mainHandler.post {
            overlayView?.setStatusColor(color)
        }
    }

    private fun updateUiState(isRunning: Boolean, status: Status, message: String) {
        val passThrough = if (isRunning) _uiState.value.touchPassThrough else false
        _uiState.value = ServiceUiState(
            isRunning = isRunning,
            status = status,
            message = message,
            touchPassThrough = passThrough
        )
        if (isRunning) {
            refreshNotification(message, passThrough)
        }
    }

    private fun refreshNotification(statusText: String, passThrough: Boolean) {
        notificationManager.notify(NOTIFICATION_ID, buildNotification(statusText, passThrough))
    }

    private fun buildNotification(statusText: String, passThrough: Boolean): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopPending = serviceActionPendingIntent(1, ACTION_STOP)
        val clearPending = serviceActionPendingIntent(2, ACTION_CLEAR)
        val passThroughPending = serviceActionPendingIntent(3, ACTION_TOGGLE_PASSTHROUGH)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_caption_notification)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(statusText)
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, getString(R.string.action_clear), clearPending)
            .addAction(
                0,
                getString(
                    if (passThrough) R.string.action_passthrough_off
                    else R.string.action_passthrough_on
                ),
                passThroughPending
            )
            .addAction(0, getString(R.string.action_stop), stopPending)
            .build()
    }

    private fun serviceActionPendingIntent(requestCode: Int, action: String): PendingIntent {
        val intent = Intent(this, LiveCaptionService::class.java).apply {
            this.action = action
        }
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notification_channel_desc)
                setShowBadge(false)
            }
            notificationManager.createNotificationChannel(channel)
        }
    }

    private fun getParcelableIntentCompat(intent: Intent, key: String): Intent? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(key, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(key)
        }
    }

    companion object {
        private const val CHANNEL_ID = "motarjama_live_caption"
        private const val NOTIFICATION_ID = 4101

        const val ACTION_START = "com.motarjama.app.action.START"
        const val ACTION_STOP = "com.motarjama.app.action.STOP"
        const val ACTION_CLEAR = "com.motarjama.app.action.CLEAR"
        const val ACTION_TOGGLE_PASSTHROUGH = "com.motarjama.app.action.TOGGLE_PASSTHROUGH"

        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_PROJECTION_DATA = "extra_projection_data"

        private val COLOR_ACTIVE = Color.parseColor("#22C55E")
        private val COLOR_CONNECTING = Color.parseColor("#F59E0B")
        private val COLOR_SILENCE = Color.parseColor("#64748B")
        private val COLOR_ERROR = Color.parseColor("#EF4444")

        private val _uiState = MutableStateFlow(ServiceUiState())
        val uiState: StateFlow<ServiceUiState> = _uiState.asStateFlow()

        fun startIntent(context: Context, resultCode: Int, projectionData: Intent): Intent {
            return Intent(context, LiveCaptionService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_PROJECTION_DATA, projectionData)
            }
        }

        fun stop(context: Context) {
            context.startService(
                Intent(context, LiveCaptionService::class.java).apply { action = ACTION_STOP }
            )
        }

        fun clear(context: Context) {
            context.startService(
                Intent(context, LiveCaptionService::class.java).apply { action = ACTION_CLEAR }
            )
        }

        fun togglePassThrough(context: Context) {
            context.startService(
                Intent(context, LiveCaptionService::class.java).apply {
                    action = ACTION_TOGGLE_PASSTHROUGH
                }
            )
        }
    }
}
