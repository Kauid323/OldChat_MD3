package com.yhchat.canary.ui.components

import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
internal data class NavigationItem(val id: String, val title: String, val icon: androidx.compose.ui.graphics.vector.ImageVector)
/**
 * 导航项图标，[hasBadge] 为 true 时在右上角叠一个红点
 */
@Composable
private fun NavItemIcon(
    item: NavigationItem,
    hasBadge: Boolean
) {
    if (hasBadge) {
        BadgedBox(badge = { Badge() }) {
            Icon(item.icon, contentDescription = item.title)
        }
    } else {
        Icon(item.icon, contentDescription = item.title)
    }
}
/**
 * 带动画的底部导航栏 - 支持滚动时自动隐藏
 * 参考LibChecker的实现：使用offset让整个导航栏滑出屏幕
 *
 * LibChecker使用HideBottomViewOnScrollBehavior，内部动画参数：
 * - 时长: 225ms (ENTER_ANIMATION_DURATION / EXIT_ANIMATION_DURATION)
 * - 插值器: FastOutSlowInInterpolator (Material标准缓动)
 */
@Composable
internal fun AnimatedBottomNavigationBar(
    currentScreen: String,
    visibleItems: List<NavigationItem>,
    onScreenChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    isVisible: Boolean = true,
    badgeItemIds: Set<String> = emptySet()
) {
    // 使用Material风格的tween动画，模拟LibChecker的HideBottomViewOnScrollBehavior
    // LinearOutSlowInEasing = 缓出效果，更有缓冲感
    val offsetY by animateDpAsState(
        targetValue = if (isVisible) 0.dp else 100.dp + androidx.compose.foundation.layout.WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
        animationSpec = tween(
            durationMillis = 275, // 加长动画时长，增加缓冲感
            easing = LinearOutSlowInEasing // 缓出效果，从匀速到慢速
        ),
        label = "navBarOffset"
    )

    NavigationBar(
        modifier = modifier.offset(y = offsetY)
    ) {
        visibleItems.forEach { item ->
            NavigationBarItem(
                icon = { NavItemIcon(item, item.id in badgeItemIds) },
                label = { Text(item.title) },
                selected = currentScreen == item.id,
                onClick = {
                    onScreenChange(item.id)
                }
            )
        }
    }
}
