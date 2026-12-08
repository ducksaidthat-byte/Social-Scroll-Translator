package com.livetrans.social.overlay

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.VisibleForTesting
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.livetrans.social.model.OverlayAppearance
import com.livetrans.social.model.RectBounds
import com.livetrans.social.model.TranslatedBlock
import com.livetrans.social.model.TranslationEngine

interface OverlaySink {
    fun renderCards(blocks: List<TranslatedBlock>, appearance: OverlayAppearance)
    fun hideCards()
    fun showDetailPopup(block: TranslatedBlock, isLoadingAi: Boolean, errorMessage: String?)
    fun dismissDetailPopup()
    fun showHintToast(messageVi: String)
}

internal fun findFittingMaxLines(
    availHeight: Float,
    lineSpacingPx: Float,
    measureHeightAtMaxLines: (Int) -> Int
): Int {
    val safeLineSpacing = lineSpacingPx.coerceAtLeast(1f)
    var maxLines = (availHeight / safeLineSpacing).toInt().coerceAtLeast(1)
    while (maxLines > 1 && measureHeightAtMaxLines(maxLines) > availHeight) {
        maxLines--
    }
    return maxLines
}

internal data class ScreenMetricsSnapshot(
    val width: Int,
    val height: Int,
    val density: Float,
    val fontScale: Float,
    val statusBarHeight: Int,
    val navBarHeight: Int,
    val isDarkTheme: Boolean
)

/**
 * Custom [LifecycleOwner] + [SavedStateRegistryOwner] + [ViewModelStoreOwner] allowing
 * Jetpack [ComposeView] overlays attached directly to [WindowManager] from Service/App contexts.
 */
internal class OverlayLifecycleOwner :
    LifecycleOwner,
    ViewModelStoreOwner,
    SavedStateRegistryOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateRegistryController = SavedStateRegistryController.create(this)
    private val store = ViewModelStore()
    private var stateRestored = false

    override val lifecycle: Lifecycle
        get() = lifecycleRegistry

    override val viewModelStore: ViewModelStore
        get() = store

    override val savedStateRegistry: SavedStateRegistry
        get() = savedStateRegistryController.savedStateRegistry

    fun attachToView(view: View) {
        view.setViewTreeLifecycleOwner(this)
        view.setViewTreeSavedStateRegistryOwner(this)
        view.setViewTreeViewModelStoreOwner(this)
    }

    fun moveToCreated() {
        if (!stateRestored) {
            savedStateRegistryController.performRestore(null)
            stateRestored = true
        }
        if (lifecycleRegistry.currentState == Lifecycle.State.INITIALIZED) {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        }
    }

    fun moveToResumed() {
        moveToCreated()
        if (lifecycleRegistry.currentState == Lifecycle.State.CREATED) {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        }
        if (lifecycleRegistry.currentState == Lifecycle.State.STARTED) {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
    }

    fun destroy() {
        if (lifecycleRegistry.currentState == Lifecycle.State.DESTROYED) {
            return
        }
        if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        }
        if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        }
        if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.CREATED)) {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        }
        store.clear()
    }
}

/**
 * Shared API 29-35 safe WindowManager, WindowContext, and overlay parameter utilities
 * avoiding StrictMode IncorrectContextUseViolation on Android 11-15.
 */
internal object OverlayWindowSupport {

