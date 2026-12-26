package io.github.escosis.hwtfaceswap.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.escosis.hwtfaceswap.AppUiState
import io.github.escosis.hwtfaceswap.NearbyWatch
import io.github.escosis.hwtfaceswap.R
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.DropdownImpl
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton as MiuixIconButton
import top.yukonga.miuix.kmp.basic.ListPopupColumn
import top.yukonga.miuix.kmp.basic.PopupPositionProvider
import top.yukonga.miuix.kmp.basic.PullToRefresh
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.rememberPullToRefreshState
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.basic.ArrowRight
import top.yukonga.miuix.kmp.icon.basic.Close
import top.yukonga.miuix.kmp.overlay.OverlayListPopup
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 分组依据：历史来自成功连接记录，配对来自系统，名称仅用于筛选。 */
internal data class DiscoverySections(
    val history: List<NearbyWatch>,
    val bonded: List<NearbyWatch>,
    val available: List<NearbyWatch>,
) {
    val isEmpty: Boolean get() = history.isEmpty() && bonded.isEmpty() && available.isEmpty()
}

private const val UNNAMED = "未命名设备"

/** 未命名设备显示地址，其余只显示名称。 */
internal fun discoveryLabel(device: NearbyWatch): String =
    device.name.trim().takeIf { it.isNotEmpty() && it != UNNAMED } ?: device.address

internal fun classifyDiscovery(state: AppUiState, showAll: Boolean, query: String): DiscoverySections {
    val filter = query.trim()
    fun matches(device: NearbyWatch) = filter.isBlank() ||
        device.name.contains(filter, ignoreCase = true) || device.address.contains(filter, ignoreCase = true)
    val historyAddresses = HashSet<String>()
    val history = state.savedDevices
        .filter { historyAddresses.add(it.address.lowercase()) }
        .map { it.nearby().copy(bonded = false) }
        .filter(::matches)
    // 开关同时作用于已配对与可用设备。
    val candidates = state.devices
        .filterNot { it.address.lowercase() in historyAddresses }
        .filter { showAll || it.likelyHuawei }
        .filter(::matches)
    return DiscoverySections(
        history = history,
        bonded = candidates.filter { it.bonded },
        available = candidates.filterNot { it.bonded },
    )
}

/**
 * 设备发现页：顶部栏放置扫描与筛选，搜索条位于标题下方，内容按分组列出。
 */
