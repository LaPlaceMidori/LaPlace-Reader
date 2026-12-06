package com.laplacereader.android.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.laplace.ui.patterns.LaPlaceSettingsCategoryBadge
import com.laplacereader.android.designsystem.LaPlaceDivider
import com.laplacereader.android.designsystem.LaPlaceEmptyState
import com.laplacereader.android.designsystem.LaPlaceListRow
import com.laplacereader.android.designsystem.LocalLaPlaceTokens
import com.laplacereader.android.ui.common.formatFileSize
import com.laplacereader.android.ui.common.formatRelativeDateZh
import com.laplacereader.core.config.AppStoragePaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val SETTINGS_TABLET_BREAKPOINT = 720.dp

/**
 * 11 个独立设置子页面路由（对应原型 09..19），内部映射外部 10 项 [SettingsPane] 契约。
 */
private enum class SettingsDestination(
    val title: String,
    val icon: ImageVector,
    val badgeSeedColor: Color,
    val groupIndex: Int
) {
    APPEARANCE("外观", Icons.Rounded.Palette, Color(0xFF7B4FC4), 0),
    READING("阅读", Icons.AutoMirrored.Rounded.MenuBook, Color(0xFF0F8A7E), 0),
    AI("AI", Icons.Rounded.AutoAwesome, Color(0xFF4E4DC4), 1),
    SYNC("同步", Icons.Rounded.CloudSync, Color(0xFF2563EB), 1),
    TRANSLATION("翻译", Icons.Rounded.Translate, Color(0xFF2F8F46), 1),
    TTS("朗读", Icons.Rounded.Headphones, Color(0xFFC2621A), 1),
    STORAGE("存储", Icons.Rounded.Storage, Color(0xFF6B6A75), 2),
    SEARCH("搜索", Icons.Rounded.Search, Color(0xFF1F7FA8), 2),
    NETWORK("网络", Icons.Rounded.Wifi, Color(0xFF2B7A9E), 2),
    DIAGNOSTICS("诊断", Icons.Rounded.BugReport, Color(0xFFB3423A), 3),
    ABOUT("关于", Icons.Rounded.Info, Color(0xFF5A5972), 3);

    companion object {
        fun fromPane(pane: SettingsPane): SettingsDestination = when (pane) {
            SettingsPane.APPEARANCE -> APPEARANCE
            SettingsPane.READING -> READING
            SettingsPane.AI_CONFIG -> AI
            SettingsPane.SYNC_BACKUP -> SYNC
            SettingsPane.TRANSLATION -> TRANSLATION
            SettingsPane.TTS -> TTS
            SettingsPane.STORAGE -> STORAGE
            SettingsPane.SEARCH_IMPORT -> SEARCH
            SettingsPane.NETWORK_SECURITY -> NETWORK
            SettingsPane.DIAGNOSTICS_ABOUT -> DIAGNOSTICS
        }
    }
}

private data class SettingsSearchEntry(
    val title: String,
    val destination: SettingsDestination,
    val keywords: String
)

