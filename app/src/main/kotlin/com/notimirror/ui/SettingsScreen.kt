package com.notimirror.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.AlignHorizontalRight
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.notimirror.BuildConfig
import com.notimirror.utils.AppNameFormatter
import com.notimirror.viewmodel.MainViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: MainViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val showBody by vm.showBody.collectAsState()
    val keepScreenAwake by vm.keepScreenAwake.collectAsState()
    val autoReconnect by vm.autoReconnect.collectAsState()
    val showAndroidNotifications by vm.showAndroidNotifications.collectAsState()
    val floatingBannerEnabled by vm.floatingBannerEnabled.collectAsState()
    val bannerStyleMode by vm.bannerStyleMode.collectAsState()
    val bannerPosition by vm.bannerPosition.collectAsState()
    val bannerDurationSec by vm.bannerDurationSec.collectAsState()
    val bannerSoundEnabled by vm.bannerSoundEnabled.collectAsState()
    val syncDismissToIPhone by vm.syncDismissToIPhone.collectAsState()
    val autoCopyOtp by vm.autoCopyOtp.collectAsState()
    val openTargetAppOnTap by vm.openTargetAppOnTap.collectAsState()
    val blockedKeywords by vm.blockedKeywords.collectAsState()
    val verboseDebugLogging by vm.verboseDebugLogging.collectAsState()
    val filteredApps by vm.filteredApps.collectAsState()
    val notifications by vm.notifications.collectAsState()
    val appDisplayNames by vm.repository.appDisplayNames.collectAsState()
    val iconVersion by vm.repository.appIconCache.iconVersion.collectAsState()

    var newKeyword by remember { mutableStateOf("") }

    val lifecycleOwner = LocalLifecycleOwner.current
    var hasNotificationPermission by remember { mutableStateOf(NotificationManagerCompat.from(context).areNotificationsEnabled()) }
    var hasOverlayPermission by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var hasUsageStatsPermission by remember { mutableStateOf(vm.repository.floatingBannerManager.hasUsageStatsPermission()) }
    var isIgnoringBatteryOpt by remember { mutableStateOf(checkIgnoringBatteryOptimizations(context)) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasNotificationPermission = NotificationManagerCompat.from(context).areNotificationsEnabled()
                hasOverlayPermission = Settings.canDrawOverlays(context)
                hasUsageStatsPermission = vm.repository.floatingBannerManager.hasUsageStatsPermission()
                isIgnoringBatteryOpt = checkIgnoringBatteryOptimizations(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Include seen notifications, cached iOS apps, and currently filtered apps
    val knownApps = remember(notifications, filteredApps, appDisplayNames) {
        (notifications.map { it.appIdentifier } + filteredApps + appDisplayNames.keys)
            .filter { it.isNotBlank() }
            .distinct()
            .sortedBy { AppNameFormatter.format(it, vm.repository) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("设置") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                }
            )
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentAlignment = Alignment.TopCenter
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxHeight()
                    .widthIn(max = 760.dp)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(vertical = 8.dp)
            ) {
            item {
                HealthCheckCard(
                    hasNotification = hasNotificationPermission,
                    hasOverlay = hasOverlayPermission,
                    hasUsageStats = hasUsageStatsPermission,
                    hasBatteryUnrestricted = isIgnoringBatteryOpt,
                    onFixNotification = {
                        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                        }
                        runCatching { context.startActivity(intent) }
                    },
                    onFixOverlay = {
                        val intent = Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:${context.packageName}")
                        )
                        runCatching { context.startActivity(intent) }
                    },
                    onFixUsageStats = {
                        runCatching { context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }
                    },
                    onFixBattery = {
                        val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                        runCatching { context.startActivity(intent) }.onFailure {
                            val fallback = Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:${context.packageName}")
                            )
                            runCatching { context.startActivity(fallback) }
                        }
                    }
                )
            }

            item { SectionHeader("显示与悬浮横幅") }

            item {
                ToggleRow(
                    icon = Icons.Default.PictureInPictureAlt,
                    title = "原版图标悬浮横幅",
                    subtitle = if (hasOverlayPermission) {
                        "屏幕顶部直接弹出原版 iOS 图标与消息（不显示本应用图标）"
                    } else {
                        "需要先授予「显示在其他应用上层」悬浮窗权限"
                    },
                    checked = floatingBannerEnabled && hasOverlayPermission,
                    onToggle = { enabled ->
                        if (enabled && !Settings.canDrawOverlays(context)) {
                            val intent = Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:${context.packageName}")
                            )
                            context.startActivity(intent)
                        } else {
                            vm.setFloatingBannerEnabled(enabled)
                        }
                    }
                )
            }

            if (hasOverlayPermission && floatingBannerEnabled) {
                item {
                    ListItem(
                        headlineContent = { Text("横幅样式") },
                        supportingContent = {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier
                                    .horizontalScroll(rememberScrollState())
                                    .padding(top = 6.dp)
                            ) {
                                listOf(
                                    "video_game_capsule" to "视频/游戏胶囊",
                                    "card" to "标准卡片",
                                    "landscape_capsule" to "全部横屏胶囊",
                                    "capsule" to "始终胶囊"
                                ).forEach { (mode, label) ->
                                    FilterChip(
                                        selected = bannerStyleMode == mode,
                                        onClick = { vm.setBannerStyleMode(mode) },
                                        label = { Text(label) }
                                    )
                                }
                            }
                        },
                        leadingContent = { Icon(Icons.Default.Style, contentDescription = null) }
                    )
                }

                item {
                    ListItem(
                        headlineContent = { Text("横幅位置") },
                        supportingContent = {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.padding(top = 6.dp)
                            ) {
                                listOf(
                                    "top_center" to "顶部居中",
                                    "top_end" to "顶部靠右"
                                ).forEach { (pos, label) ->
                                    FilterChip(
                                        selected = bannerPosition == pos,
                                        onClick = { vm.setBannerPosition(pos) },
                                        label = { Text(label) }
                                    )
                                }
                            }
                        },
                        leadingContent = { Icon(Icons.AutoMirrored.Filled.AlignHorizontalRight, contentDescription = null) }
                    )
                }

                item {
                    ToggleRow(
                        icon = Icons.AutoMirrored.Filled.VolumeUp,
                        title = "悬浮横幅提示音与震动",
                        subtitle = "关闭后仅静默弹出横幅（看视频/网课不打断）",
                        checked = bannerSoundEnabled,
                        onToggle = { vm.setBannerSoundEnabled(it) }
                    )
                }

                item {
                    ListItem(
                        headlineContent = { Text("横幅停留时长") },
                        supportingContent = {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.padding(top = 6.dp)
                            ) {
                                listOf(3, 5, 8).forEach { sec ->
                                    FilterChip(
                                        selected = bannerDurationSec == sec,
                                        onClick = { vm.setBannerDurationSec(sec) },
                                        label = { Text("${sec} 秒") }
                                    )
                                }
                            }
                        },
                        leadingContent = { Icon(Icons.Default.Timer, contentDescription = null) }
                    )
                }

                item {
                    ListItem(
                        headlineContent = { Text("测试悬浮横幅效果") },
                        supportingContent = { Text("点击预览原版 iOS 图标、验证码复制与横幅样式") },
                        leadingContent = { Icon(Icons.Default.NotificationsActive, contentDescription = null) },
                        modifier = Modifier.clickable { vm.testFloatingBanner() }
                    )
                }
            }

            item {
                ToggleRow(
                    icon = Icons.Default.Visibility,
                    title = "显示消息正文",
                    subtitle = "关闭后悬浮横幅、通知栏与列表均隐藏正文内容",
                    checked = showBody,
                    onToggle = { vm.setShowBody(it) }
                )
            }

            item {
                ToggleRow(
                    icon = Icons.Default.Notifications,
                    title = "同步到系统通知栏",
                    subtitle = "将 iPhone 消息同步保留到平板通知栏中",
                    checked = showAndroidNotifications,
                    onToggle = { vm.setShowAndroidNotifications(it) }
                )
            }

            item {
                ToggleRow(
                    icon = Icons.Default.ScreenLockPortrait,
                    title = "保持屏幕常亮",
                    subtitle = "停留在应用界面时不自动息屏",
                    checked = keepScreenAwake,
                    onToggle = { vm.setKeepScreenAwake(it) }
                )
            }

            item { HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp)) }
            item { SectionHeader("智能增强") }

            item {
                ToggleRow(
                    icon = Icons.Default.DoneAll,
                    title = "划掉横幅或通知栏同步清 iPhone",
                    subtitle = "手动划掉悬浮横幅或下拉通知栏消息时，同步清除 iPhone 锁屏通知（自动消失不清）",
                    checked = syncDismissToIPhone,
                    onToggle = { vm.setSyncDismissToIPhone(it) }
                )
            }

            item {
                ToggleRow(
                    icon = Icons.Default.ContentCopy,
                    title = "验证码自动复制",
                    subtitle = "识别到短信/应用验证码时自动写入平板剪贴板，并在横幅显示一键复制按钮",
                    checked = autoCopyOtp,
                    onToggle = { vm.setAutoCopyOtp(it) }
                )
            }

            item {
                ToggleRow(
                    icon = Icons.AutoMirrored.Filled.OpenInNew,
                    title = "点击通知直跳平板对应应用",
                    subtitle = "若平板已安装微信、QQ、B站、京东等同名软件，点击横幅或通知直接打开",
                    checked = openTargetAppOnTap,
                    onToggle = { vm.setOpenTargetAppOnTap(it) }
                )
            }

            item { HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp)) }
            item { SectionHeader("蓝牙连接") }

            item {
                ToggleRow(
                    icon = Icons.Default.Replay,
                    title = "断连自动重连",
                    subtitle = "蓝牙断开或超出距离后自动重新连接 iPhone",
                    checked = autoReconnect,
                    onToggle = { vm.setAutoReconnect(it) }
                )
            }

            item { HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp)) }
            item { SectionHeader("关键词屏蔽") }

            item {
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                    Text(
                        "包含以下任意关键词的通知将自动隐藏（不区分大小写）",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        OutlinedTextField(
                            value = newKeyword,
                            onValueChange = { newKeyword = it },
                            placeholder = { Text("例如：广告、直播中、推荐") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            onClick = {
                                if (newKeyword.isNotBlank()) {
                                    vm.addBlockedKeyword(newKeyword)
                                    newKeyword = ""
                                }
                            }
                        ) {
                            Text("添加")
                        }
                    }
                    if (blockedKeywords.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.horizontalScroll(rememberScrollState())
                        ) {
                            blockedKeywords.sorted().forEach { keyword ->
                                InputChip(
                                    selected = false,
                                    onClick = { vm.removeBlockedKeyword(keyword) },
                                    label = { Text(keyword) },
                                    trailingIcon = {
                                        Icon(
                                            Icons.Default.Close,
                                            contentDescription = "删除关键词",
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                )
                            }
                        }
                    }
                }
            }

            if (knownApps.isNotEmpty()) {
                item { HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp)) }
                item { SectionHeader("屏蔽应用") }
                item {
                    Text(
                        "开启开关即可屏蔽该应用的弹窗与列表通知",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                    )
                }
                items(knownApps) { bundleId ->
                    val iconBitmap = remember(bundleId, iconVersion) {
                        vm.repository.appIconCache.getCachedIcon(bundleId)
                    }
                    AppFilterRow(
                        bundleId = bundleId,
                        displayName = AppNameFormatter.format(bundleId, vm.repository),
                        iconBitmap = iconBitmap,
                        isFiltered = bundleId in filteredApps,
                        onToggle = { vm.toggleFilteredApp(bundleId) }
                    )
                }
            }

            item { HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp)) }
            item { SectionHeader("调试") }

            item {
                ToggleRow(
                    icon = Icons.Default.BugReport,
                    title = "详细蓝牙日志",
                    subtitle = "在调试页记录原始蓝牙数据包与解析详情",
                    checked = verboseDebugLogging,
                    onToggle = { vm.setVerboseDebugLogging(it) }
                )
            }

            item { HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp)) }
            item { SectionHeader("数据") }

            item {
                val clearSource = remember { MutableInteractionSource() }
                ListItem(
                    headlineContent = { Text("清空所有通知") },
                    supportingContent = { Text("清除主界面与通知栏中已同步的所有消息") },
                    leadingContent = {
                        Icon(
                            Icons.Default.DeleteSweep,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error
                        )
                    },
                    modifier = Modifier.clickable(
                        interactionSource = clearSource,
                        indication = null
                    ) { vm.clearNotifications() }
                )
            }

            item { HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp)) }
            item { SectionHeader("关于") }

            item {
                ListItem(
                    headlineContent = { Text("版本号") },
                    supportingContent = { Text("${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})") },
                    leadingContent = {
                        Icon(Icons.Default.Info, contentDescription = null)
                    }
                )
            }
            }
        }
    }
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
    )
}