    fun createOverlayWindowContext(context: Context): Context {
        val appContext = context.applicationContext ?: context
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return appContext
        }
        val displayManager = appContext.getSystemService(DisplayManager::class.java) ?: return appContext
        val display = displayManager.getDisplay(Display.DEFAULT_DISPLAY) ?: return appContext
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                appContext.createWindowContext(display, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
            } else {
                appContext.createDisplayContext(display).createWindowContext(
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    null
                )
            }
        }.getOrDefault(appContext)
    }

    fun resolveWindowManager(overlayContext: Context): WindowManager? {
        return overlayContext.getSystemService(WindowManager::class.java)
    }

    fun canDrawOverlays(context: Context): Boolean {
        return runCatching { Settings.canDrawOverlays(context) }.getOrDefault(true)
    }

    fun readScreenMetrics(overlayContext: Context, windowManager: WindowManager?): ScreenMetricsSnapshot {
        val resources = overlayContext.resources
        val dm = resources.displayMetrics
        val density = dm.density.coerceAtLeast(1f)
        val fontScale = resources.configuration.fontScale.coerceAtLeast(0.5f)
        val isDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && windowManager != null) {
            val metrics = windowManager.maximumWindowMetrics
            val bounds = metrics.bounds
            val insets = metrics.windowInsets
            val statusTop = insets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top
            val navBottom = insets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()).bottom
            val width = bounds.width().takeIf { it > 0 } ?: dm.widthPixels
            val height = bounds.height().takeIf { it > 0 } ?: dm.heightPixels
            return ScreenMetricsSnapshot(
                width = width.coerceAtLeast(1),
                height = height.coerceAtLeast(1),
                density = density,
                fontScale = fontScale,
                statusBarHeight = statusTop,
                navBarHeight = navBottom,
                isDarkTheme = isDark
            )
        }

        if (windowManager != null) {
            val realMetrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            val display = windowManager.defaultDisplay
            if (display != null) {
                @Suppress("DEPRECATION")
                display.getRealMetrics(realMetrics)
                val width = realMetrics.widthPixels.takeIf { it > 0 } ?: dm.widthPixels
                val height = realMetrics.heightPixels.takeIf { it > 0 } ?: dm.heightPixels
                return ScreenMetricsSnapshot(
                    width = width.coerceAtLeast(1),
                    height = height.coerceAtLeast(1),
                    density = (realMetrics.density.takeIf { it > 0f } ?: density),
                    fontScale = fontScale,
                    statusBarHeight = readSystemDimenPx(overlayContext, "status_bar_height"),
                    navBarHeight = readSystemDimenPx(overlayContext, "navigation_bar_height"),
                    isDarkTheme = isDark
                )
            }
        }

        return ScreenMetricsSnapshot(
            width = dm.widthPixels.coerceAtLeast(1),
            height = dm.heightPixels.coerceAtLeast(1),
            density = density,
            fontScale = fontScale,
            statusBarHeight = readSystemDimenPx(overlayContext, "status_bar_height"),
            navBarHeight = readSystemDimenPx(overlayContext, "navigation_bar_height"),
            isDarkTheme = isDark
        )
    }

    fun createOverlayLayoutParams(
        width: Int,
        height: Int,
        flags: Int,
        x: Int = 0,
        y: Int = 0
    ): WindowManager.LayoutParams {
        return WindowManager.LayoutParams(
            width,
            height,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x
            this.y = y
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }

    fun safeAddView(windowManager: WindowManager?, view: View, params: WindowManager.LayoutParams): Boolean {
        if (windowManager == null) return false
        return runCatching {
            windowManager.addView(view, params)
            true
        }.getOrDefault(false)
    }

    fun safeUpdateViewLayout(windowManager: WindowManager?, view: View, params: WindowManager.LayoutParams) {
        if (windowManager == null || view.parent == null) return
        runCatching {
            windowManager.updateViewLayout(view, params)
        }
    }

    fun safeRemoveView(windowManager: WindowManager?, view: View?) {
        if (windowManager == null || view == null) return
        runCatching {
            if (view.isAttachedToWindow || view.parent != null) {
                windowManager.removeViewImmediate(view)
            }
        }
    }

    fun dpToPx(dp: Float, density: Float): Int {
        return (dp * density).toInt().coerceAtLeast(1)
    }

    private fun readSystemDimenPx(context: Context, name: String): Int {
        val resId = context.resources.getIdentifier(name, "dimen", "android")
        return if (resId > 0) context.resources.getDimensionPixelSize(resId) else 0
    }
}

/**
 * Two-layer non-blocking overlay renderer:
 * 1) Full-screen non-touchable canvas (`FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE`) drawing
 *    translated cards strictly inside each post's bounds.
 * 2) Pooled touchable corner chip mini-windows (`FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCH_MODAL`)
 *    updated in place without re-inflating views, plus a dismissible Compose detail popup.
 */