private val SETTINGS_SEARCH_INDEX: List<SettingsSearchEntry> = listOf(
    SettingsSearchEntry("主题", SettingsDestination.APPEARANCE, "浅色 深色 自动 夜间"),
    SettingsSearchEntry("强调色", SettingsDestination.APPEARANCE, "配色 颜色 主题色"),
    SettingsSearchEntry("墨水屏模式", SettingsDestination.APPEARANCE, "eink 黑白 电纸书"),
    SettingsSearchEntry("纯黑背景", SettingsDestination.APPEARANCE, "oled 深黑"),
    SettingsSearchEntry("底部导航", SettingsDestination.APPEARANCE, "标签栏 笔记 统计 搜索"),
    SettingsSearchEntry("书架布局", SettingsDestination.APPEARANCE, "网格 列表"),
    SettingsSearchEntry("封面尺寸", SettingsDestination.APPEARANCE, "标准 宽 窄 比例"),
    SettingsSearchEntry("默认字体", SettingsDestination.READING, "字体 导入 宋体 黑体"),
    SettingsSearchEntry("字号", SettingsDestination.READING, "字体大小"),
    SettingsSearchEntry("行距", SettingsDestination.READING, "行高 紧凑 宽松"),
    SettingsSearchEntry("页边距", SettingsDestination.READING, "边距 留白"),
    SettingsSearchEntry("翻页方式", SettingsDestination.READING, "平移 滚动 无动画"),
    SettingsSearchEntry("分栏模式", SettingsDestination.READING, "单栏 双栏 自动"),
    SettingsSearchEntry("屏幕方向", SettingsDestination.READING, "横排 竖排"),
    SettingsSearchEntry("音量键翻页", SettingsDestination.READING, "音量 翻页"),
    SettingsSearchEntry("保持常亮", SettingsDestination.READING, "屏幕常亮 息屏"),
    SettingsSearchEntry("划选高亮", SettingsDestination.READING, "标注 笔记"),
    SettingsSearchEntry("简繁转换", SettingsDestination.READING, "简体 繁体"),
    SettingsSearchEntry("页眉页脚", SettingsDestination.READING, "进度 时间 电量"),
    SettingsSearchEntry("服务商", SettingsDestination.AI, "openai claude gemini deepseek ollama"),
    SettingsSearchEntry("模型", SettingsDestination.AI, "ai 拉取 推理"),
    SettingsSearchEntry("API 密钥", SettingsDestination.AI, "key 密钥 令牌"),
    SettingsSearchEntry("提示词", SettingsDestination.AI, "prompt 模板 总结"),
    SettingsSearchEntry("工具", SettingsDestination.AI, "ai 工具 思维导图"),
    SettingsSearchEntry("前情回顾", SettingsDestination.AI, "总结 回顾"),
    SettingsSearchEntry("WebDAV", SettingsDestination.SYNC, "云同步 坚果云 nextcloud"),
    SettingsSearchEntry("自动同步", SettingsDestination.SYNC, "同步"),
    SettingsSearchEntry("仅 Wi-Fi", SettingsDestination.SYNC, "wifi 流量 同步"),
    SettingsSearchEntry("备份", SettingsDestination.SYNC, "导出 快照"),
    SettingsSearchEntry("恢复", SettingsDestination.SYNC, "导入 迁移 旧库"),
    SettingsSearchEntry("翻译引擎", SettingsDestination.TRANSLATION, "ai deepl 谷歌 微软"),
    SettingsSearchEntry("源语言", SettingsDestination.TRANSLATION, "自动检测 英语 日语"),
    SettingsSearchEntry("目标语言", SettingsDestination.TRANSLATION, "中文 英语"),
    SettingsSearchEntry("显示方式", SettingsDestination.TRANSLATION, "对照 仅译文 双语"),
    SettingsSearchEntry("划词即译", SettingsDestination.TRANSLATION, "自动翻译"),
    SettingsSearchEntry("引擎密钥", SettingsDestination.TRANSLATION, "翻译 key"),
    SettingsSearchEntry("朗读引擎", SettingsDestination.TTS, "tts 系统 azure 阿里云 openai"),
    SettingsSearchEntry("音色", SettingsDestination.TTS, "声音 语音"),
    SettingsSearchEntry("语速", SettingsDestination.TTS, "速度 朗读"),
    SettingsSearchEntry("音调", SettingsDestination.TTS, "音高 朗读"),
    SettingsSearchEntry("定时关闭", SettingsDestination.TTS, "睡眠 定时"),
    SettingsSearchEntry("后台播放", SettingsDestination.TTS, "听书 后台"),
    SettingsSearchEntry("存储空间", SettingsDestination.STORAGE, "书籍 封面 占用"),
    SettingsSearchEntry("清除缓存", SettingsDestination.STORAGE, "清理 缓存"),
    SettingsSearchEntry("字体与背景", SettingsDestination.STORAGE, "自定义字体 背景图"),
    SettingsSearchEntry("自动索引", SettingsDestination.SEARCH, "全文搜索 索引"),
    SettingsSearchEntry("TXT 分章规则", SettingsDestination.SEARCH, "分章 正则 章节"),
    SettingsSearchEntry("外部搜索引擎", SettingsDestination.SEARCH, "必应 谷歌 百度"),
    SettingsSearchEntry("重建索引", SettingsDestination.SEARCH, "索引 搜索"),
    SettingsSearchEntry("使用代理", SettingsDestination.NETWORK, "代理 proxy http socks5"),
    SettingsSearchEntry("代理设置", SettingsDestination.NETWORK, "主机 端口"),
    SettingsSearchEntry("超时", SettingsDestination.NETWORK, "网络 超时"),
    SettingsSearchEntry("严格证书校验", SettingsDestination.NETWORK, "证书 安全 tls"),
    SettingsSearchEntry("自定义证书", SettingsDestination.NETWORK, "ca 证书 白名单"),
    SettingsSearchEntry("查看日志", SettingsDestination.DIAGNOSTICS, "日志 调试 错误"),
    SettingsSearchEntry("导出日志", SettingsDestination.DIAGNOSTICS, "诊断 日志"),
    SettingsSearchEntry("日志级别", SettingsDestination.DIAGNOSTICS, "调试 信息 警告 错误"),
    SettingsSearchEntry("检查数据库", SettingsDestination.DIAGNOSTICS, "完整性 诊断"),
    SettingsSearchEntry("检查更新", SettingsDestination.ABOUT, "版本 更新"),
    SettingsSearchEntry("开源许可", SettingsDestination.ABOUT, "协议 许可"),
    SettingsSearchEntry("隐私政策", SettingsDestination.ABOUT, "隐私"),
    SettingsSearchEntry("反馈", SettingsDestination.ABOUT, "关于 版本")
)

