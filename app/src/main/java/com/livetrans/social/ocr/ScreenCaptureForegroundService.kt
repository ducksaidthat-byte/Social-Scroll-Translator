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
import android.view.Display
import android.view.WindowManager
import androidx.annotation.RequiresApi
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
 * Serializes frame-capture requests with a [Mutex] and guards all reader access vs close
 * under a dedicated lock so image acquisition can never race with reader disposal.
 */
internal class SerializedImageReaderGate<R : Any, B : Any> {

    private class Slot<R>(val reader: R) {
        var isClosed: Boolean = false
    }

    private val captureMutex = Mutex()
    private val readerLock = Any()
    private var activeSlot: Slot<R>? = null
    private var pendingWaitAbort: (() -> Unit)? = null

    fun attach(reader: R) {
        synchronized(readerLock) {
            activeSlot = Slot(reader)
        }
    }

    fun closeActive(closeReader: (R) -> Unit) {
        val abortCallback: (() -> Unit)?
        synchronized(readerLock) {
            val slot = activeSlot
            activeSlot = null
            abortCallback = pendingWaitAbort
            pendingWaitAbort = null
            if (slot != null && !slot.isClosed) {
                slot.isClosed = true
                runCatching { closeReader(slot.reader) }
            }
        }
        abortCallback?.invoke()
    }

