package com.livetrans.social.ocr

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.livetrans.social.data.AndroidKeystoreSecretStore
import com.livetrans.social.data.SettingsRepository
import com.livetrans.social.data.settingsDataStore
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Pure state machine governing MediaProjection capture status, OCR toggle reset,
 * and hardware cleanup upon denial or system revocation.
 */
class ScreenCaptureStateController(
    private val onDisableOcrToggle: suspend () -> Unit,
    private val onReleaseHardware: () -> Unit
) {
    private val _isCapturing = MutableStateFlow(false)
    val isCapturing: StateFlow<Boolean> = _isCapturing.asStateFlow()

    fun onPermissionGranted() {
        _isCapturing.value = true
    }

    suspend fun onPermissionDenied() {
        resetAndCleanup()
    }

    suspend fun onProjectionRevoked() {
        resetAndCleanup()
    }

    fun onCaptureStopped() {
        _isCapturing.value = false
        onReleaseHardware()
    }

    private suspend fun resetAndCleanup() {
        _isCapturing.value = false
        var firstError: Throwable? = null
        try {
            onDisableOcrToggle()
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            firstError = t
        }
        try {
            onReleaseHardware()
        } catch (t: Throwable) {
            if (firstError == null) firstError = t
        }
        if (firstError != null) {
            throw firstError
        }
    }
}

/**
 * Process-wide bridge allowing UI/pipeline layers to start/stop opt-in screen capture,
 * observe capture state, and request single-frame bitmaps without leaking the Service.
 */
object ScreenCaptureBridge {

    internal val bridgeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val lock = Any()

    @Volatile
    private var serviceRef: WeakReference<ScreenCaptureForegroundService>? = null

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var disableOcrToggleHandler: (suspend () -> Unit)? = null

    val controller: ScreenCaptureStateController = ScreenCaptureStateController(
        onDisableOcrToggle = {
            val handler = disableOcrToggleHandler
            if (handler != null) {
                handler()
            } else {
                appContext?.let { ctx ->
                    SettingsRepository(ctx.settingsDataStore, AndroidKeystoreSecretStore(ctx))
                        .setImageOcrEnabled(false)
                }
            }
        },
        onReleaseHardware = {
            serviceRef?.get()?.releaseHardwareAndStop()
        }
    )

    val isCapturing: StateFlow<Boolean> = controller.isCapturing

    fun setOnDisableOcrToggle(handler: (suspend () -> Unit)?) {
        disableOcrToggleHandler = handler
    }

    fun startCapture(context: Context, resultCode: Int, resultData: Intent) {
        val appCtx = context.applicationContext
        appContext = appCtx
        val intent = ScreenCaptureForegroundService.createStartIntent(appCtx, resultCode, resultData)
        ContextCompat.startForegroundService(appCtx, intent)
    }

    fun stopCapture(context: Context) {
        val appCtx = context.applicationContext
        appContext = appCtx
        controller.onCaptureStopped()
        appCtx.stopService(Intent(appCtx, ScreenCaptureForegroundService::class.java))
    }

    suspend fun onPermissionDenied() {
        controller.onPermissionDenied()
    }

    suspend fun captureCurrentFrame(timeoutMs: Long = DEFAULT_FRAME_TIMEOUT_MS): Bitmap? {
        if (!controller.isCapturing.value) return null
        val service = serviceRef?.get() ?: return null
        return service.captureCurrentFrame(timeoutMs)
    }

    internal fun attachService(service: ScreenCaptureForegroundService) {
        synchronized(lock) {
            appContext = service.applicationContext
            serviceRef = WeakReference(service)
        }
    }

    internal fun detachService(service: ScreenCaptureForegroundService) {
        synchronized(lock) {
            val current = serviceRef?.get()
            if (current == null || current === service) {
                serviceRef = null
            }
        }
    }

    private const val DEFAULT_FRAME_TIMEOUT_MS = 500L
}

/**
 * Foreground service strictly started when the user explicitly enables Image OCR.
 * Complies with Android 14+ MediaProjection requirements by registering [MediaProjection.Callback]
 * prior to creating the [VirtualDisplay], and captures single frames on demand via [ImageReader].
 */
class ScreenCaptureForegroundService : Service() {

    private val captureLock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var mediaProjection: MediaProjection? = null

    @Volatile
    private var virtualDisplay: VirtualDisplay? = null

    @Volatile
    private var imageReader: ImageReader? = null

