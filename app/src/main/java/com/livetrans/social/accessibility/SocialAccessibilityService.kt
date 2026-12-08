package com.livetrans.social.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Build
import android.util.DisplayMetrics
import android.view.Display
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.RequiresApi
import androidx.annotation.VisibleForTesting
import com.livetrans.social.model.RectBounds
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArraySet

object AccessibilityEventBus {

    fun interface EventListener {
        fun onAccessibilityEvent(
            isScroll: Boolean,
            packageName: String,
            nodesProvider: () -> List<NodeSnapshot>,
            insets: ScreenInsets
        )
    }

    data class WindowCapture(
        val packageName: String,
        val nodes: List<NodeSnapshot>,
        val insets: ScreenInsets
    )

    private val _isServiceConnected = MutableStateFlow(false)
    val isServiceConnected: StateFlow<Boolean> = _isServiceConnected.asStateFlow()

    private val listeners = CopyOnWriteArraySet<EventListener>()
    private val serviceLock = Any()

    @Volatile
    private var serviceRef: WeakReference<SocialAccessibilityService>? = null

    fun addListener(listener: EventListener) {
        listeners.add(listener)
    }

    fun removeListener(listener: EventListener) {
        listeners.remove(listener)
    }

    fun hasListeners(): Boolean = listeners.isNotEmpty()

    fun captureActiveWindow(): WindowCapture? {
        val service = serviceRef?.get() ?: return null
        return service.captureActiveWindow()
    }

    internal fun attachService(service: SocialAccessibilityService) {
        synchronized(serviceLock) {
            serviceRef = WeakReference(service)
            _isServiceConnected.value = true
        }
    }

    internal fun detachService(service: SocialAccessibilityService) {
        synchronized(serviceLock) {
            val current = serviceRef?.get()
            if (current == null || current === service) {
                serviceRef = null
                _isServiceConnected.value = false
            }
        }
    }

    internal fun dispatchEvent(
        isScroll: Boolean,
        packageName: String,
        nodesProvider: () -> List<NodeSnapshot>,
        insets: ScreenInsets
    ) {
        for (listener in listeners) {
            listener.onAccessibilityEvent(isScroll, packageName, nodesProvider, insets)
        }
    }
}

class SocialAccessibilityService : AccessibilityService() {

    @Volatile
    private var windowContext: Context? = null

