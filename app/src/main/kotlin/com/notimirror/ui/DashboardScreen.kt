package com.notimirror.ui

import android.content.Intent
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.notimirror.ble.ConnectionState
import com.notimirror.data.AncsCategoryId
import com.notimirror.data.IPhoneNotification
import com.notimirror.utils.AppJumpMapper
import com.notimirror.utils.AppNameFormatter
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
    val notifications by vm.notifications.collectAsState()
    val connectionState by vm.connectionState.collectAsState()
    val showBody by vm.showBody.collectAsState()
    val filteredApps by vm.filteredApps.collectAsState()
    val blockedKeywords by vm.blockedKeywords.collectAsState()
    val lastDeviceAddress by vm.lastDeviceAddress.collectAsState()
    val autoReconnect by vm.autoReconnect.collectAsState()
    val appDisplayNames by vm.repository.appDisplayNames.collectAsState()

    var searchExpanded by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var selectedAppFilter by remember { mutableStateOf<String?>(null) }

    // Auto-connect to saved device when address becomes available
    var hasAttemptedConnection by remember { mutableStateOf(false) }
    LaunchedEffect(lastDeviceAddress) {
        if (!hasAttemptedConnection &&
            connectionState == ConnectionState.Disconnected &&
            autoReconnect &&
            lastDeviceAddress != null
        ) {
            hasAttemptedConnection = true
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

    // Distinct apps for quick filter chips
    val availableApps = remember(baseNotifications, appDisplayNames) {
        baseNotifications
            .map { it.appIdentifier }
            .filter { it.isNotBlank() }
            .distinct()
    }

    // Reset chip filter if the selected app no longer exists in list
    LaunchedEffect(availableApps) {
        if (selectedAppFilter != null && selectedAppFilter !in availableApps) {
            selectedAppFilter = null
        }
    }

    // Apply chip + search query filter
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
                title = { Text("NotiMirror") },
                actions = {
                    IconButton(onClick = {
                        searchExpanded = !searchExpanded
                        if (!searchExpanded) searchQuery = ""
                    }) {
                        Icon(
                            if (searchExpanded) Icons.Default.SearchOff else Icons.Default.Search,
                            contentDescription = "搜索通知"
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
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            if (baseNotifications.isEmpty()) {
                EmptyState(connectionState, onNavigatePairing)
            } else {
                Column(modifier = Modifier.fillMaxSize()) {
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
                            "共 ${visibleNotifications.size} 条通知（长按可复制正文）",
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
                if (otpCode != null || canOpenLocalApp || canDismissRemote || notif.eventFlags.isImportant) {
                    Spacer(Modifier.height(6.dp))
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (otpCode != null) {
                            item {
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
                        }
                        if (canOpenLocalApp) {
                            item {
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
                        }
                        if (canDismissRemote) {
                            item {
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
                        }
                        if (notif.eventFlags.isImportant) {
                            item { Badge { Text("重要") } }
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
