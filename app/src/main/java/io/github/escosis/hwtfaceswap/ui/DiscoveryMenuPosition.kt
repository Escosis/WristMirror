package io.github.escosis.hwtfaceswap.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.PopupPositionProvider

/** 菜单显示在触发图标下方并按尾端对齐。 */
internal object DiscoveryMenuPosition : PopupPositionProvider {
    override fun getMargins(): PaddingValues = PaddingValues(start = 20.dp)

    override fun calculatePosition(
        anchorBounds: IntRect,
        windowBounds: IntRect,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
        popupMargin: IntRect,
        alignment: PopupPositionProvider.Align,
    ): IntOffset {
        val x = if (layoutDirection == LayoutDirection.Ltr)
            anchorBounds.right - popupContentSize.width - popupMargin.right
        else anchorBounds.left + popupMargin.left
        val y = anchorBounds.bottom + popupMargin.top
        val rightmost = maxOf(windowBounds.left, windowBounds.right - popupContentSize.width - popupMargin.right)
        val bottommost = windowBounds.bottom - popupContentSize.height - popupMargin.bottom
        val topmost = minOf(windowBounds.top + popupMargin.top, bottommost)
        return IntOffset(x.coerceIn(windowBounds.left, rightmost), y.coerceIn(topmost, bottommost))
    }
}
