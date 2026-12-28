package com.notimirror.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.notimirror.BuildConfig
import com.notimirror.viewmodel.MainViewModel
import com.notimirror.utils.AppNameFormatter

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: MainViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val showBody by vm.showBody.collectAsState()
    val keepScreenAwake by vm.keepScreenAwake.collectAsState()
    val autoReconnect by vm.autoReconnect.collectAsState()
    val showAndroidNotifications by vm.showAndroidNotifications.collectAsState()
    val floatingBannerEnabled by vm.floatingBannerEnabled.collectAsState()
    val verboseDebugLogging by vm.verboseDebugLogging.collectAsState()
    val filteredApps by vm.filteredApps.collectAsState()
    val notifications by vm.notifications.collectAsState()
    val appDisplayNames by vm.repository.appDisplayNames.collectAsState()
    val iconVersion by vm.repository.appIconCache.iconVersion.collectAsState()
    val lifecycleOwner = LocalLifecycleOwner.current
    var hasOverlayPermission by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasOverlayPermission = Settings.canDrawOverlays(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Include seen notifications, cached iOS apps, and currently filtered apps so filtered apps
    // never vanish from Settings after clearing notifications or restarting the app.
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
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(vertical = 8.dp)
        ) {
            item { SectionHeader("显示与通知") }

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
                    icon = Icons.Default.PictureInPictureAlt,
                    title = "原版图标悬浮横幅",
                    subtitle = if (hasOverlayPermission) {
                        "屏幕顶部直接弹出原版 iOS 图标与消息（不显示 NotiMirror 图标）"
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
                        headlineContent = { Text("测试悬浮横幅效果") },
                        supportingContent = { Text("点击预览原版 iOS 图标顶部横幅弹窗") },
                        leadingContent = { Icon(Icons.Default.NotificationsActive, contentDescription = null) },
                        modifier = Modifier.clickable { vm.testFloatingBanner() }
                    )
                }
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
                        Icon(Icons.Default.DeleteSweep, contentDescription = null,
                            tint = MaterialTheme.colorScheme.error)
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