    suspend fun captureFrame(
        timeoutMs: Long,
        acquireBitmap: (R) -> B?,
        setListener: (R, ((R) -> Unit)?) -> Unit,
        recycleBitmap: (B) -> Unit
    ): B? {
        return captureMutex.withLock {
            val slot = synchronized(readerLock) {
                val current = activeSlot ?: return@withLock null
                if (current.isClosed) return@withLock null
                acquireBitmap(current.reader)?.let { return@withLock it }
                current
            }

            withTimeoutOrNull(timeoutMs) {
                suspendCancellableCoroutine { cont ->
                    val completed = AtomicBoolean(false)
                    val abortCallback: () -> Unit = {
                        if (completed.compareAndSet(false, true) && cont.isActive) {
                            cont.resume(null)
                        }
                    }

                    val listener: (R) -> Unit = listener@{ _ ->
                        if (!completed.compareAndSet(false, true)) return@listener
                        val bitmap = synchronized(readerLock) {
                            if (pendingWaitAbort === abortCallback) {
                                pendingWaitAbort = null
                            }
                            if (slot.isClosed) {
                                null
                            } else {
                                runCatching { setListener(slot.reader, null) }
                                acquireBitmap(slot.reader)
                            }
                        }
                        if (cont.isActive) {
                            cont.resume(bitmap)
                        } else if (bitmap != null) {
                            recycleBitmap(bitmap)
                        }
                    }

                    cont.invokeOnCancellation {
                        if (completed.compareAndSet(false, true)) {
                            synchronized(readerLock) {
                                if (pendingWaitAbort === abortCallback) {
                                    pendingWaitAbort = null
                                }
                                if (!slot.isClosed) {
                                    runCatching { setListener(slot.reader, null) }
                                }
                            }
                        }
                    }

                    synchronized(readerLock) {
                        if (slot.isClosed || activeSlot !== slot) {
                            if (completed.compareAndSet(false, true) && cont.isActive) {
                                cont.resume(null)
                            }
                            return@synchronized
                        }
                        pendingWaitAbort = abortCallback
                        setListener(slot.reader, listener)
                        val immediate = acquireBitmap(slot.reader)
                        if (immediate != null && completed.compareAndSet(false, true)) {
                            if (pendingWaitAbort === abortCallback) {
                                pendingWaitAbort = null
                            }
                            runCatching { setListener(slot.reader, null) }
                            if (cont.isActive) {
                                cont.resume(immediate)
                            } else {
                                recycleBitmap(immediate)
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Foreground service strictly started when the user explicitly enables Image OCR.
 * Complies with Android 14+ MediaProjection requirements by registering [MediaProjection.Callback]
 * prior to creating the [VirtualDisplay], and captures single frames on demand via [ImageReader].
 */
class ScreenCaptureForegroundService : Service() {

    private val captureLock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val readerGate = SerializedImageReaderGate<ImageReader, Bitmap>()

    @Volatile
    private var windowContext: Context? = null

    @Volatile
    private var mediaProjection: MediaProjection? = null

    @Volatile
    private var virtualDisplay: VirtualDisplay? = null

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
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            stopSelf()
            return START_NOT_STICKY
        }

        startCaptureFromConsent(resultCode, resultData)
        return START_NOT_STICKY
    }

    internal fun startCaptureFromConsent(
        resultCode: Int,
        resultData: Intent,
        projectionProvider: (Int, Intent) -> MediaProjection? = { code, data ->
            getSystemService(MediaProjectionManager::class.java)?.getMediaProjection(code, data)
        },
        pipelineStarter: (MediaProjection) -> Unit = { projection ->
            setupCapturePipeline(projection)
        }
    ) {
        val projection = try {
            projectionProvider(resultCode, resultData)
        } catch (_: Exception) {
            handleCapturePipelineFailure()
            return
        }

        if (projection == null) {
            ScreenCaptureBridge.bridgeScope.launch {
                ScreenCaptureBridge.controller.onPermissionDenied()
            }
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            stopSelf()
            return
        }

        try {
            pipelineStarter(projection)
        } catch (_: Exception) {
            runCatching { projection.stop() }
            handleCapturePipelineFailure()
        }
    }

    override fun onDestroy() {
        val wasCapturing = ScreenCaptureBridge.isCapturing.value
        releaseHardwareOnly()
        windowContext = null
        ScreenCaptureBridge.detachService(this)
        if (wasCapturing) {
            ScreenCaptureBridge.bridgeScope.launch {
                ScreenCaptureBridge.controller.onProjectionRevoked()
            }
        }
        super.onDestroy()
    }

    suspend fun captureCurrentFrame(timeoutMs: Long = 500L): Bitmap? {
        val handler = synchronized(captureLock) { captureHandler } ?: return null
        return readerGate.captureFrame(
            timeoutMs = timeoutMs,
            acquireBitmap = { reader -> acquireBitmapSafely(reader) },
            setListener = { reader, onAvailable ->
                if (onAvailable == null) {
                    reader.setOnImageAvailableListener(null, null)
                } else {
                    reader.setOnImageAvailableListener({ available -> onAvailable(available) }, handler)
                }
            },
            recycleBitmap = { bitmap -> bitmap.recycle() }
        )
    }

    internal fun releaseHardwareAndStop() {
        releaseHardwareOnly()
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    private fun setupCapturePipeline(projection: MediaProjection) {
        releaseHardwareOnly()

        var thread: HandlerThread? = null
        var reader: ImageReader? = null
        var display: VirtualDisplay? = null
        var callbackRegistered = false
        try {
            val (width, height, densityDpi) = readDisplayDimensions()
            val createdThread = HandlerThread("ScreenCaptureReader").apply { start() }
            thread = createdThread
            val handler = Handler(createdThread.looper)

            // Android 14+ requires registering MediaProjection.Callback BEFORE createVirtualDisplay.
            projection.registerCallback(projectionCallback, mainHandler)
            callbackRegistered = true

            val createdReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, MAX_IMAGES)
            reader = createdReader

            val createdDisplay = projection.createVirtualDisplay(
                VIRTUAL_DISPLAY_NAME,
                width,
                height,
                densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                createdReader.surface,
                null,
                handler
            )
            display = createdDisplay

            synchronized(captureLock) {
                mediaProjection = projection
                virtualDisplay = createdDisplay
                captureThread = createdThread
                captureHandler = handler
            }
            readerGate.attach(createdReader)

            ScreenCaptureBridge.controller.onPermissionGranted()
        } catch (_: Exception) {
            runCatching { display?.release() }
            runCatching {
                reader?.setOnImageAvailableListener(null, null)
                reader?.close()
            }
            if (callbackRegistered) {
                runCatching { projection.unregisterCallback(projectionCallback) }
            }
            runCatching { projection.stop() }
            runCatching { thread?.quitSafely() }
            handleCapturePipelineFailure()
        }
    }

    private fun handleCapturePipelineFailure() {
        releaseHardwareOnly()
        ScreenCaptureBridge.bridgeScope.launch {
            ScreenCaptureBridge.controller.onProjectionRevoked()
        }
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    private fun releaseHardwareOnly() {
        val displayToRelease: VirtualDisplay?
        val projectionToStop: MediaProjection?
        val threadToQuit: HandlerThread?

        synchronized(captureLock) {
            displayToRelease = virtualDisplay
            virtualDisplay = null

            projectionToStop = mediaProjection
            mediaProjection = null

            threadToQuit = captureThread
            captureThread = null
            captureHandler = null
        }

        runCatching { displayToRelease?.release() }
        readerGate.closeActive { reader ->
            reader.setOnImageAvailableListener(null, null)
            reader.close()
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
            val ctx = getOrCreateWindowContext()
            val wm = ctx?.getSystemService(WindowManager::class.java)
            if (wm != null) {
                val bounds = wm.maximumWindowMetrics.bounds
                val ctxDensityDpi = ctx.resources.configuration.densityDpi.takeIf { it > 0 } ?: densityDpi
                return Triple(
                    bounds.width().coerceAtLeast(1),
                    bounds.height().coerceAtLeast(1),
                    ctxDensityDpi.coerceAtLeast(160)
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

    @RequiresApi(Build.VERSION_CODES.R)
    private fun getOrCreateWindowContext(): Context? {
        windowContext?.let { return it }
        val displayManager = getSystemService(DisplayManager::class.java) ?: return null
        val display = displayManager.getDisplay(Display.DEFAULT_DISPLAY) ?: return null
        val created = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                createWindowContext(display, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
            } else {
                createDisplayContext(display).createWindowContext(
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    null
                )
            }
        }.getOrNull()
        windowContext = created
        return created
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