    @VisibleForTesting
    internal var rootNodeProviderForTest: (() -> AccessibilityNodeInfo?)? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        AccessibilityEventBus.attachService(this)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        windowContext = null
        AccessibilityEventBus.detachService(this)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        windowContext = null
        AccessibilityEventBus.detachService(this)
        super.onDestroy()
    }

    override fun onInterrupt() {
        // No persistent speech/feedback resources held.
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val eventType = event.eventType
        if (eventType != AccessibilityEvent.TYPE_VIEW_SCROLLED &&
            eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        ) {
            return
        }

        if (!AccessibilityEventBus.hasListeners()) return

        val selfPackage = this.packageName
        val rawEventPkg = event.packageName?.toString()?.takeIf { it.isNotBlank() }
        if (rawEventPkg != null && shouldIgnorePackage(rawEventPkg, selfPackage)) {
            return
        }

        val resolvedPackage = rawEventPkg ?: resolveActivePackageName() ?: return
        if (shouldIgnorePackage(resolvedPackage, selfPackage)) {
            return
        }

        val isScroll = eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED
        val insets = readScreenInsets()

        AccessibilityEventBus.dispatchEvent(
            isScroll = isScroll,
            packageName = resolvedPackage,
            nodesProvider = { extractCurrentWindowNodes(resolvedPackage) },
            insets = insets
        )
    }

    internal fun captureActiveWindow(): AccessibilityEventBus.WindowCapture? {
        val root = safeRootInActiveWindow() ?: return null
        val nodes = ArrayList<NodeSnapshot>()
        val packageName: String?
        try {
            packageName = root.packageName?.toString()?.takeIf { it.isNotBlank() }
            collectNodes(root, depth = 0, out = nodes, tempRect = Rect(), recycleRootHere = false)
        } finally {
            recycleSafely(root)
        }
        val resolvedPkg = packageName ?: return null
        return AccessibilityEventBus.WindowCapture(
            packageName = resolvedPkg,
            nodes = nodes,
            insets = readScreenInsets()
        )
    }

    private fun resolveActivePackageName(): String? {
        val root = safeRootInActiveWindow() ?: return null
        return try {
            root.packageName?.toString()?.takeIf { it.isNotBlank() }
        } finally {
            recycleSafely(root)
        }
    }

    private fun extractCurrentWindowNodes(expectedPackageName: String): List<NodeSnapshot> {
        val root = safeRootInActiveWindow() ?: return emptyList()
        val nodes = ArrayList<NodeSnapshot>()
        try {
            if (!doesRootPackageMatch(root.packageName?.toString(), expectedPackageName)) {
                return emptyList()
            }
            collectNodes(root, depth = 0, out = nodes, tempRect = Rect(), recycleRootHere = false)
        } finally {
            recycleSafely(root)
        }
        return nodes
    }

    private fun safeRootInActiveWindow(): AccessibilityNodeInfo? {
        rootNodeProviderForTest?.let { return it() }
        return try {
            rootInActiveWindow
        } catch (_: SecurityException) {
            null
        } catch (_: IllegalStateException) {
            null
        }
    }

    private fun collectNodes(
        node: AccessibilityNodeInfo,
        depth: Int,
        out: MutableList<NodeSnapshot>,
        tempRect: Rect,
        recycleRootHere: Boolean = true
    ) {
        try {
            if (depth > MAX_TREE_DEPTH || out.size >= MAX_NODE_COUNT) return

            val text = node.text?.toString()?.takeIf { it.isNotBlank() }
            if (text != null) {
                node.getBoundsInScreen(tempRect)
                val className = node.className?.toString()
                val isClickableButton = isButtonNode(node, className)
                out.add(
                    NodeSnapshot(
                        text = text,
                        bounds = RectBounds(tempRect.left, tempRect.top, tempRect.right, tempRect.bottom),
                        className = className,
                        viewIdResourceName = node.viewIdResourceName,
                        isVisibleToUser = node.isVisibleToUser,
                        isClickableButton = isClickableButton
                    )
                )
            }

            val childCount = node.childCount
            for (i in 0 until childCount) {
                if (out.size >= MAX_NODE_COUNT) break
                val child = node.getChild(i) ?: continue
                collectNodes(child, depth + 1, out, tempRect, recycleRootHere = true)
            }
        } finally {
            if (recycleRootHere) {
                recycleSafely(node)
            }
        }
    }

    private fun isButtonNode(node: AccessibilityNodeInfo, className: String?): Boolean {
        if (className == null) return false
        return className == "android.widget.Button" ||
            className == "android.widget.ImageButton" ||
            (node.isClickable && className.endsWith("Button"))
    }

    private fun recycleSafely(node: AccessibilityNodeInfo) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            try {
                @Suppress("DEPRECATION")
                node.recycle()
            } catch (_: IllegalStateException) {
                // Already recycled by framework.
            }
        }
    }

    private fun readScreenInsets(): ScreenInsets {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val ctx = getOrCreateWindowContext()
            val wm = ctx?.getSystemService(WindowManager::class.java)
            if (wm != null) {
                val metrics = wm.currentWindowMetrics
                val bounds = metrics.bounds
                val windowInsets = metrics.windowInsets
                val statusTop = windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top
                val navBottom = windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()).bottom
                return ScreenInsets(
                    screenWidth = bounds.width(),
                    screenHeight = bounds.height(),
                    statusBarHeight = statusTop,
                    navBarHeight = navBottom
                )
            }
            return fallbackScreenInsets()
        }

        val windowManager = getSystemService(WindowManager::class.java)
            ?: return fallbackScreenInsets()
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        val display = windowManager.defaultDisplay
        if (display != null) {
            @Suppress("DEPRECATION")
            display.getRealMetrics(dm)
            return ScreenInsets(
                screenWidth = dm.widthPixels,
                screenHeight = dm.heightPixels,
                statusBarHeight = readSystemDimenPx("status_bar_height"),
                navBarHeight = readSystemDimenPx("navigation_bar_height")
            )
        }
        return fallbackScreenInsets()
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun getOrCreateWindowContext(): Context? {
        windowContext?.let { return it }
        val displayManager = getSystemService(DisplayManager::class.java) ?: return null
        val display = displayManager.getDisplay(Display.DEFAULT_DISPLAY) ?: return null
        val created = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            createWindowContext(display, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, null)
        } else {
            createDisplayContext(display).createWindowContext(
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                null
            )
        }
        windowContext = created
        return created
    }

    private fun fallbackScreenInsets(): ScreenInsets {
        val dm = resources.displayMetrics
        return ScreenInsets(
            screenWidth = dm.widthPixels,
            screenHeight = dm.heightPixels,
            statusBarHeight = readSystemDimenPx("status_bar_height"),
            navBarHeight = readSystemDimenPx("navigation_bar_height")
        )
    }

    private fun readSystemDimenPx(name: String): Int {
        val resId = resources.getIdentifier(name, "dimen", "android")
        return if (resId > 0) resources.getDimensionPixelSize(resId) else 0
    }

    internal companion object {
        private const val MAX_TREE_DEPTH = 64
        private const val MAX_NODE_COUNT = 2000

        /** Ignore events emitted by our own overlay/popup/activity package to prevent feedback loops. */
        internal fun shouldIgnorePackage(eventPackage: String, selfPackage: String): Boolean {
            return eventPackage.isNotEmpty() && eventPackage == selfPackage
        }

        /** Guard delayed node extraction against window transitions during debounce. */
        internal fun doesRootPackageMatch(rootPackage: String?, expectedPackage: String): Boolean {
            return !rootPackage.isNullOrBlank() && rootPackage == expectedPackage
        }
    }
}