/**
 * 原生 Android 15 / Pixel 风格自适应设置中心（11 个独立子页面）。
 *
 * - 手机（`< 720dp`）：大标题设置首页 + 内联搜索 + 独立二级页面推送（含系统返回键支持）。
 * - 平板 / 横屏（`>= 720dp`）：简洁双栏主从视图。
 */
@Composable
fun SettingsScreen(
    deps: SettingsDependencies,
    initialPane: SettingsPane = SettingsPane.APPEARANCE,
    modifier: Modifier = Modifier
) {
    val tokens = LocalLaPlaceTokens.current
    val initialDest = remember(initialPane) { SettingsDestination.fromPane(initialPane) }

    var selectedDest by rememberSaveable { mutableStateOf(initialDest) }
    var phoneActiveDest by rememberSaveable {
        mutableStateOf<SettingsDestination?>(
            if (initialPane != SettingsPane.APPEARANCE) initialDest else null
        )
    }
    var diagnosticsLogsOpen by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(initialPane) {
        val mapped = SettingsDestination.fromPane(initialPane)
        selectedDest = mapped
        diagnosticsLogsOpen = false
        if (initialPane != SettingsPane.APPEARANCE) {
            phoneActiveDest = mapped
        }
    }

    // 异步获取总存储空间用于设置首页「存储」行实时副标题
    var totalStorageBytes by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(phoneActiveDest, selectedDest) {
        val computed = withContext(Dispatchers.IO) {
            runCatching {
                val bd = deps.storage.calculateStorageBreakdown()
                val backups = AppStoragePaths.directorySize(deps.storage.backupsDirectory)
                bd.totalBytes + backups
            }.getOrNull()
        }
        totalStorageBytes = computed
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(tokens.surfaceCanvas)
    ) {
        val isWideLayout = maxWidth >= SETTINGS_TABLET_BREAKPOINT

        if (isWideLayout) {
            val activeDest = phoneActiveDest ?: selectedDest
            BackHandler(enabled = diagnosticsLogsOpen) {
                diagnosticsLogsOpen = false
            }
            TabletSettingsLayout(
                deps = deps,
                selectedDest = activeDest,
                totalStorageBytes = totalStorageBytes,
                diagnosticsLogsOpen = diagnosticsLogsOpen,
                onSelectDest = { dest ->
                    selectedDest = dest
                    phoneActiveDest = dest
                    if (dest != SettingsDestination.DIAGNOSTICS) {
                        diagnosticsLogsOpen = false
                    }
                },
                onOpenLogs = { diagnosticsLogsOpen = true },
                onCloseLogs = { diagnosticsLogsOpen = false }
            )
        } else {
            PhoneSettingsLayout(
                deps = deps,
                activeDest = phoneActiveDest,
                totalStorageBytes = totalStorageBytes,
                diagnosticsLogsOpen = diagnosticsLogsOpen,
                onOpenDest = { dest ->
                    selectedDest = dest
                    phoneActiveDest = dest
                    diagnosticsLogsOpen = false
                },
                onBackToHub = {
                    phoneActiveDest = null
                    diagnosticsLogsOpen = false
                },
                onOpenLogs = { diagnosticsLogsOpen = true },
                onCloseLogs = { diagnosticsLogsOpen = false }
            )
        }
    }
}

