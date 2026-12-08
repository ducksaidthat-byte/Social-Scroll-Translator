package com.livetrans.social.overlay

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.VisibleForTesting
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ImageSearch
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlin.math.hypot

internal enum class BubbleTapAction {
    CONSUME_MENU_DISMISSAL,
    TOGGLE_FAN_MENU,
    TOGGLE_LIVE
}

internal class BubbleGestureStateMachine(
    private val sameGestureOutsideWindowMs: Long = 80L
) {
    private var lastOutsideDismissTimeMs: Long = Long.MIN_VALUE
    private var suppressTapForMenuDismissal: Boolean = false

    fun onMenuDismissedByOutsideTouch(nowMs: Long) {
        lastOutsideDismissTimeMs = nowMs
    }

    fun onBubbleTouchDown(nowMs: Long, isMenuCurrentlyOpen: Boolean) {
        val elapsedSinceOutside = if (lastOutsideDismissTimeMs == Long.MIN_VALUE) {
            Long.MAX_VALUE
        } else {
            nowMs - lastOutsideDismissTimeMs
        }
        val dismissedJustBeforeDown = elapsedSinceOutside in 0L..sameGestureOutsideWindowMs
        suppressTapForMenuDismissal = isMenuCurrentlyOpen || dismissedJustBeforeDown
        if (dismissedJustBeforeDown) {
            lastOutsideDismissTimeMs = Long.MIN_VALUE
        }
    }

    fun onBubbleTapUp(tappedMenuZone: Boolean, isMenuCurrentlyOpen: Boolean): BubbleTapAction {
        val shouldConsume = suppressTapForMenuDismissal || isMenuCurrentlyOpen
        suppressTapForMenuDismissal = false
        lastOutsideDismissTimeMs = Long.MIN_VALUE
        return when {
            shouldConsume -> BubbleTapAction.CONSUME_MENU_DISMISSAL
            tappedMenuZone -> BubbleTapAction.TOGGLE_FAN_MENU
            else -> BubbleTapAction.TOGGLE_LIVE
        }
    }

    fun onBubbleDragOrCancel() {
        suppressTapForMenuDismissal = false
    }
}

/**
 * Edge-snapping, idle-dimming floating bubble controller with quick live toggle (single tap)
 * and a compact fan menu (long press or menu dots tap) for OCR toggle, 1-shot AI screen
 * translation, and Settings navigation.
 */