@Composable
private fun ToggleRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onToggle: (Boolean) -> Unit
) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(subtitle) },
        leadingContent = { Icon(icon, contentDescription = null) },
        trailingContent = {
            Switch(checked = checked, onCheckedChange = onToggle)
        }
    )
}

@Composable
private fun AppFilterRow(
    bundleId: String,
    displayName: String,
    iconBitmap: android.graphics.Bitmap?,
    isFiltered: Boolean,
    onToggle: () -> Unit
) {
    ListItem(
        headlineContent = { Text(displayName) },
        supportingContent = { Text(bundleId, style = MaterialTheme.typography.bodySmall) },
        leadingContent = {
            if (iconBitmap != null) {
                Image(
                    bitmap = iconBitmap.asImageBitmap(),
                    contentDescription = displayName,
                    modifier = Modifier
                        .size(32.dp)
                        .clip(RoundedCornerShape(7.dp))
                )
            } else {
                Icon(Icons.Default.Apps, contentDescription = null)
            }
        },
        trailingContent = {
            Switch(checked = isFiltered, onCheckedChange = { onToggle() })
        }
    )
}

private fun checkIgnoringBatteryOptimizations(context: Context): Boolean {
    return runCatching {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        pm?.isIgnoringBatteryOptimizations(context.packageName) == true
    }.getOrDefault(false)
}

