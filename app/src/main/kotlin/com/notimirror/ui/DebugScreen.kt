package com.notimirror.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.notimirror.ble.ConnectionState
import com.notimirror.viewmodel.MainViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DebugScreen(vm: MainViewModel, onBack: () -> Unit) {
    val debugEvents by vm.debugEvents.collectAsState()
    val connectionState by vm.connectionState.collectAsState()
    val listState = rememberLazyListState()

    // Auto-scroll only when new events arrive, not on every recomposition
    LaunchedEffect(debugEvents.firstOrNull()) {
        if (debugEvents.isNotEmpty() && listState.firstVisibleItemIndex <= 5) {
            listState.scrollToItem(0)  // Use scrollToItem instead of animateScrollToItem for performance
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("调试日志 — ANCS") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(onClick = { vm.clearDebugEvents() }) {
                        Icon(Icons.Default.Delete, contentDescription = "清空日志")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            // Connection state banner
            Surface(
                color = when (connectionState) {
                    is ConnectionState.ServiceDiscovered -> MaterialTheme.colorScheme.primaryContainer
                    ConnectionState.Disconnected -> MaterialTheme.colorScheme.errorContainer
                    else -> MaterialTheme.colorScheme.surfaceVariant
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                val stateLabel = when (val s = connectionState) {
                    is ConnectionState.ServiceDiscovered -> if (s.hasAncs) "已连接（ANCS 已就绪）" else "已连接（未发现 ANCS）"
                    ConnectionState.Connected -> "已连接，正在发现服务…"
                    ConnectionState.Connecting -> "正在连接…"
                    ConnectionState.Disconnected -> "未连接"
                    is ConnectionState.Error -> "连接异常：${s.message}"
                }
                Text(
                    "连接状态：$stateLabel",
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.labelMedium
                )
            }

            if (debugEvents.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp)
                ) {
                    Text(
                        "暂无日志。连接 iPhone 后将在此显示实时 ANCS 事件。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background),
                    contentPadding = PaddingValues(8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    items(
                        count = debugEvents.size,
                        key = { index -> "$index-${debugEvents[index].hashCode()}" }
                    ) { index ->
                        Text(
                            text = debugEvents[index],
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.85f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp, vertical = 1.dp)
                        )
                    }
                }
            }
        }
    }
}