    @Volatile
    private var captureThread: HandlerThread? = null

    @Volatile
    private var captureHandler: Handler? = null

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            ScreenCaptureBridge.bridgeScope.launch {
                ScreenCaptureBridge.controller.onProjectionRevoked()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            ScreenCaptureBridge.controller.onCaptureStopped()
            stopSelf()
            return START_NOT_STICKY
        }

        startForegroundNotification()
        ScreenCaptureBridge.attachService(this)

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            ?: Activity.RESULT_CANCELED
        val resultData = intent?.parcelableExtraCompat<Intent>(EXTRA_RESULT_DATA)

        if (resultCode != Activity.RESULT_OK || resultData == null) {
            ScreenCaptureBridge.bridgeScope.launch {
                ScreenCaptureBridge.controller.onPermissionDenied()
            }
            stopSelf()
            return START_NOT_STICKY
        }

        val projectionManager = getSystemService(MediaProjectionManager::class.java)
        val projection = projectionManager?.getMediaProjection(resultCode, resultData)
        if (projection == null) {
            ScreenCaptureBridge.bridgeScope.launch {
                ScreenCaptureBridge.controller.onPermissionDenied()
            }
            stopSelf()
            return START_NOT_STICKY
        }

        setupCapturePipeline(projection)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        val wasCapturing = ScreenCaptureBridge.isCapturing.value
        releaseHardwareOnly()
        ScreenCaptureBridge.detachService(this)
        if (wasCapturing) {
            ScreenCaptureBridge.bridgeScope.launch {
                ScreenCaptureBridge.controller.onProjectionRevoked()
            }
        }
        super.onDestroy()
    }

    suspend fun captureCurrentFrame(timeoutMs: Long = 500L): Bitmap? {
        val reader: ImageReader
        val handler: Handler
        synchronized(captureLock) {
            reader = imageReader ?: return null
            handler = captureHandler ?: return null
        }

        acquireBitmapSafely(reader)?.let { return it }

        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                val completed = AtomicBoolean(false)
                val listener = ImageReader.OnImageAvailableListener { availableReader ->
                    if (!completed.compareAndSet(false, true)) return@OnImageAvailableListener
                    availableReader.setOnImageAvailableListener(null, null)
                    val bitmap = acquireBitmapSafely(availableReader)
                    if (cont.isActive) {
                        cont.resume(bitmap)
                    } else {
                        bitmap?.recycle()
                    }
                }

                cont.invokeOnCancellation {
                    if (completed.compareAndSet(false, true)) {
                        synchronized(captureLock) {
                            runCatching { reader.setOnImageAvailableListener(null, null) }
                        }
                    }
                }

                synchronized(captureLock) {
                    if (imageReader !== reader) {
                        if (completed.compareAndSet(false, true) && cont.isActive) {
                            cont.resume(null)
                        }
                        return@synchronized
                    }
                    reader.setOnImageAvailableListener(listener, handler)
                    // Check once more in case a frame arrived before listener registration.
                    val immediate = acquireBitmapSafely(reader)
                    if (immediate != null && completed.compareAndSet(false, true)) {
                        reader.setOnImageAvailableListener(null, null)
                        if (cont.isActive) {
                            cont.resume(immediate)
                        } else {
                            immediate.recycle()
                        }
                    }
                }
            }
        }
    }

    internal fun releaseHardwareAndStop() {
        releaseHardwareOnly()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun setupCapturePipeline(projection: MediaProjection) {
        releaseHardwareOnly()

        val (width, height, densityDpi) = readDisplayDimensions()
        val thread = HandlerThread("ScreenCaptureReader").apply { start() }
        val handler = Handler(thread.looper)

        // Android 14+ requires registering MediaProjection.Callback BEFORE createVirtualDisplay.
        projection.registerCallback(projectionCallback, mainHandler)

        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, MAX_IMAGES)
        val display = projection.createVirtualDisplay(
            VIRTUAL_DISPLAY_NAME,
            width,
            height,
            densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            handler
        )

        synchronized(captureLock) {
            mediaProjection = projection
            imageReader = reader
            virtualDisplay = display
            captureThread = thread
            captureHandler = handler
        }

        ScreenCaptureBridge.controller.onPermissionGranted()
    }

    private fun releaseHardwareOnly() {
        val displayToRelease: VirtualDisplay?
        val readerToClose: ImageReader?
        val projectionToStop: MediaProjection?
        val threadToQuit: HandlerThread?

        synchronized(captureLock) {
            displayToRelease = virtualDisplay
            virtualDisplay = null

            readerToClose = imageReader
            imageReader = null

            projectionToStop = mediaProjection
            mediaProjection = null

            threadToQuit = captureThread
            captureThread = null
            captureHandler = null
        }

        runCatching { displayToRelease?.release() }
        runCatching {
            readerToClose?.setOnImageAvailableListener(null, null)
            readerToClose?.close()
        }
        if (projectionToStop != null) {
            runCatching { projectionToStop.unregisterCallback(projectionCallback) }
            runCatching { projectionToStop.stop() }
        }
        runCatching { threadToQuit?.quitSafely() }
    }

    private fun acquireBitmapSafely(reader: ImageReader): Bitmap? {
        val image = try {
            reader.acquireLatestImage()
        } catch (_: IllegalStateException) {
            null
        } ?: return null

        return try {
            imageToBitmap(image)
        } finally {
            image.close()
        }
    }

    private fun imageToBitmap(image: Image): Bitmap? {
        val planes = image.planes
        if (planes.isEmpty()) return null
        val plane = planes[0]
        val buffer = plane.buffer ?: return null
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val width = image.width
        val height = image.height
        if (pixelStride <= 0 || rowStride <= 0 || width <= 0 || height <= 0) return null

        val rowPadding = rowStride - pixelStride * width
        val bitmapWidth = width + rowPadding / pixelStride
        if (bitmapWidth < width) return null

        val paddedBitmap = Bitmap.createBitmap(bitmapWidth, height, Bitmap.Config.ARGB_8888)
        buffer.rewind()
        paddedBitmap.copyPixelsFromBuffer(buffer)

        return if (bitmapWidth == width) {
            paddedBitmap
        } else {
            try {
                Bitmap.createBitmap(paddedBitmap, 0, 0, width, height)
            } finally {
                paddedBitmap.recycle()
            }
        }
    }

    private fun readDisplayDimensions(): Triple<Int, Int, Int> {
        val densityDpi = resources.configuration.densityDpi.coerceAtLeast(160)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val wm = getSystemService(WindowManager::class.java)
            if (wm != null) {
                val bounds = wm.currentWindowMetrics.bounds
                return Triple(
                    bounds.width().coerceAtLeast(1),
                    bounds.height().coerceAtLeast(1),
                    densityDpi
                )
            }
        } else {
            val wm = getSystemService(WindowManager::class.java)
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            val display = wm?.defaultDisplay
            if (display != null) {
                @Suppress("DEPRECATION")
                display.getRealMetrics(dm)
                return Triple(
                    dm.widthPixels.coerceAtLeast(1),
                    dm.heightPixels.coerceAtLeast(1),
                    dm.densityDpi.coerceAtLeast(160)
                )
            }
        }

        val dm = resources.displayMetrics
        return Triple(
            dm.widthPixels.coerceAtLeast(1),
            dm.heightPixels.coerceAtLeast(1),
            densityDpi
        )
    }

    private fun startForegroundNotification() {
        ensureNotificationChannel()
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("Live Social Translator")
            .setContentText("Đang bật nhận diện chữ trong ảnh (OCR)")
            .setOngoing(true)
            .setSilent(true)
            .build()

        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        )
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Image OCR Capture",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Foreground service for opt-in image text recognition"
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }
    }

    private inline fun <reified T> Intent.parcelableExtraCompat(key: String): T? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getParcelableExtra(key, T::class.java)
        } else {
            @Suppress("DEPRECATION")
            getParcelableExtra(key) as? T
        }
    }

    companion object {
        private const val CHANNEL_ID = "livetrans_screen_capture"
        private const val NOTIFICATION_ID = 1005
        private const val VIRTUAL_DISPLAY_NAME = "LiveSocialTranslatorCapture"
        private const val MAX_IMAGES = 2
        private const val ACTION_START = "com.livetrans.social.ocr.ACTION_START"
        private const val ACTION_STOP = "com.livetrans.social.ocr.ACTION_STOP"
        private const val EXTRA_RESULT_CODE = "extra_result_code"
        private const val EXTRA_RESULT_DATA = "extra_result_data"

        fun createStartIntent(context: Context, resultCode: Int, resultData: Intent): Intent {
            return Intent(context, ScreenCaptureForegroundService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, resultData)
            }
        }
    }
}
