package com.livetrans.social.accessibility

import com.livetrans.social.model.RectBounds

data class NodeSnapshot(
    val text: String,
    val bounds: RectBounds,
    val className: String?,
    val viewIdResourceName: String?,
    val isVisibleToUser: Boolean,
    val isClickableButton: Boolean = false
)

data class ScreenInsets(
    val screenWidth: Int,
    val screenHeight: Int,
    val statusBarHeight: Int,
    val navBarHeight: Int
)
