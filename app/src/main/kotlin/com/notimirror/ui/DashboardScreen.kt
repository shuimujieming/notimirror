package com.notimirror.ui

import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.notimirror.ble.ConnectionState
import com.notimirror.data.AncsCategoryId
import com.notimirror.data.IPhoneNotification
import com.notimirror.utils.AppJumpMapper
import com.notimirror.utils.AppNameFormatter
import com.notimirror.utils.LinkExtractor
import com.notimirror.utils.OtpExtractor
import com.notimirror.viewmodel.MainViewModel
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(
    vm: MainViewModel,
    onNavigatePairing: () -> Unit,
    onNavigateDebug: () -> Unit,
    onNavigateSettings: () -> Unit
) {
    val context = LocalContext.current
    val config = LocalConfiguration.current
    val isWideLandscape = config.screenWidthDp >= 900 && config.orientation == Configuration.ORIENTATION_LANDSCAPE

    val notifications by vm.notifications.collectAsState()
    val connectionState by vm.connectionState.collectAsState()
    val showBody by vm.showBody.collectAsState()
    val bannerPaused by vm.bannerPaused.collectAsState()
    val filteredApps by vm.filteredApps.collectAsState()
    val blockedKeywords by vm.blockedKeywords.collectAsState()
    val lastDeviceAddress by vm.lastDeviceAddress.collectAsState()
    val autoReconnect by vm.autoReconnect.collectAsState()
    val appDisplayNames by vm.repository.appDisplayNames.collectAsState()
    val iconVersion by vm.repository.appIconCache.iconVersion.collectAsState()

    var searchExpanded by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var selectedAppFilter by remember { mutableStateOf<String?>(null) }

    // Auto-connect to saved device once per session (survives screen rotation & respects manual disconnect)
    LaunchedEffect(lastDeviceAddress) {
        if (connectionState == ConnectionState.Disconnected &&
            autoReconnect &&
            lastDeviceAddress != null &&
            vm.shouldAutoConnectOnLaunch()
        ) {
            val intent = Intent(context, com.notimirror.service.AncsForegroundService::class.java).apply {
                action = com.notimirror.service.ACTION_CONNECT
                putExtra(com.notimirror.service.EXTRA_DEVICE_ADDRESS, lastDeviceAddress)
            }
            context.startForegroundService(intent)
        }
    }

    // Notifications after app/keyword filtering
    val baseNotifications = remember(notifications, filteredApps, blockedKeywords) {
        notifications.filter { n ->
            val hasContent = n.appIdentifier.isNotBlank() || n.title.isNotBlank() || n.message.isNotBlank()
            val notFilteredApp = n.appIdentifier !in filteredApps
            val notBlockedKeyword = blockedKeywords.isEmpty() || !blockedKeywords.any { kw ->
                kw.isNotBlank() && "${n.title} ${n.subtitle} ${n.message}".contains(kw, ignoreCase = true)
            }
            hasContent && notFilteredApp && notBlockedKeyword
        }
    }

    // Distinct apps with notification counts
    val appCounts = remember(baseNotifications) {
        baseNotifications
            .filter { it.appIdentifier.isNotBlank() }
            .groupingBy { it.appIdentifier }
            .eachCount()
    }
    val availableApps = remember(baseNotifications, appDisplayNames) {
        baseNotifications
            .map { it.appIdentifier }
            .filter { it.isNotBlank() }
            .distinct()
    }

    LaunchedEffect(availableApps) {
        if (selectedAppFilter != null && selectedAppFilter !in availableApps) {
            selectedAppFilter = null
        }
    }

    val visibleNotifications = remember(baseNotifications, selectedAppFilter, searchQuery, appDisplayNames) {
        val byApp = if (selectedAppFilter == null) {
            baseNotifications
        } else {
            baseNotifications.filter { it.appIdentifier == selectedAppFilter }
        }
        val q = searchQuery.trim()
        if (q.isEmpty()) {
            byApp
        } else {
            byApp.filter { n ->
                val appName = AppNameFormatter.format(n.appIdentifier, vm.repository)
                n.title.contains(q, ignoreCase = true) ||
                    n.subtitle.contains(q, ignoreCase = true) ||
                    n.message.contains(q, ignoreCase = true) ||
                    appName.contains(q, ignoreCase = true)
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("果讯流转") },
                actions = {
                    if (!isWideLandscape) {
                        IconButton(onClick = {
                            searchExpanded = !searchExpanded
                            if (!searchExpanded) searchQuery = ""
                        }) {
                            Icon(
                                if (searchExpanded) Icons.Default.SearchOff else Icons.Default.Search,
                                contentDescription = "搜索通知"
                            )
                        }
                    }
                    IconButton(onClick = {
                        val nextPaused = !bannerPaused
                        vm.setBannerPaused(nextPaused)
                        Toast.makeText(
                            context,
                            if (nextPaused) "已暂停弹窗提醒（消息仍会静默记录）" else "已恢复弹窗提醒",
                            Toast.LENGTH_SHORT
                        ).show()
                    }) {
                        Icon(
                            if (bannerPaused) Icons.Default.NotificationsOff else Icons.Default.NotificationsActive,
                            contentDescription = if (bannerPaused) "恢复弹窗提醒" else "暂停弹窗提醒",
                            tint = if (bannerPaused) MaterialTheme.colorScheme.error else LocalContentColor.current
                        )
                    }
                    ConnectionBadge(connectionState, onNavigatePairing)
                    IconButton(onClick = onNavigateDebug) {
                        Icon(Icons.Default.BugReport, contentDescription = "调试日志")
                    }
                    IconButton(onClick = onNavigateSettings) {
                        Icon(Icons.Default.Settings, contentDescription = "设置")
                    }
                }
            )
        }
    ) { paddingValues ->
        if (isWideLandscape) {
            // 12.5" tablet landscape dual-pane layout
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Left sidebar: connection status, search, app filter list, clear all
                Surface(
                    tonalElevation = 2.dp,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .width(280.dp)
                        .fillMaxHeight()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(12.dp)
                    ) {
                        SidebarConnectionCard(connectionState, onNavigatePairing)
                        if (bannerPaused) {
                            Spacer(Modifier.height(8.dp))
                            PausedNoticeBanner(onResume = {
                                vm.setBannerPaused(false)
                                Toast.makeText(context, "已恢复弹窗提醒", Toast.LENGTH_SHORT).show()
                            })
                        }
                        Spacer(Modifier.height(10.dp))
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            placeholder = { Text("搜索消息…") },
                            singleLine = true,
                            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                            trailingIcon = {
                                if (searchQuery.isNotEmpty()) {
                                    IconButton(onClick = { searchQuery = "" }) {
                                        Icon(Icons.Default.Close, contentDescription = "清空搜索")
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "按应用筛选",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp)
                        )
                        LazyColumn(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            item {
                                SidebarFilterItem(
                                    label = "全部通知",
                                    count = baseNotifications.size,
                                    selected = selectedAppFilter == null,
                                    iconBitmap = null,
                                    onClick = { selectedAppFilter = null }
                                )
                            }
                            items(availableApps, key = { it }) { bundleId ->
                                val label = AppNameFormatter.format(bundleId, vm.repository)
                                val bmp = remember(bundleId, iconVersion) {
                                    vm.repository.appIconCache.getCachedIcon(bundleId)
                                }
                                SidebarFilterItem(
                                    label = label,
                                    count = appCounts[bundleId] ?: 0,
                                    selected = selectedAppFilter == bundleId,
                                    iconBitmap = bmp,
                                    onClick = {
                                        selectedAppFilter = if (selectedAppFilter == bundleId) null else bundleId
                                    }
                                )
                            }
                        }
                        if (baseNotifications.isNotEmpty()) {
                            Spacer(Modifier.height(8.dp))
                            OutlinedButton(
                                onClick = { vm.clearNotifications() },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Default.DeleteSweep, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("清空全部通知")
                            }
                        }
                    }
                }

                // Right main pane: notification feed (centered max width)
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    contentAlignment = Alignment.TopCenter
                ) {
                    if (baseNotifications.isEmpty()) {
                        EmptyState(connectionState, onNavigatePairing)
                    } else if (visibleNotifications.isEmpty()) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(
                                "没有匹配的通知",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                            )
                        }
                    } else {
                        Column(
                            modifier = Modifier
                                .fillMaxHeight()
                                .widthIn(max = 760.dp)
                                .fillMaxWidth()
                        ) {
                            Text(
                                "共 ${visibleNotifications.size} 条通知（点击或长按卡片可复制正文）",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp)
                            )
                            LazyColumn(
                                contentPadding = PaddingValues(bottom = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(
                                    visibleNotifications,
                                    key = { "${it.isLiveSession}_${it.uid}_${it.receivedAt.toEpochMilli()}_${it.appIdentifier.hashCode()}" }
                                ) { notif ->
                                    NotificationCard(
                                        notif = notif,
                                        showBody = showBody,
                                        repository = vm.repository,
                                        onDismissOnIPhone = { uid -> vm.dismissOnIPhone(uid) }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        } else {
            // Portrait / compact centered single-column layout
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (bannerPaused) {
                    Box(
                        modifier = Modifier
                            .widthIn(max = 720.dp)
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 4.dp)
                    ) {
                        PausedNoticeBanner(onResume = {
                            vm.setBannerPaused(false)
                            Toast.makeText(context, "已恢复弹窗提醒", Toast.LENGTH_SHORT).show()
                        })
                    }
                }
                if (baseNotifications.isEmpty()) {
                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        EmptyState(connectionState, onNavigatePairing)
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .widthIn(max = 720.dp)
                            .fillMaxWidth()
                    ) {
                        AnimatedVisibility(visible = searchExpanded) {
                            OutlinedTextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                placeholder = { Text("搜索联系人、应用或消息内容…") },
                                singleLine = true,
                                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                                trailingIcon = {
                                    if (searchQuery.isNotEmpty()) {
                                        IconButton(onClick = { searchQuery = "" }) {
                                            Icon(Icons.Default.Close, contentDescription = "清空搜索")
                                        }
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 4.dp)
                            )
                        }

                        if (availableApps.size > 1) {
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                item {
                                    FilterChip(
                                        selected = selectedAppFilter == null,
                                        onClick = { selectedAppFilter = null },
                                        label = { Text("全部") }
                                    )
                                }
                                items(availableApps, key = { it }) { bundleId ->
                                    val label = AppNameFormatter.format(bundleId, vm.repository)
                                    FilterChip(
                                        selected = selectedAppFilter == bundleId,
                                        onClick = {
                                            selectedAppFilter = if (selectedAppFilter == bundleId) null else bundleId
                                        },
                                        label = { Text(label) }
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 2.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "共 ${visibleNotifications.size} 条通知（点击可复制正文）",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                            )
                            TextButton(onClick = { vm.clearNotifications() }) {
                                Text("清空全部")
                            }
                        }

                        if (visibleNotifications.isEmpty()) {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    "没有匹配的通知",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                                )
                            }
                        } else {
                            LazyColumn(
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(
                                    visibleNotifications,
                                    key = { "${it.isLiveSession}_${it.uid}_${it.receivedAt.toEpochMilli()}_${it.appIdentifier.hashCode()}" }
                                ) { notif ->
                                    NotificationCard(
                                        notif = notif,
                                        showBody = showBody,
                                        repository = vm.repository,
                                        onDismissOnIPhone = { uid -> vm.dismissOnIPhone(uid) }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PausedNoticeBanner(onResume: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onResume)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Default.NotificationsOff,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = "专注模式：已暂停弹窗（点此恢复）",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onErrorContainer,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun SidebarConnectionCard(state: ConnectionState, onClick: () -> Unit) {
    val (icon, statusText, containerColor) = when (state) {
        is ConnectionState.ServiceDiscovered -> Triple(
            Icons.Default.BluetoothConnected,
            if (state.hasAncs) "iPhone 已连接" else "已连接（无 ANCS）",
            MaterialTheme.colorScheme.primaryContainer
        )
        ConnectionState.Connecting, ConnectionState.Connected -> Triple(
            Icons.Default.Bluetooth,
            "正在连接 iPhone…",
            MaterialTheme.colorScheme.secondaryContainer
        )
        else -> Triple(
            Icons.Default.BluetoothDisabled,
            "未连接（点击配对）",
            MaterialTheme.colorScheme.errorContainer
        )
    }
    Surface(
        color = containerColor,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Text(
                text = statusText,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Icon(Icons.Default.ChevronRight, contentDescription = null, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun SidebarFilterItem(
    label: String,
    count: Int,
    selected: Boolean,
    iconBitmap: android.graphics.Bitmap?,
    onClick: () -> Unit
) {
    val bgColor = if (selected) {
        MaterialTheme.colorScheme.secondaryContainer
    } else {
        MaterialTheme.colorScheme.surface.copy(alpha = 0f)
    }
    Surface(
        color = bgColor,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (iconBitmap != null) {
                Image(
                    bitmap = iconBitmap.asImageBitmap(),
                    contentDescription = label,
                    modifier = Modifier
                        .size(22.dp)
                        .clip(RoundedCornerShape(5.dp))
                )
            } else {
                Icon(
                    Icons.Default.Notifications,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
            }
            Spacer(Modifier.width(10.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
            )
        }
    }
}

@Composable
private fun ConnectionBadge(state: ConnectionState, onClick: () -> Unit) {
    val (icon, tint, label) = when (state) {
        is ConnectionState.ServiceDiscovered ->
            Triple(Icons.Default.BluetoothConnected, MaterialTheme.colorScheme.primary, "已连接")
        ConnectionState.Connecting, ConnectionState.Connected ->
            Triple(Icons.Default.Bluetooth, MaterialTheme.colorScheme.secondary, "连接中")
        else ->
            Triple(Icons.Default.BluetoothDisabled, MaterialTheme.colorScheme.error, "未连接")
    }
    IconButton(onClick = onClick) {
        Icon(icon, contentDescription = label, tint = tint)
    }
}

@Composable
private fun EmptyState(connectionState: ConnectionState, onNavigatePairing: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        val isConnected = connectionState is ConnectionState.ServiceDiscovered
        Icon(
            if (isConnected) Icons.Default.NotificationsNone else Icons.Default.BluetoothDisabled,
            contentDescription = null,
            modifier = Modifier.size(64.dp),
            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f)
        )
        Spacer(Modifier.height(16.dp))
        Text(
            if (isConnected) "暂无新通知" else "尚未连接到 iPhone",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
        )
        if (!isConnected) {
            Spacer(Modifier.height(12.dp))
            Button(onClick = onNavigatePairing) {
                Icon(Icons.Default.Bluetooth, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("连接 iPhone")
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NotificationCard(
    notif: IPhoneNotification,
    showBody: Boolean,
    repository: com.notimirror.data.NotificationRepository,
    onDismissOnIPhone: (Int) -> Boolean
) {
    val context = LocalContext.current
    val appDisplayNames by repository.appDisplayNames.collectAsState()
    val iconVersion by repository.appIconCache.iconVersion.collectAsState()

    val appName = remember(notif.appIdentifier, appDisplayNames) {
        AppNameFormatter.format(notif.appIdentifier, repository)
    }
    val appIconBitmap = remember(notif.appIdentifier, iconVersion) {
        repository.appIconCache.getCachedIcon(notif.appIdentifier)
    }
    val otpCode = remember(notif.title, notif.subtitle, notif.message, showBody) {
        if (showBody) OtpExtractor.extract(notif.title, notif.subtitle, notif.message) else null
    }
    val detectedUrl = remember(notif.title, notif.subtitle, notif.message, showBody) {
        if (showBody) LinkExtractor.extractFirstUrl(notif.title, notif.subtitle, notif.message) else null
    }
    val canOpenLocalApp = remember(notif.appIdentifier) {
        AppJumpMapper.hasLocalApp(context, notif.appIdentifier)
    }

    LaunchedEffect(notif.appIdentifier) {
        if (notif.appIdentifier.isNotBlank() && appIconBitmap == null) {
            repository.appIconCache.fetchIconIfNeeded(notif.appIdentifier)
        }
    }

    val copyableText = remember(notif.title, notif.subtitle, notif.message) {
        notif.message.ifBlank { notif.title.ifBlank { notif.subtitle } }
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = {
                    if (copyableText.isNotBlank()) {
                        repository.copyTextToClipboard(copyableText)
                        Toast.makeText(context, "已复制消息内容", Toast.LENGTH_SHORT).show()
                    }
                },
                onLongClick = {
                    if (copyableText.isNotBlank()) {
                        repository.copyTextToClipboard(copyableText)
                        Toast.makeText(context, "已复制消息内容", Toast.LENGTH_SHORT).show()
                    }
                }
            ),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.Top
        ) {
            if (appIconBitmap != null) {
                Image(
                    bitmap = appIconBitmap.asImageBitmap(),
                    contentDescription = appName,
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(8.dp))
                )
            } else {
                CategoryIcon(notif.categoryId)
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = appName,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = if (notif.date.isNotBlank()) {
                            formatAncsDate(notif.date)
                        } else {
                            notif.receivedAt.atZone(ZoneId.systemDefault())
                                .format(DateTimeFormatter.ofPattern("HH:mm"))
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                    )
                }
                if (notif.title.isNotBlank()) {
                    Text(
                        text = notif.title,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (notif.subtitle.isNotBlank()) {
                    Text(
                        text = notif.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                AnimatedVisibility(visible = showBody && notif.message.isNotBlank()) {
                    Text(
                        text = notif.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }

                val canDismissRemote = notif.isLiveSession && notif.eventFlags.hasNegativeAction
                if (otpCode != null || detectedUrl != null || canOpenLocalApp || canDismissRemote || notif.eventFlags.isImportant) {
                    Spacer(Modifier.height(6.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.horizontalScroll(rememberScrollState())
                    ) {
                        if (otpCode != null) {
                            AssistChip(
                                onClick = {
                                    repository.copyTextToClipboard(otpCode)
                                    Toast.makeText(context, "已复制验证码：$otpCode", Toast.LENGTH_SHORT).show()
                                },
                                label = { Text("复制验证码 $otpCode") },
                                leadingIcon = {
                                    Icon(
                                        Icons.Default.ContentCopy,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            )
                        }
                        if (detectedUrl != null) {
                            AssistChip(
                                onClick = {
                                    val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse(detectedUrl)).apply {
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }
                                    runCatching { context.startActivity(browserIntent) }
                                        .onFailure {
                                            Toast.makeText(context, "无法打开链接", Toast.LENGTH_SHORT).show()
                                        }
                                },
                                label = { Text("打开链接") },
                                leadingIcon = {
                                    Icon(
                                        Icons.Default.Link,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            )
                        }
                        if (canOpenLocalApp) {
                            AssistChip(
                                onClick = {
                                    AppJumpMapper.resolveLaunchIntent(context, notif.appIdentifier)?.let { intent ->
                                        runCatching { context.startActivity(intent) }
                                    }
                                },
                                label = { Text("打开应用") },
                                leadingIcon = {
                                    Icon(
                                        Icons.AutoMirrored.Filled.OpenInNew,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            )
                        }
                        if (canDismissRemote) {
                            AssistChip(
                                onClick = {
                                    if (onDismissOnIPhone(notif.uid)) {
                                        Toast.makeText(context, "已同步清除 iPhone 通知", Toast.LENGTH_SHORT).show()
                                    }
                                },
                                label = { Text("清 iPhone") },
                                leadingIcon = {
                                    Icon(
                                        Icons.Default.Done,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            )
                        }
                        if (notif.eventFlags.isImportant) {
                            Badge { Text("重要") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CategoryIcon(category: AncsCategoryId) {
    val icon = when (category) {
        AncsCategoryId.IncomingCall, AncsCategoryId.MissedCall -> Icons.Default.Phone
        AncsCategoryId.Voicemail -> Icons.Default.Voicemail
        AncsCategoryId.Social -> Icons.Default.People
        AncsCategoryId.Email -> Icons.Default.Email
        AncsCategoryId.Schedule -> Icons.Default.CalendarToday
        AncsCategoryId.News -> Icons.AutoMirrored.Filled.Article
        AncsCategoryId.HealthAndFitness -> Icons.Default.FitnessCenter
        AncsCategoryId.BusinessAndFinance -> Icons.Default.BusinessCenter
        AncsCategoryId.Location -> Icons.Default.LocationOn
        AncsCategoryId.Entertainment -> Icons.Default.MusicNote
        AncsCategoryId.Other -> Icons.Default.Notifications
    }
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.primaryContainer,
        modifier = Modifier.size(36.dp)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                icon,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onPrimaryContainer
            )
        }
    }
}

/** ANCS date format: yyyyMMdd'T'HHmmss — convert to readable HH:mm */
private fun formatAncsDate(raw: String): String = try {
    val formatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss")
    val dt = java.time.LocalDateTime.parse(raw, formatter)
    dt.format(DateTimeFormatter.ofPattern("HH:mm"))
} catch (_: Exception) { raw }