@Composable
internal fun DiscoveryScreen(
    state: AppUiState,
    showAll: Boolean,
    query: String,
    onShowAllChange: (Boolean) -> Unit,
    onQueryChange: (String) -> Unit,
    onScan: () -> Unit,
    onChoose: (NearbyWatch) -> Unit,
    onBack: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    val sections = classifyDiscovery(state, showAll, query)
    val canChoose = canSelectWatch(state)
    val listState = rememberLazyListState()
    val pullState = rememberPullToRefreshState()
    CollapsingPage(
        title = "添加设备",
        fullscreen = true,
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(
                    painter = painterResource(R.drawable.ic_keyboard_backspace),
                    contentDescription = "返回",
                    modifier = Modifier.size(24.dp),
                    tint = MiuixTheme.colorScheme.onSurface,
                )
            }
        },
        // 搜索条位于标题栏下方。
        scrollingBottomContent = { collapsedFraction ->
            PageSearchBar(
                placeholder = "设备名称或蓝牙地址",
                query = query,
                onQueryChange = onQueryChange,
                collapsedFraction = collapsedFraction,
                enabled = canChoose,
            )
        },
        actions = {
            // 右上角：扫描与筛选。
            MiuixIconButton(
                onClick = {
                    if (state.scanning || canChoose) {
                        focusManager.clearFocus()
                        onScan()
                    }
                },
                enabled = state.scanning || canChoose,
            ) {
                if (state.scanning) {
                    Icon(
                        MiuixIcons.Basic.Close,
                        contentDescription = "停止搜索",
                        tint = MiuixTheme.colorScheme.onSurface,
                    )
                } else {
                    Icon(
                        WatchIcons.Refresh,
                        contentDescription = "搜索设备",
                        tint = MiuixTheme.colorScheme.onSurface,
                    )
                }
            }
            Box {
                val showFilter = remember { mutableStateOf(false) }
                OverlayListPopup(
                    show = showFilter.value,
                    popupPositionProvider = DiscoveryMenuPosition,
                    alignment = PopupPositionProvider.Align.TopEnd,
                    onDismissRequest = { showFilter.value = false },
                    content = {
                        ListPopupColumn {
                            DropdownImpl(
                                text = "显示所有设备",
                                optionSize = 1,
                                isSelected = showAll,
                                index = 0,
                                onSelectedIndexChange = {
                                    showFilter.value = false
                                    if (canChoose) onShowAllChange(!showAll)
                                },
                            )
                        }
                    },
                )
                MiuixIconButton(
                    onClick = { showFilter.value = true },
                    holdDownState = showFilter.value,
                    enabled = canChoose,
                ) {
                    Icon(
                        WatchIcons.MoreCircle,
                        contentDescription = "筛选设备",
                        tint = MiuixTheme.colorScheme.onSurface,
                    )
                }
            }
        },
    ) { insets, scrollModifier ->
        // 下拉只播放一次动画（不锁住滑动），但会发起同一轮扫描；
        // 四段文案必须显式给出，否则回落到内置英文。
        PullToRefresh(
            isRefreshing = false,
            pullToRefreshState = pullState,
            onRefresh = { if (canChoose && !state.scanning) onScan() },
            refreshTexts = listOf("下拉刷新", "松开刷新", "正在刷新", "刷新完成"),
            contentPadding = PaddingValues(top = insets.calculateTopPadding() + 6.dp),
        ) {
        LazyColumn(
            state = listState,
            modifier = scrollModifier.fillMaxSize().consumeWindowInsets(insets),
            contentPadding = PaddingValues(
                top = insets.calculateTopPadding() + 6.dp,
                start = 12.dp, end = 12.dp,
                bottom = insets.calculateBottomPadding() + 12.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            section("history", "历史设备", "（本应用成功连接过的设备）", sections.history, canChoose, onChoose)
            section("bonded", "已配对设备", null, sections.bonded, canChoose, onChoose)
            section("available", "可用设备", null, sections.available, canChoose, onChoose)
        }
        }
    }
}

/** 同组共用一个卡片，条目之间用分隔线。 */
private fun androidx.compose.foundation.lazy.LazyListScope.section(
    key: String,
    title: String,
    subtitle: String?,
    devices: List<NearbyWatch>,
    canChoose: Boolean,
    onChoose: (NearbyWatch) -> Unit,
) {
    item(key = "${key}_heading") { DiscoverySectionHeading(title, subtitle) }
    item(key = "${key}_group") {
        if (devices.isEmpty()) {
            EmptyCard(title = "无匹配设备", message = "", icon = WatchIcons.Search)
        } else Card(Modifier.fillMaxWidth()) {
            Column {
                devices.forEachIndexed { index, device ->
                    if (index > 0) {
                        HorizontalDivider(
                            modifier = Modifier.padding(start = 16.dp),
                            thickness = 0.5.dp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.2f),
                        )
                    }
                    DeviceChoiceRow(device, canChoose, onChoose)
                }
            }
        }
    }
}

/** 标题与副标题底部对齐。 */
@Composable
private fun DiscoverySectionHeading(title: String, subtitle: String?) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 8.dp, top = 10.dp, bottom = 8.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        Text(
            title,
            style = MiuixTheme.textStyles.title3,
            color = MiuixTheme.colorScheme.onBackground,
            modifier = Modifier.semantics { heading() },
        )
        if (subtitle != null) {
            Text(
                subtitle,
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(start = 6.dp),
            )
        }
    }
}

/** 单行显示设备名称或地址。 */
@Composable
private fun DeviceChoiceRow(device: NearbyWatch, enabled: Boolean, onChoose: (NearbyWatch) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, enabled = enabled) { if (enabled) onChoose(device) }
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = discoveryLabel(device).uiText(),
            modifier = Modifier.weight(1f),
            style = MiuixTheme.textStyles.body1,
            color = if (enabled) MiuixTheme.colorScheme.onSurface else MiuixTheme.colorScheme.onSurfaceVariantSummary,
            softWrap = true,
        )
        if (enabled) {
            Icon(
                MiuixIcons.Basic.ArrowRight,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = MiuixTheme.colorScheme.onSurfaceVariantActions,
            )
        }
    }
}