@Composable
private fun HealthCheckCard(
    hasNotification: Boolean,
    hasOverlay: Boolean,
    hasUsageStats: Boolean,
    hasBatteryUnrestricted: Boolean,
    onFixNotification: () -> Unit,
    onFixOverlay: () -> Unit,
    onFixUsageStats: () -> Unit,
    onFixBattery: () -> Unit
) {
    val items = listOf(
        Triple("通知权限", hasNotification, onFixNotification),
        Triple("悬浮窗", hasOverlay, onFixOverlay),
        Triple("使用情况访问", hasUsageStats, onFixUsageStats),
        Triple("省电无限制", hasBatteryUnrestricted, onFixBattery)
    )
    val readyCount = items.count { it.second }
    val allReady = readyCount == items.size

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (allReady) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            }
        )
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    if (allReady) Icons.Default.VerifiedUser else Icons.Default.Shield,
                    contentDescription = null,
                    tint = if (allReady) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (allReady) "权限与后台保活自检 · 全部就绪 (4/4)" else "权限与后台保活自检 ($readyCount/4)",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
            }
            if (!allReady) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "点击未开启项可直接前往系统设置补齐，后台连接更稳",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.horizontalScroll(rememberScrollState())
            ) {
                items.forEach { (label, granted, onClick) ->
                    AssistChip(
                        onClick = onClick,
                        label = { Text(label) },
                        leadingIcon = {
                            Icon(
                                if (granted) Icons.Default.CheckCircle else Icons.Default.ErrorOutline,
                                contentDescription = null,
                                tint = if (granted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    )
                }
            }
        }
    }
}