class FloatingBubbleController(
    context: Context,
    private val onToggleLive: () -> Unit,
    private val onToggleOcr: () -> Unit,
    private val onOneShotAiScreen: () -> Unit,
    private val onOpenSettings: () -> Unit
) {

    private val overlayContext: Context = OverlayWindowSupport.createOverlayWindowContext(context)
    private val windowManager: WindowManager? = OverlayWindowSupport.resolveWindowManager(overlayContext)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val stateLock = Any()
    private val gestureStateMachine = BubbleGestureStateMachine()

    private var bubbleView: BubbleRootView? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var isBubbleAttached: Boolean = false

    private var menuHostView: FanMenuHostLayout? = null
    private var menuLifecycleOwner: OverlayLifecycleOwner? = null

    private var snapAnimator: ValueAnimator? = null
    private var isDestroyed: Boolean = false

    private val isLiveActiveState = mutableStateOf(false)
    private val isOcrEnabledState = mutableStateOf(false)

    private val idleDimRunnable = Runnable {
        bubbleView?.let { view ->
            if (isBubbleAttached && menuHostView == null) {
                view.animate().alpha(IDLE_ALPHA).setDuration(FADE_ANIM_MS).start()
            }
        }
    }

    val isShowing: Boolean
        get() = synchronized(stateLock) { isBubbleAttached }

    fun show() {
        synchronized(stateLock) {
            if (isDestroyed) return
        }
        runOnMain { showInternal() }
    }

    fun hide() {
        runOnMain { hideInternal() }
    }

    fun destroy() {
        synchronized(stateLock) {
            isDestroyed = true
        }
        runOnMain {
            hideInternal()
            bubbleView = null
            bubbleParams = null
        }
    }

    fun updateState(isLiveActive: Boolean, isOcrEnabled: Boolean) {
        isLiveActiveState.value = isLiveActive
        isOcrEnabledState.value = isOcrEnabled
        runOnMain {
            bubbleView?.updateVisualState(isLiveActive, isOcrEnabled)
        }
    }

    @VisibleForTesting
    internal fun isBubbleVisible(): Boolean = isBubbleAttached && bubbleView?.visibility == View.VISIBLE

    @VisibleForTesting
    internal fun isMenuVisible(): Boolean = menuHostView != null

    @VisibleForTesting
    internal fun currentBubblePosition(): Pair<Int, Int>? = bubbleParams?.let { it.x to it.y }

    @VisibleForTesting
    internal fun triggerBubbleTapForTest() {
        runOnMain {
            if (menuHostView != null) {
                dismissFanMenu()
            } else {
                onToggleLive()
            }
        }
    }

    @VisibleForTesting
    internal fun triggerBubbleLongPressForTest() {
        runOnMain {
            if (!isBubbleAttached) return@runOnMain
            openFanMenu()
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private fun showInternal() {
        synchronized(stateLock) {
            if (isDestroyed) return
        }
        if (!OverlayWindowSupport.canDrawOverlays(overlayContext)) return

        if (isBubbleAttached) {
            bubbleView?.visibility = View.VISIBLE
            scheduleIdleDim()
            return
        }

        val metrics = OverlayWindowSupport.readScreenMetrics(overlayContext, windowManager)
        val density = metrics.density
        val bubbleW = OverlayWindowSupport.dpToPx(BUBBLE_WIDTH_DP, density)
        val bubbleH = OverlayWindowSupport.dpToPx(BUBBLE_HEIGHT_DP, density)
        val edgeMargin = OverlayWindowSupport.dpToPx(EDGE_MARGIN_DP, density)

        val view = bubbleView ?: createBubbleView(density).also { bubbleView = it }
        view.updateVisualState(isLiveActiveState.value, isOcrEnabledState.value)
        view.alpha = 1.0f

        val params = bubbleParams ?: OverlayWindowSupport.createOverlayLayoutParams(
            width = bubbleW,
            height = bubbleH,
            flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            x = (metrics.width - bubbleW - edgeMargin).coerceAtLeast(0),
            y = (metrics.height * INITIAL_Y_FRACTION).toInt().coerceIn(
                metrics.statusBarHeight + edgeMargin,
                (metrics.height - bubbleH - metrics.navBarHeight - edgeMargin).coerceAtLeast(0)
            )
        ).also { bubbleParams = it }

        val added = OverlayWindowSupport.safeAddView(windowManager, view, params)
        synchronized(stateLock) {
            isBubbleAttached = added
        }
        if (added) {
            scheduleIdleDim()
        }
    }

    private fun hideInternal() {
        mainHandler.removeCallbacks(idleDimRunnable)
        snapAnimator?.cancel()
        snapAnimator = null
        bubbleView?.animate()?.cancel()
        gestureStateMachine.onBubbleDragOrCancel()
        dismissFanMenu()
        val view = bubbleView
        if (isBubbleAttached && view != null) {
            OverlayWindowSupport.safeRemoveView(windowManager, view)
        }
        synchronized(stateLock) {
            isBubbleAttached = false
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createBubbleView(density: Float): BubbleRootView {
        val view = BubbleRootView(overlayContext, density)
        val touchSlop = ViewConfiguration.get(overlayContext).scaledTouchSlop.toFloat()

        var downRawX = 0f
        var downRawY = 0f
        var downLocalY = 0f
        var startX = 0
        var startY = 0
        var isDragging = false
        var longPressTriggered = false

        val longPressRunnable = Runnable {
            if (!isDragging && isBubbleAttached) {
                longPressTriggered = true
                gestureStateMachine.onBubbleDragOrCancel()
                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                toggleFanMenu()
            }
        }

        view.setOnTouchListener { v, event ->
            val params = bubbleParams ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    cancelIdleDimAndSnap()
                    view.alpha = 1.0f
                    gestureStateMachine.onBubbleTouchDown(
                        nowMs = SystemClock.uptimeMillis(),
                        isMenuCurrentlyOpen = menuHostView != null
                    )
                    downRawX = event.rawX
                    downRawY = event.rawY
                    downLocalY = event.y
                    startX = params.x
                    startY = params.y
                    isDragging = false
                    longPressTriggered = false
                    mainHandler.postDelayed(longPressRunnable, LONG_PRESS_TIMEOUT_MS)
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!isDragging && hypot(dx.toDouble(), dy.toDouble()) > touchSlop) {
                        isDragging = true
                        mainHandler.removeCallbacks(longPressRunnable)
                        gestureStateMachine.onBubbleDragOrCancel()
                        dismissFanMenu()
                    }
                    if (isDragging) {
                        val metrics = OverlayWindowSupport.readScreenMetrics(overlayContext, windowManager)
                        val maxX = (metrics.width - params.width).coerceAtLeast(0)
                        val minY = metrics.statusBarHeight
                        val maxY = (metrics.height - params.height - metrics.navBarHeight).coerceAtLeast(minY)
                        params.x = (startX + dx).toInt().coerceIn(0, maxX)
                        params.y = (startY + dy).toInt().coerceIn(minY, maxY)
                        OverlayWindowSupport.safeUpdateViewLayout(windowManager, view, params)
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    if (longPressTriggered) {
                        return@setOnTouchListener true
                    }
                    if (isDragging) {
                        gestureStateMachine.onBubbleDragOrCancel()
                        snapToNearestEdge(params, view)
                        scheduleIdleDim()
                    } else {
                        v.performClick()
                        val tappedMenuZone = view.height > 0 && downLocalY >= view.menuTapThresholdY()
                        when (gestureStateMachine.onBubbleTapUp(tappedMenuZone, menuHostView != null)) {
                            BubbleTapAction.CONSUME_MENU_DISMISSAL -> {
                                if (menuHostView != null) {
                                    dismissFanMenu()
                                }
                                scheduleIdleDim()
                            }
                            BubbleTapAction.TOGGLE_FAN_MENU -> toggleFanMenu()
                            BubbleTapAction.TOGGLE_LIVE -> {
                                onToggleLive()
                                scheduleIdleDim()
                            }
                        }
                    }
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    gestureStateMachine.onBubbleDragOrCancel()
                    if (isDragging) {
                        snapToNearestEdge(params, view)
                    }
                    scheduleIdleDim()
                    true
                }

                else -> false
            }
        }
        return view
    }

    private fun snapToNearestEdge(params: WindowManager.LayoutParams, view: View) {
        val metrics = OverlayWindowSupport.readScreenMetrics(overlayContext, windowManager)
        val edgeMargin = OverlayWindowSupport.dpToPx(EDGE_MARGIN_DP, metrics.density)
        val centerX = params.x + params.width / 2
        val targetX = if (centerX < metrics.width / 2) {
            edgeMargin.coerceAtMost((metrics.width - params.width).coerceAtLeast(0))
        } else {
            (metrics.width - params.width - edgeMargin).coerceAtLeast(0)
        }

        snapAnimator?.cancel()
        val startX = params.x
        if (startX == targetX) return

        snapAnimator = ValueAnimator.ofInt(startX, targetX).apply {
            duration = SNAP_ANIM_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                if (!isBubbleAttached) return@addUpdateListener
                params.x = anim.animatedValue as Int
                OverlayWindowSupport.safeUpdateViewLayout(windowManager, view, params)
            }
            start()
        }
    }

    private fun cancelIdleDimAndSnap() {
        mainHandler.removeCallbacks(idleDimRunnable)
        snapAnimator?.cancel()
        snapAnimator = null
        bubbleView?.animate()?.cancel()
    }

    private fun scheduleIdleDim() {
        mainHandler.removeCallbacks(idleDimRunnable)
        if (isBubbleAttached && menuHostView == null) {
            mainHandler.postDelayed(idleDimRunnable, IDLE_DIM_DELAY_MS)
        }
    }

    private fun toggleFanMenu() {
        if (menuHostView != null) {
            dismissFanMenu()
            scheduleIdleDim()
        } else {
            openFanMenu()
        }
    }

    private fun openFanMenu() {
        if (!isBubbleAttached || menuHostView != null) return
        if (!OverlayWindowSupport.canDrawOverlays(overlayContext)) return
        val bParams = bubbleParams ?: return

        cancelIdleDimAndSnap()
        bubbleView?.alpha = 1.0f

        val metrics = OverlayWindowSupport.readScreenMetrics(overlayContext, windowManager)
        val density = metrics.density
        val menuWidthPx = OverlayWindowSupport.dpToPx(FAN_MENU_WIDTH_DP, density)
        val estMenuHeightPx = OverlayWindowSupport.dpToPx(FAN_MENU_EST_HEIGHT_DP, density)
        val gapPx = OverlayWindowSupport.dpToPx(FAN_MENU_GAP_DP, density)
        val marginPx = OverlayWindowSupport.dpToPx(EDGE_MARGIN_DP, density)

        val bubbleCenterX = bParams.x + bParams.width / 2
        val maxMenuX = (metrics.width - menuWidthPx - marginPx).coerceAtLeast(marginPx)
        val menuX = if (bubbleCenterX >= metrics.width / 2) {
            (bParams.x - menuWidthPx - gapPx).coerceIn(marginPx, maxMenuX)
        } else {
            (bParams.x + bParams.width + gapPx).coerceIn(marginPx, maxMenuX)
        }

        val minMenuY = metrics.statusBarHeight + marginPx
        val maxMenuY = (metrics.height - estMenuHeightPx - metrics.navBarHeight - marginPx).coerceAtLeast(minMenuY)
        val menuY = bParams.y.coerceIn(minMenuY, maxMenuY)

        val owner = OverlayLifecycleOwner()
        val host = FanMenuHostLayout(overlayContext) {
            gestureStateMachine.onMenuDismissedByOutsideTouch(SystemClock.uptimeMillis())
            dismissFanMenu()
            scheduleIdleDim()
        }
        val composeView = ComposeView(overlayContext).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                FanMenuContent(
                    isDarkTheme = metrics.isDarkTheme,
                    isLiveActive = isLiveActiveState.value,
                    isOcrEnabled = isOcrEnabledState.value,
                    onToggleLiveClick = {
                        dismissFanMenu()
                        onToggleLive()
                        scheduleIdleDim()
                    },
                    onToggleOcrClick = {
                        dismissFanMenu()
                        onToggleOcr()
                        scheduleIdleDim()
                    },
                    onOneShotAiClick = {
                        dismissFanMenu()
                        onOneShotAiScreen()
                        scheduleIdleDim()
                    },
                    onOpenSettingsClick = {
                        dismissFanMenu()
                        onOpenSettings()
                        scheduleIdleDim()
                    }
                )
            }
        }

        host.addView(
            composeView,
            FrameLayout.LayoutParams(
                menuWidthPx,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        owner.attachToView(host)
        owner.moveToCreated()

        val menuParams = OverlayWindowSupport.createOverlayLayoutParams(
            width = menuWidthPx,
            height = WindowManager.LayoutParams.WRAP_CONTENT,
            flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            x = menuX,
            y = menuY
        )

        val added = OverlayWindowSupport.safeAddView(windowManager, host, menuParams)
        if (added) {
            owner.moveToResumed()
            menuHostView = host
            menuLifecycleOwner = owner
        } else {
            owner.destroy()
        }
    }

    private fun dismissFanMenu() {
        val host = menuHostView
        val owner = menuLifecycleOwner
        menuHostView = null
        menuLifecycleOwner = null
        if (host != null) {
            OverlayWindowSupport.safeRemoveView(windowManager, host)
        }
        owner?.destroy()
    }

    private class FanMenuHostLayout(
        context: Context,
        private val onOutsideTap: () -> Unit
    ) : FrameLayout(context) {
        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                onOutsideTap()
                return true
            }
            return super.onTouchEvent(event)
        }
    }

    private class BubbleRootView(
        context: Context,
        private val density: Float
    ) : LinearLayout(context) {

        private val pillDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = (BUBBLE_WIDTH_DP / 2f) * density
        }
        private val primaryLabel: TextView
        private val statusLabel: TextView
        private val menuHintLabel: TextView

        init {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            background = pillDrawable
            elevation = 6f * density
            val pad = (4f * density).toInt()
            setPadding(pad, pad, pad, pad)

            primaryLabel = TextView(context).apply {
                text = "Dịch"
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                includeFontPadding = false
            }
            statusLabel = TextView(context).apply {
                text = "TẮT"
                gravity = Gravity.CENTER
                setTextColor(COLOR_STATUS_OFF)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f)
                maxLines = 1
                includeFontPadding = false
            }
            menuHintLabel = TextView(context).apply {
                text = "•••"
                gravity = Gravity.CENTER
                setTextColor(COLOR_MENU_DOTS)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                includeFontPadding = false
            }

            addView(primaryLabel, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.3f))
            addView(statusLabel, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 0.9f))
            addView(menuHintLabel, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f))
        }

        fun menuTapThresholdY(): Float {
            return height * MENU_ZONE_START_FRACTION
        }

        fun updateVisualState(isLiveActive: Boolean, isOcrEnabled: Boolean) {
            val bgColor = if (isLiveActive) COLOR_BUBBLE_ACTIVE else COLOR_BUBBLE_PAUSED
            val borderColor = if (isOcrEnabled) COLOR_OCR_BORDER else COLOR_DEFAULT_BORDER
            pillDrawable.setColor(bgColor)
            pillDrawable.setStroke((1.5f * density).toInt().coerceAtLeast(1), borderColor)
            statusLabel.text = when {
                isLiveActive && isOcrEnabled -> "LIVE+OCR"
                isLiveActive -> "LIVE"
                else -> "TẮT"
            }
            statusLabel.setTextColor(if (isLiveActive) COLOR_STATUS_ON else COLOR_STATUS_OFF)
        }

        override fun performClick(): Boolean {
            return super.performClick()
        }
    }

    @Composable
    private fun FanMenuContent(
        isDarkTheme: Boolean,
        isLiveActive: Boolean,
        isOcrEnabled: Boolean,
        onToggleLiveClick: () -> Unit,
        onToggleOcrClick: () -> Unit,
        onOneShotAiClick: () -> Unit,
        onOpenSettingsClick: () -> Unit
    ) {
        val colorScheme = if (isDarkTheme) darkColorScheme() else lightColorScheme()
        MaterialTheme(colorScheme = colorScheme) {
            ElevatedCard(
                shape = RoundedCornerShape(16.dp),
                elevation = CardDefaults.elevatedCardElevation(defaultElevation = 8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    FanMenuRow(
                        icon = Icons.Rounded.Translate,
                        label = "Dịch live",
                        badgeText = if (isLiveActive) "BẬT" else "TẮT",
                        badgeHighlighted = isLiveActive,
                        onClick = onToggleLiveClick
                    )
                    HorizontalDivider()
                    FanMenuRow(
                        icon = Icons.Rounded.ImageSearch,
                        label = "Dịch ảnh (OCR)",
                        badgeText = if (isOcrEnabled) "BẬT" else "TẮT",
                        badgeHighlighted = isOcrEnabled,
                        onClick = onToggleOcrClick
                    )
                    HorizontalDivider()
                    FanMenuRow(
                        icon = Icons.Rounded.AutoAwesome,
                        label = "Dịch màn hình AI",
                        badgeText = "1 lần",
                        badgeHighlighted = false,
                        onClick = onOneShotAiClick
                    )
                    HorizontalDivider()
                    FanMenuRow(
                        icon = Icons.Rounded.Settings,
                        label = "Mở cài đặt",
                        badgeText = null,
                        badgeHighlighted = false,
                        onClick = onOpenSettingsClick
                    )
                }
            }
        }
    }

    @Composable
    private fun FanMenuRow(
        icon: ImageVector,
        label: String,
        badgeText: String?,
        badgeHighlighted: Boolean,
        onClick: () -> Unit
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
            }
            if (badgeText != null) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = if (badgeHighlighted) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    }
                ) {
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (badgeHighlighted) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
        }
    }

    private companion object {
        const val BUBBLE_WIDTH_DP = 52f
        const val BUBBLE_HEIGHT_DP = 68f
        const val EDGE_MARGIN_DP = 8f
        const val INITIAL_Y_FRACTION = 0.35f
        const val MENU_ZONE_START_FRACTION = 0.68f

        const val LONG_PRESS_TIMEOUT_MS = 420L
        const val SNAP_ANIM_MS = 200L
        const val IDLE_DIM_DELAY_MS = 3000L
        const val FADE_ANIM_MS = 250L
        const val IDLE_ALPHA = 0.55f

        const val FAN_MENU_WIDTH_DP = 224f
        const val FAN_MENU_EST_HEIGHT_DP = 200f
        const val FAN_MENU_GAP_DP = 10f

        val COLOR_BUBBLE_ACTIVE = Color.parseColor("#0F766E")
        val COLOR_BUBBLE_PAUSED = Color.parseColor("#334155")
        val COLOR_OCR_BORDER = Color.parseColor("#38BDF8")
        val COLOR_DEFAULT_BORDER = Color.parseColor("#94A3B8")
        val COLOR_STATUS_ON = Color.parseColor("#A7F3D0")
        val COLOR_STATUS_OFF = Color.parseColor("#CBD5E1")
        val COLOR_MENU_DOTS = Color.parseColor("#E2E8F0")
    }
}