class OverlayWindowManager(
    context: Context,
    private val onChipAiClick: (TranslatedBlock) -> Unit,
    private val onChipToggleOriginal: (String) -> Unit,
    private val onChipExpandClick: (TranslatedBlock) -> Unit,
    private val onPopupDismissed: () -> Unit = {}
) : OverlaySink {

    private val overlayContext: Context = OverlayWindowSupport.createOverlayWindowContext(context)
    private val windowManager: WindowManager? = OverlayWindowSupport.resolveWindowManager(overlayContext)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val stateLock = Any()

    private var pendingBlocks: List<TranslatedBlock> = emptyList()
    private var pendingAppearance: OverlayAppearance = OverlayAppearance()
    private var cardsVisibleRequested: Boolean = false
    private var latestPopupState: DetailPopupUiState? = null

    private var cardCanvasView: OverlayCardCanvasView? = null
    private var cardCanvasAttached: Boolean = false
    private var cardCanvasParams: WindowManager.LayoutParams? = null

    private val chipPool = ArrayList<ChipWindowSlot>()

    private var popupHostView: PopupHostLayout? = null
    private var popupLifecycleOwner: OverlayLifecycleOwner? = null
    private val popupComposeState = mutableStateOf<DetailPopupUiState?>(null)

    private var activeToast: Toast? = null
    private var isDestroyed: Boolean = false

    override fun renderCards(blocks: List<TranslatedBlock>, appearance: OverlayAppearance) {
        synchronized(stateLock) {
            if (isDestroyed) return
            pendingBlocks = blocks
            pendingAppearance = appearance
            cardsVisibleRequested = blocks.isNotEmpty()
        }
        runOnMain { applyLatestCardsState() }
    }

    override fun hideCards() {
        synchronized(stateLock) {
            if (isDestroyed) return
            cardsVisibleRequested = false
        }
        runOnMain { applyLatestCardsState() }
    }

    override fun showDetailPopup(block: TranslatedBlock, isLoadingAi: Boolean, errorMessage: String?) {
        val nextState = DetailPopupUiState(
            block = block,
            isLoadingAi = isLoadingAi,
            errorMessage = errorMessage
        )
        synchronized(stateLock) {
            if (isDestroyed) return
            latestPopupState = nextState
        }
        runOnMain { applyLatestPopupState() }
    }

    override fun dismissDetailPopup() {
        synchronized(stateLock) {
            latestPopupState = null
        }
        runOnMain { applyLatestPopupState() }
    }

    override fun showHintToast(messageVi: String) {
        if (messageVi.isBlank()) return
        runOnMain {
            if (isDestroyed) return@runOnMain
            runCatching {
                activeToast?.cancel()
                activeToast = Toast.makeText(overlayContext, messageVi, Toast.LENGTH_SHORT).also {
                    it.show()
                }
            }
        }
    }

    fun destroy() {
        synchronized(stateLock) {
            isDestroyed = true
            cardsVisibleRequested = false
            pendingBlocks = emptyList()
            latestPopupState = null
        }
        runOnMain {
            tearDownPopupLocked()
            OverlayWindowSupport.safeRemoveView(windowManager, cardCanvasView)
            cardCanvasView = null
            cardCanvasAttached = false
            cardCanvasParams = null

            for (slot in chipPool) {
                if (slot.isAttached) {
                    OverlayWindowSupport.safeRemoveView(windowManager, slot.root)
                    slot.isAttached = false
                }
            }
            chipPool.clear()
            activeToast?.cancel()
            activeToast = null
        }
    }

    @VisibleForTesting
    internal fun isCardLayerVisible(): Boolean {
        return cardCanvasAttached && cardCanvasView?.visibility == View.VISIBLE
    }

    @VisibleForTesting
    internal fun currentActiveChipCount(): Int {
        return chipPool.count { it.isAttached && it.root.visibility == View.VISIBLE }
    }

    @VisibleForTesting
    internal fun totalAllocatedChipSlots(): Int = chipPool.size

    @VisibleForTesting
    internal fun isPopupVisible(): Boolean = popupHostView != null && popupComposeState.value != null

    @VisibleForTesting
    internal fun currentCardCanvasLayoutParams(): WindowManager.LayoutParams? = cardCanvasParams

    @VisibleForTesting
    internal fun currentActiveChipLayoutParams(): List<WindowManager.LayoutParams> {
        return chipPool.filter { it.isAttached && it.root.visibility == View.VISIBLE }.map { it.params }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private fun applyLatestCardsState() {
        val blocks: List<TranslatedBlock>
        val appearance: OverlayAppearance
        val shouldShow: Boolean
        synchronized(stateLock) {
            if (isDestroyed) return
            blocks = pendingBlocks
            appearance = pendingAppearance
            shouldShow = cardsVisibleRequested
        }

        if (!shouldShow || blocks.isEmpty()) {
            hideCardLayerAndChips()
            return
        }

        if (!OverlayWindowSupport.canDrawOverlays(overlayContext)) {
            hideCardLayerAndChips()
            return
        }

        val metrics = OverlayWindowSupport.readScreenMetrics(overlayContext, windowManager)
        val chipWidthPx = OverlayWindowSupport.dpToPx(CHIP_WIDTH_DP, metrics.density).coerceAtLeast(MIN_CHIP_WIDTH_PX)
        val chipHeightPx = OverlayWindowSupport.dpToPx(CHIP_HEIGHT_DP, metrics.density).coerceAtLeast(MIN_CHIP_HEIGHT_PX)

        val calculator = OverlayLayoutCalculator(
            chipWidthPx = chipWidthPx,
            chipHeightPx = chipHeightPx
        )
        val validBlocks = blocks.filter { it.block.bounds.isValid() }
        val specs = calculator.computeLayouts(
            blocks = validBlocks,
            screenWidth = metrics.width,
            screenHeight = metrics.height,
            fontScale = appearance.fontScale * metrics.fontScale,
            density = metrics.density
        )

        if (specs.isEmpty()) {
            hideCardLayerAndChips()
            return
        }

        val renderItems = ArrayList<CardRenderItem>(specs.size)
        val chipEntries = ArrayList<Pair<TranslatedBlock, CardLayoutSpec>>(specs.size)

        for (index in specs.indices) {
            val block = validBlocks[index]
            val spec = specs[index]
            if (!block.showingOriginal) {
                renderItems.add(CardRenderItem(block = block, spec = spec))
            }
            if (spec.chipRect.isValid() && chipEntries.size < MAX_CHIP_POOL) {
                chipEntries.add(block to spec)
            }
        }

        updateCardCanvas(renderItems, appearance, metrics.isDarkTheme)
        updateChipPool(chipEntries, metrics.density, appearance, metrics.isDarkTheme)
    }

    private fun hideCardLayerAndChips() {
        cardCanvasView?.let { canvas ->
            canvas.clearCards()
            canvas.visibility = View.GONE
        }
        for (slot in chipPool) {
            slot.unbind()
            slot.root.visibility = View.GONE
        }
    }

    private fun updateCardCanvas(
        items: List<CardRenderItem>,
        appearance: OverlayAppearance,
        systemDarkTheme: Boolean
    ) {
        val view = cardCanvasView ?: OverlayCardCanvasView(overlayContext).also {
            cardCanvasView = it
        }
        val params = cardCanvasParams ?: OverlayWindowSupport.createOverlayLayoutParams(
            width = WindowManager.LayoutParams.MATCH_PARENT,
            height = WindowManager.LayoutParams.MATCH_PARENT,
            flags = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        ).also { cardCanvasParams = it }

        val useDark = if (appearance.adaptiveTheme) systemDarkTheme else true
        view.updateCards(items, appearance.backgroundAlpha, useDark)
        view.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE

        if (!cardCanvasAttached && items.isNotEmpty()) {
            cardCanvasAttached = OverlayWindowSupport.safeAddView(windowManager, view, params)
        }
    }

    private fun updateChipPool(
        entries: List<Pair<TranslatedBlock, CardLayoutSpec>>,
        density: Float,
        appearance: OverlayAppearance,
        systemDarkTheme: Boolean
    ) {
        val useDark = if (appearance.adaptiveTheme) systemDarkTheme else true

        for (index in entries.indices) {
            val (block, spec) = entries[index]
            val slot = if (index < chipPool.size) {
                chipPool[index]
            } else {
                createChipSlot(density).also { chipPool.add(it) }
            }

            slot.bind(block, spec, useDark, density)
            val bounds = spec.chipRect
            val layoutChanged = slot.params.x != bounds.left ||
                slot.params.y != bounds.top ||
                slot.params.width != bounds.width ||
                slot.params.height != bounds.height

            slot.params.x = bounds.left
            slot.params.y = bounds.top
            slot.params.width = bounds.width
            slot.params.height = bounds.height
            slot.root.visibility = View.VISIBLE

            if (!slot.isAttached) {
                slot.isAttached = OverlayWindowSupport.safeAddView(windowManager, slot.root, slot.params)
            } else if (layoutChanged) {
                OverlayWindowSupport.safeUpdateViewLayout(windowManager, slot.root, slot.params)
            }
        }

        for (index in entries.size until chipPool.size) {
            val slot = chipPool[index]
            slot.unbind()
            slot.root.visibility = View.GONE
        }
    }

    private fun createChipSlot(density: Float): ChipWindowSlot {
        val pillDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = CHIP_CORNER_DP * density
        }
        val container = LinearLayout(overlayContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = pillDrawable
            elevation = 4f * density
            val padH = (4f * density).toInt()
            setPadding(padH, 0, padH, 0)
        }

        val aiButton = createChipSegmentView("AI", "Dịch lại bằng AI")
        val originalButton = createChipSegmentView("Gốc", "Ẩn hoặc hiện văn bản gốc")
        val expandButton = createChipSegmentView("⋯", "Mở rộng chi tiết bản dịch")

        val segmentParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        container.addView(aiButton, segmentParams)
        container.addView(originalButton, segmentParams)
        container.addView(expandButton, segmentParams)

        val params = OverlayWindowSupport.createOverlayLayoutParams(
            width = 1,
            height = 1,
            flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        )

        val slot = ChipWindowSlot(
            root = container,
            backgroundDrawable = pillDrawable,
            aiButton = aiButton,
            originalButton = originalButton,
            expandButton = expandButton,
            params = params
        )

        aiButton.setOnClickListener {
            slot.boundBlock?.let(onChipAiClick)
        }
        originalButton.setOnClickListener {
            slot.boundBlock?.let { onChipToggleOriginal(it.block.id) }
        }
        expandButton.setOnClickListener {
            slot.boundBlock?.let(onChipExpandClick)
        }

        return slot
    }

    private fun createChipSegmentView(initialText: String, description: String): TextView {
        return TextView(overlayContext).apply {
            text = initialText
            contentDescription = description
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            maxLines = 1
            includeFontPadding = false
            isClickable = true
            isFocusable = false
        }
    }

    private fun applyLatestPopupState() {
        val nextState = synchronized(stateLock) {
            if (isDestroyed) null else latestPopupState
        }

        if (nextState == null) {
            tearDownPopupLocked()
            return
        }

        if (!OverlayWindowSupport.canDrawOverlays(overlayContext)) {
            return
        }

        popupComposeState.value = nextState

        if (popupHostView != null) {
            return
        }

        val owner = OverlayLifecycleOwner()
        val host = PopupHostLayout(overlayContext) {
            dismissDetailPopupFromUser()
        }.apply {
            isFocusable = true
            isFocusableInTouchMode = true
            requestFocus()
        }
        val composeView = ComposeView(overlayContext).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                val uiState = popupComposeState.value ?: return@setContent
                val metrics = OverlayWindowSupport.readScreenMetrics(overlayContext, windowManager)
                FloatingDetailPopupContent(
                    state = uiState,
                    isDarkTheme = metrics.isDarkTheme,
                    onDismiss = { dismissDetailPopupFromUser() },
                    onCopyTranslatedText = { copyTranslatedText(it) },
                    onAiRetranslate = { onChipAiClick(it) }
                )
            }
        }

        host.addView(
            composeView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        owner.attachToView(host)
        owner.moveToCreated()

        val params = OverlayWindowSupport.createOverlayLayoutParams(
            width = WindowManager.LayoutParams.MATCH_PARENT,
            height = WindowManager.LayoutParams.MATCH_PARENT,
            flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        )

        val added = OverlayWindowSupport.safeAddView(windowManager, host, params)
        if (added) {
            owner.moveToResumed()
            popupHostView = host
            popupLifecycleOwner = owner
        } else {
            owner.destroy()
        }
    }

    private fun dismissDetailPopupFromUser() {
        val hadPopup = synchronized(stateLock) {
            val wasOpen = latestPopupState != null
            latestPopupState = null
            wasOpen
        }
        runOnMain { applyLatestPopupState() }
        if (hadPopup) {
            onPopupDismissed()
        }
    }

    @VisibleForTesting
    internal fun triggerPopupBackDismissForTest() {
        dismissDetailPopupFromUser()
    }

    @VisibleForTesting
    internal fun copyTranslatedText(text: String) {
        val clipboard = overlayContext.getSystemService(ClipboardManager::class.java)
        if (clipboard == null) {
            showHintToast("Không thể truy cập khay nhớ tạm.")
            return
        }
        val copied = runCatching {
            clipboard.setPrimaryClip(ClipData.newPlainText("Bản dịch", text))
            true
        }.getOrDefault(false)
        if (copied) {
            showHintToast("Đã sao chép bản dịch.")
        } else {
            showHintToast("Không thể sao chép bản dịch.")
        }
    }

    private fun tearDownPopupLocked() {
        popupComposeState.value = null
        val host = popupHostView
        val owner = popupLifecycleOwner
        popupHostView = null
        popupLifecycleOwner = null
        if (host != null) {
            OverlayWindowSupport.safeRemoveView(windowManager, host)
        }
        owner?.destroy()
    }

    private data class CardRenderItem(
        val block: TranslatedBlock,
        val spec: CardLayoutSpec
    )

    private data class DetailPopupUiState(
        val block: TranslatedBlock,
        val isLoadingAi: Boolean,
        val errorMessage: String?
    )

    private class ChipWindowSlot(
        val root: LinearLayout,
        private val backgroundDrawable: GradientDrawable,
        private val aiButton: TextView,
        private val originalButton: TextView,
        private val expandButton: TextView,
        val params: WindowManager.LayoutParams
    ) {
        var isAttached: Boolean = false
        var boundBlock: TranslatedBlock? = null
            private set

        fun bind(
            block: TranslatedBlock,
            spec: CardLayoutSpec,
            useDarkTheme: Boolean,
            density: Float
        ) {
            boundBlock = block

            val bgColor = if (useDarkTheme) COLOR_CHIP_BG_DARK else COLOR_CHIP_BG_LIGHT
            val borderColor = if (block.engine == TranslationEngine.AI_CLOUD) {
                COLOR_ACCENT_TEAL
            } else if (useDarkTheme) {
                COLOR_CHIP_BORDER_DARK
            } else {
                COLOR_CHIP_BORDER_LIGHT
            }
            backgroundDrawable.setColor(bgColor)
            backgroundDrawable.setStroke((1f * density).toInt().coerceAtLeast(1), borderColor)

            val defaultText = if (useDarkTheme) COLOR_TEXT_LIGHT else COLOR_TEXT_DARK
            aiButton.setTextColor(
                if (block.engine == TranslationEngine.AI_CLOUD) COLOR_ACCENT_TEAL else defaultText
            )
            originalButton.text = if (block.showingOriginal) "Dịch" else "Gốc"
            originalButton.setTextColor(
                if (block.showingOriginal) COLOR_ACCENT_AMBER else defaultText
            )
            expandButton.text = "⋯"
            expandButton.setTextColor(
                if (spec.isTruncated) COLOR_ACCENT_TEAL else defaultText
            )
        }

        fun unbind() {
            boundBlock = null
        }
    }

    private class PopupHostLayout(
        context: Context,
        private val onBackPressed: () -> Unit
    ) : FrameLayout(context) {
        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                onBackPressed()
                return true
            }
            return super.dispatchKeyEvent(event)
        }
    }

    private class OverlayCardCanvasView(context: Context) : View(context) {

        private var renderItems: List<CardRenderItem> = emptyList()
        private var backgroundAlpha: Float = 0.88f
        private var useDarkTheme: Boolean = true

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }
        private val tempRectF = RectF()
        private val cachedLayouts = ArrayList<Pair<CardRenderItem, StaticLayout>>()

        fun updateCards(items: List<CardRenderItem>, alpha: Float, darkTheme: Boolean) {
            renderItems = items
            backgroundAlpha = alpha.coerceIn(0.2f, 1.0f)
            useDarkTheme = darkTheme
            rebuildLayouts()
            invalidate()
        }

        fun clearCards() {
            renderItems = emptyList()
            cachedLayouts.clear()
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (cachedLayouts.isEmpty()) return

            val density = resources.displayMetrics.density.coerceAtLeast(1f)
            val cornerRadius = CARD_CORNER_DP * density
            val alphaInt = (backgroundAlpha * 255f).toInt().coerceIn(40, 255)
            val baseBg = if (useDarkTheme) COLOR_CARD_BG_DARK else COLOR_CARD_BG_LIGHT
            bgPaint.color = (baseBg and 0x00FFFFFF) or (alphaInt shl 24)
            borderPaint.strokeWidth = 1f * density

            val textColor = if (useDarkTheme) COLOR_TEXT_LIGHT else COLOR_TEXT_DARK

            for ((item, staticLayout) in cachedLayouts) {
                val rect = item.spec.cardRect
                tempRectF.set(
                    rect.left.toFloat(),
                    rect.top.toFloat(),
                    rect.right.toFloat(),
                    rect.bottom.toFloat()
                )

                canvas.drawRoundRect(tempRectF, cornerRadius, cornerRadius, bgPaint)

                borderPaint.color = when {
                    item.block.engine == TranslationEngine.AI_CLOUD -> COLOR_ACCENT_TEAL
                    useDarkTheme -> COLOR_CARD_BORDER_DARK
                    else -> COLOR_CARD_BORDER_LIGHT
                }
                canvas.drawRoundRect(tempRectF, cornerRadius, cornerRadius, borderPaint)

                val padX = minOf(CARD_PAD_X_DP * density, rect.width * 0.05f)
                val padY = minOf(CARD_PAD_Y_DP * density, rect.height * 0.08f)

                canvas.save()
                canvas.clipRect(tempRectF)
                canvas.translate(rect.left + padX, rect.top + padY)
                staticLayout.paint.color = textColor
                staticLayout.draw(canvas)
                canvas.restore()
            }
        }

        private fun rebuildLayouts() {
            cachedLayouts.clear()
            val dm = resources.displayMetrics
            val density = dm.density.coerceAtLeast(1f)

            for (item in renderItems) {
                val rect = item.spec.cardRect
                if (!rect.isValid()) continue

                val padX = minOf(CARD_PAD_X_DP * density, rect.width * 0.05f)
                val padY = minOf(CARD_PAD_Y_DP * density, rect.height * 0.08f)
                val availWidth = (rect.width - 2f * padX).toInt().coerceAtLeast(1)
                val availHeight = (rect.height - 2f * padY).coerceAtLeast(1f)

                val paintCopy = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    textSize = TypedValue.applyDimension(
                        TypedValue.COMPLEX_UNIT_DIP,
                        item.spec.fontSizeSp,
                        dm
                    )
                }
                val lineSpacing = paintCopy.fontSpacing.coerceAtLeast(paintCopy.textSize * 1.15f)
                var builtLayout: StaticLayout? = null
                var builtForLines = 0
                val fittedLines = findFittingMaxLines(availHeight, lineSpacing) { candidateMaxLines ->
                    val candidate = buildStaticLayout(item.spec.displayText, paintCopy, availWidth, candidateMaxLines)
                    builtLayout = candidate
                    builtForLines = candidateMaxLines
                    candidate.height
                }

                val layout = if (builtForLines == fittedLines && builtLayout != null) {
                    builtLayout!!
                } else {
                    buildStaticLayout(item.spec.displayText, paintCopy, availWidth, fittedLines)
                }
                cachedLayouts.add(item to layout)
            }
        }

        private fun buildStaticLayout(
            text: CharSequence,
            paint: TextPaint,
            availWidth: Int,
            maxLines: Int
        ): StaticLayout {
            return StaticLayout.Builder
                .obtain(text, 0, text.length, paint, availWidth)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(0f, 1.0f)
                .setIncludePad(false)
                .setMaxLines(maxLines)
                .setEllipsize(TextUtils.TruncateAt.END)
                .build()
        }
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun FloatingDetailPopupContent(
        state: DetailPopupUiState,
        isDarkTheme: Boolean,
        onDismiss: () -> Unit,
        onCopyTranslatedText: (String) -> Unit,
        onAiRetranslate: (TranslatedBlock) -> Unit
    ) {
        var showOriginalText by remember(state.block.block.id) { mutableStateOf(false) }
        val colorScheme = if (isDarkTheme) darkColorScheme() else lightColorScheme()

        MaterialTheme(colorScheme = colorScheme) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.45f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss
                    ),
                contentAlignment = Alignment.Center
            ) {
                ElevatedCard(
                    modifier = Modifier
                        .padding(horizontal = 20.dp, vertical = 32.dp)
                        .widthIn(max = 420.dp)
                        .fillMaxWidth()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {}
                        ),
                    shape = RoundedCornerShape(20.dp),
                    elevation = CardDefaults.elevatedCardElevation(defaultElevation = 10.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.secondaryContainer
                                ) {
                                    Text(
                                        text = "${state.block.sourceLang.uppercase()} → VI",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (state.block.engine == TranslationEngine.AI_CLOUD) {
                                        MaterialTheme.colorScheme.primaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.surfaceVariant
                                    }
                                ) {
                                    Text(
                                        text = if (state.block.engine == TranslationEngine.AI_CLOUD) {
                                            "AI Tự nhiên"
                                        } else {
                                            "ML Kit Offline"
                                        },
                                        style = MaterialTheme.typography.labelMedium,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                            }
                            IconButton(
                                onClick = onDismiss,
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Đóng"
                                )
                            }
                        }

                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilledTonalButton(
                                onClick = { showOriginalText = !showOriginalText }
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Translate,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(if (showOriginalText) "Ẩn bản gốc" else "Hiện bản gốc")
                            }
                            FilledTonalButton(
                                onClick = { onCopyTranslatedText(state.block.translatedText) }
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ContentCopy,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Sao chép")
                            }
                        }

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 280.dp)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            SelectionContainer {
                                Text(
                                    text = state.block.translatedText,
                                    style = MaterialTheme.typography.bodyLarge
                                )
                            }

                            if (showOriginalText) {
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant
                                ) {
                                    Column(modifier = Modifier.padding(12.dp)) {
                                        Text(
                                            text = "Văn bản gốc",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Spacer(modifier = Modifier.height(4.dp))
                                        SelectionContainer {
                                            Text(
                                                text = state.block.block.text,
                                                style = MaterialTheme.typography.bodyMedium
                                            )
                                        }
                                    }
                                }
                            }

                            if (state.isLoadingAi) {
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(18.dp),
                                            strokeWidth = 2.dp
                                        )
                                        Text(
                                            text = "Đang dịch tự nhiên bằng AI...",
                                            style = MaterialTheme.typography.bodyMedium
                                        )
                                    }
                                }
                            } else if (!state.errorMessage.isNullOrBlank()) {
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.errorContainer
                                ) {
                                    Text(
                                        text = state.errorMessage,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                        modifier = Modifier.padding(12.dp)
                                    )
                                }
                            } else if (!state.block.slangNote.isNullOrBlank()) {
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.tertiaryContainer
                                ) {
                                    Column(modifier = Modifier.padding(12.dp)) {
                                        Text(
                                            text = "Giải thích tiếng lóng & ngữ cảnh",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onTertiaryContainer
                                        )
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = state.block.slangNote,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onTertiaryContainer
                                        )
                                    }
                                }
                            }
                        }

                        HorizontalDivider()

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedButton(onClick = onDismiss) {
                                Text("Đóng")
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Button(
                                enabled = !state.isLoadingAi,
                                onClick = { onAiRetranslate(state.block) }
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.AutoAwesome,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = if (state.block.engine == TranslationEngine.AI_CLOUD) {
                                        "Dịch lại AI"
                                    } else {
                                        "Dịch bằng AI"
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    private companion object {
        const val MAX_CHIP_POOL = 24
        const val CHIP_WIDTH_DP = 104f
        const val CHIP_HEIGHT_DP = 26f
        const val MIN_CHIP_WIDTH_PX = 132
        const val MIN_CHIP_HEIGHT_PX = 52
        const val CHIP_CORNER_DP = 13f
        const val CARD_CORNER_DP = 8f
        const val CARD_PAD_X_DP = 6f
        const val CARD_PAD_Y_DP = 4f

        val COLOR_CARD_BG_DARK = Color.parseColor("#111827")
        val COLOR_CARD_BG_LIGHT = Color.parseColor("#FFFFFF")
        val COLOR_CARD_BORDER_DARK = Color.parseColor("#334155")
        val COLOR_CARD_BORDER_LIGHT = Color.parseColor("#CBD5E1")
        val COLOR_CHIP_BG_DARK = Color.parseColor("#EE1E293B")
        val COLOR_CHIP_BG_LIGHT = Color.parseColor("#F5F8FAFC")
        val COLOR_CHIP_BORDER_DARK = Color.parseColor("#475569")
        val COLOR_CHIP_BORDER_LIGHT = Color.parseColor("#94A3B8")
        val COLOR_TEXT_LIGHT = Color.parseColor("#F8FAFC")
        val COLOR_TEXT_DARK = Color.parseColor("#0F172A")
        val COLOR_ACCENT_TEAL = Color.parseColor("#14B8A6")
        val COLOR_ACCENT_AMBER = Color.parseColor("#F59E0B")
    }
}