@Composable
private fun PhoneSettingsLayout(
    deps: SettingsDependencies,
    activeDest: SettingsDestination?,
    totalStorageBytes: Long?,
    diagnosticsLogsOpen: Boolean,
    onOpenDest: (SettingsDestination) -> Unit,
    onBackToHub: () -> Unit,
    onOpenLogs: () -> Unit,
    onCloseLogs: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current

    BackHandler(enabled = activeDest != null) {
        if (diagnosticsLogsOpen) {
            onCloseLogs()
        } else {
            onBackToHub()
        }
    }

    AnimatedContent(
        targetState = Pair(activeDest, diagnosticsLogsOpen),
        transitionSpec = {
            val enteringDeeper = (targetState.first != null && initialState.first == null) ||
                (targetState.second && !initialState.second)
            if (tokens.reduceMotion) {
                fadeIn(snap()) togetherWith fadeOut(snap())
            } else if (enteringDeeper) {
                (slideInHorizontally(tween(220)) { it / 3 } + fadeIn(tween(180))) togetherWith
                    (slideOutHorizontally(tween(220)) { -it / 6 } + fadeOut(tween(150)))
            } else {
                (slideInHorizontally(tween(220)) { -it / 3 } + fadeIn(tween(180))) togetherWith
                    (slideOutHorizontally(tween(220)) { it / 3 } + fadeOut(tween(150)))
            }
        },
        label = "phoneSettingsNav"
    ) { (dest, logsOpen) ->
        when {
            dest == null -> {
                SettingsHomeHub(
                    deps = deps,
                    totalStorageBytes = totalStorageBytes,
                    onSelectDest = onOpenDest
                )
            }

            dest == SettingsDestination.DIAGNOSTICS && logsOpen -> {
                DiagnosticsLogsView(
                    deps = deps,
                    onBack = onCloseLogs
                )
            }

            else -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(tokens.surfaceCanvas)
                        .statusBarsPadding()
                ) {
                    // 原生标准二级页顶栏：返回箭头 + 标题（绝无兄弟页胶囊条）
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(64.dp)
                            .padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = onBackToHub) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = "返回",
                                tint = tokens.textPrimary
                            )
                        }
                        Text(
                            text = dest.title,
                            style = MaterialTheme.typography.titleLarge,
                            color = tokens.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .padding(start = 4.dp)
                        )
                    }

                    SettingsSubPageBody(
                        destination = dest,
                        deps = deps,
                        onOpenLogs = onOpenLogs,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsHomeHub(
    deps: SettingsDependencies,
    totalStorageBytes: Long?,
    onSelectDest: (SettingsDestination) -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val appearance by deps.preferences.appearance.collectAsState()
    val ai by deps.preferences.ai.collectAsState()
    val sync by deps.preferences.sync.collectAsState()
    val syncSummary by deps.syncCoordinator.state.collectAsState()

    var isSearching by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    val searchFocusRequester = remember { FocusRequester() }

    BackHandler(enabled = isSearching) {
        isSearching = false
        searchQuery = ""
    }

    LaunchedEffect(isSearching) {
        if (isSearching) {
            runCatching { searchFocusRequester.requestFocus() }
        }
    }

    val searchMatches = remember(searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) emptyList()
        else SETTINGS_SEARCH_INDEX.filter { entry ->
            entry.title.lowercase().contains(q) ||
                entry.destination.title.lowercase().contains(q) ||
                entry.keywords.lowercase().contains(q)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(tokens.surfaceCanvas)
            .statusBarsPadding()
    ) {
        if (isSearching) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = {
                        isSearching = false
                        searchQuery = ""
                    }
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "关闭搜索",
                        tint = tokens.textPrimary
                    )
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 4.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    if (searchQuery.isEmpty()) {
                        Text(
                            text = "搜索设置",
                            style = MaterialTheme.typography.bodyLarge,
                            color = tokens.textTertiary
                        )
                    }
                    BasicTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = tokens.textPrimary),
                        cursorBrush = SolidColor(tokens.accent),
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(searchFocusRequester)
                    )
                }
                if (searchQuery.isNotEmpty()) {
                    IconButton(onClick = { searchQuery = "" }) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "清除",
                            tint = tokens.textSecondary
                        )
                    }
                }
            }
            LaPlaceDivider()

            if (searchQuery.isBlank()) {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(vertical = 8.dp)
                ) {
                    items(SettingsDestination.entries, key = { it.name }) { dest ->
                        SettingsHomeRow(
                            destination = dest,
                            liveSubtitle = resolveHomeSubtitle(
                                destination = dest,
                                appearance = appearance,
                                ai = ai,
                                sync = sync,
                                syncLastTime = syncSummary.lastSyncTime ?: sync.lastSyncTime,
                                totalStorageBytes = totalStorageBytes
                            ),
                            onClick = {
                                isSearching = false
                                searchQuery = ""
                                onSelectDest(dest)
                            }
                        )
                    }
                }
            } else if (searchMatches.isEmpty()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    LaPlaceEmptyState(
                        icon = Icons.Rounded.Search,
                        title = "无匹配项"
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(vertical = 8.dp)
                ) {
                    items(searchMatches, key = { "${it.destination.name}_${it.title}" }) { match ->
                        LaPlaceListRow(
                            title = match.title,
                            subtitle = match.destination.title,
                            leading = {
                                DestinationCircleBadge(destination = match.destination)
                            },
                            onClick = {
                                isSearching = false
                                searchQuery = ""
                                onSelectDest(match.destination)
                            }
                        )
                    }
                }
            }
        } else {
            // 08 设置首页大标题 + 搜索图标
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 24.dp, end = 8.dp, top = 20.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "设置",
                    style = MaterialTheme.typography.headlineLarge,
                    color = tokens.textPrimary,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = { isSearching = true }) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = "搜索",
                        tint = tokens.textPrimary
                    )
                }
            }

            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(bottom = 16.dp)
            ) {
                val destinations = SettingsDestination.entries
                destinations.forEachIndexed { idx, dest ->
                    if (idx > 0 && destinations[idx - 1].groupIndex != dest.groupIndex) {
                        item(key = "gap_${dest.groupIndex}") {
                            Spacer(modifier = Modifier.height(12.dp))
                        }
                    }
                    item(key = dest.name) {
                        SettingsHomeRow(
                            destination = dest,
                            liveSubtitle = resolveHomeSubtitle(
                                destination = dest,
                                appearance = appearance,
                                ai = ai,
                                sync = sync,
                                syncLastTime = syncSummary.lastSyncTime ?: sync.lastSyncTime,
                                totalStorageBytes = totalStorageBytes
                            ),
                            onClick = { onSelectDest(dest) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TabletSettingsLayout(
    deps: SettingsDependencies,
    selectedDest: SettingsDestination,
    totalStorageBytes: Long?,
    diagnosticsLogsOpen: Boolean,
    onSelectDest: (SettingsDestination) -> Unit,
    onOpenLogs: () -> Unit,
    onCloseLogs: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val appearance by deps.preferences.appearance.collectAsState()
    val ai by deps.preferences.ai.collectAsState()
    val sync by deps.preferences.sync.collectAsState()
    val syncSummary by deps.syncCoordinator.state.collectAsState()

    Row(modifier = Modifier.fillMaxSize()) {
        // 左侧 11 项设置主列表
        Column(
            modifier = Modifier
                .width(300.dp)
                .fillMaxHeight()
                .background(tokens.surfaceCanvas)
                .statusBarsPadding()
        ) {
            Text(
                text = "设置",
                style = MaterialTheme.typography.headlineLarge,
                color = tokens.textPrimary,
                modifier = Modifier.padding(start = 24.dp, end = 16.dp, top = 20.dp, bottom = 12.dp)
            )

            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                val destinations = SettingsDestination.entries
                destinations.forEachIndexed { idx, dest ->
                    if (idx > 0 && destinations[idx - 1].groupIndex != dest.groupIndex) {
                        item(key = "tablet_gap_${dest.groupIndex}") {
                            Spacer(modifier = Modifier.height(10.dp))
                        }
                    }
                    item(key = "tablet_${dest.name}") {
                        val isSelected = dest == selectedDest
                        val rowBg = when {
                            isSelected && tokens.isEInk -> tokens.surfaceInset
                            isSelected -> tokens.accentContainer
                            else -> Color.Transparent
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(28.dp))
                                .background(rowBg)
                                .clickable { onSelectDest(dest) }
                        ) {
                            SettingsHomeRow(
                                destination = dest,
                                liveSubtitle = resolveHomeSubtitle(
                                    destination = dest,
                                    appearance = appearance,
                                    ai = ai,
                                    sync = sync,
                                    syncLastTime = syncSummary.lastSyncTime ?: sync.lastSyncTime,
                                    totalStorageBytes = totalStorageBytes
                                ),
                                onClick = null
                            )
                        }
                    }
                }
            }
        }

        // 垂直分割线
        Box(
            modifier = Modifier
                .width(if (tokens.isEInk) 1.25.dp else 0.75.dp)
                .fillMaxHeight()
                .background(tokens.hairline)
        )

        // 右侧子页面详情
        if (selectedDest == SettingsDestination.DIAGNOSTICS && diagnosticsLogsOpen) {
            DiagnosticsLogsView(
                deps = deps,
                onBack = onCloseLogs,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
            )
        } else {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .background(tokens.surfaceCanvas)
                    .statusBarsPadding()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(64.dp)
                        .padding(horizontal = 24.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = selectedDest.title,
                        style = MaterialTheme.typography.titleLarge,
                        color = tokens.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.TopCenter
                ) {
                    SettingsSubPageBody(
                        destination = selectedDest,
                        deps = deps,
                        onOpenLogs = onOpenLogs,
                        modifier = Modifier
                            .widthIn(max = 720.dp)
                            .fillMaxWidth()
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsHomeRow(
    destination: SettingsDestination,
    liveSubtitle: String?,
    onClick: (() -> Unit)?
) {
    LaPlaceListRow(
        title = destination.title,
        subtitle = liveSubtitle,
        leading = { DestinationCircleBadge(destination = destination) },
        onClick = onClick
    )
}

@Composable
private fun DestinationCircleBadge(destination: SettingsDestination) {
    LaPlaceSettingsCategoryBadge(
        icon = destination.icon,
        seedColor = destination.badgeSeedColor,
        size = 40.dp,
        iconSize = 22.dp
    )
}

@Composable
private fun SettingsSubPageBody(
    destination: SettingsDestination,
    deps: SettingsDependencies,
    onOpenLogs: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scrollState = rememberScrollState()
    LaunchedEffect(destination) {
        scrollState.scrollTo(0)
    }

    Column(
        modifier = modifier
            .verticalScroll(scrollState)
            .padding(bottom = 28.dp)
    ) {
        when (destination) {
            SettingsDestination.APPEARANCE -> AppearanceSettingsPane(deps = deps)
            SettingsDestination.READING -> ReadingSettingsPane(deps = deps)
            SettingsDestination.AI -> AIConfigSettingsPane(deps = deps)
            SettingsDestination.SYNC -> SyncAndBackupSettingsPane(deps = deps)
            SettingsDestination.TRANSLATION -> TranslationSettingsPane(deps = deps)
            SettingsDestination.TTS -> TTSSettingsPane(deps = deps)
            SettingsDestination.STORAGE -> StorageSettingsPane(deps = deps)
            SettingsDestination.SEARCH -> SearchAndImportSettingsPane(deps = deps)
            SettingsDestination.NETWORK -> NetworkSecuritySettingsPane(deps = deps)
            SettingsDestination.DIAGNOSTICS -> DiagnosticsSettingsPane(
                deps = deps,
                onOpenLogs = onOpenLogs
            )
            SettingsDestination.ABOUT -> AboutSettingsPane()
        }
    }
}

private fun resolveHomeSubtitle(
    destination: SettingsDestination,
    appearance: com.laplacereader.core.config.AppearanceSettings,
    ai: com.laplacereader.core.config.AISettings,
    sync: com.laplacereader.core.config.SyncSettings,
    syncLastTime: Long?,
    totalStorageBytes: Long?
): String? = when (destination) {
    SettingsDestination.APPEARANCE -> when {
        appearance.eInkMode -> "墨水屏"
        else -> appearance.themeMode.displayName
    }
    SettingsDestination.AI -> ai.selectedProvider?.title ?: "未配置"
    SettingsDestination.SYNC -> when {
        sync.webDAV.url.isBlank() -> "未配置"
        syncLastTime != null && syncLastTime > 0L -> formatRelativeDateZh(syncLastTime, emptyLabel = "未同步")
        else -> "未同步"
    }
    SettingsDestination.STORAGE -> totalStorageBytes?.let { "已用 ${formatFileSize(it)}" }
    else -> null
}
