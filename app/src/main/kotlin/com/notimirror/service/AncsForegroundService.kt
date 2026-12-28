package com.notimirror.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.notimirror.MainActivity
import com.notimirror.NotiMirrorApp
import com.notimirror.R
import com.notimirror.ble.AncsClient
import com.notimirror.ble.BleConnectionManager
import com.notimirror.ble.BleScanner
import com.notimirror.ble.ConnectionState
import com.notimirror.ble.ScanEvent
import com.notimirror.data.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

private const val TAG = "AncsForegroundService"
private const val CHANNEL_ID = "ancs_service"
private const val NOTIFICATION_ID = 1

const val ACTION_CONNECT = "com.notimirror.action.CONNECT"
const val ACTION_DISCONNECT = "com.notimirror.action.DISCONNECT"
const val ACTION_TOGGLE_PAUSE = "com.notimirror.action.TOGGLE_PAUSE"
const val EXTRA_DEVICE_ADDRESS = "device_address"

class AncsForegroundService : Service() {

    private val app get() = application as NotiMirrorApp
    private val bleScanner: BleScanner get() = app.container.bleScanner
    private val connectionManager: BleConnectionManager get() = app.container.connectionManager
    @Suppress("unused") // referenced to force init of BLE event loop
    private val ancsClient: AncsClient get() = app.container.ancsClient
    private val settings: AppSettings get() = app.container.settings

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var targetAddress: String? = null
    private var reconnectEnabled = true
    private var reconnectJob: Job? = null
    private var reconnectAttempt = 0
    private var inPassiveWaitMode = false
    @Volatile
    private var foregroundActive = false
    @Volatile
    private var lastStatusText = "等待连接 iPhone…"
    @Volatile
    private var isBannerPaused = false
    private val fastRetryDelaysMs = longArrayOf(3_000L, 5_000L)

    private val bluetoothStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                BluetoothAdapter.STATE_OFF, BluetoothAdapter.STATE_TURNING_OFF -> {
                    Log.d(TAG, "Bluetooth turned off — pausing reconnect")
                    cancelPendingReconnect()
                    app.container.repository.stopActiveCallAlert()
                    connectionManager.disconnect()
                    updateNotification("蓝牙已关闭")
                }
                BluetoothAdapter.STATE_ON -> {
                    Log.d(TAG, "Bluetooth turned on — attempting reconnect")
                    reconnectAttempt = 0
                    val address = targetAddress
                    if (reconnectEnabled && address != null) {
                        cancelPendingReconnect()
                        reconnectJob = scope.launch {
                            delay(1_000)
                            reconnectToAddress(address)
                        }
                    }
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        if (!hasBluetoothConnectPermission()) {
            Log.w(TAG, "Missing BLUETOOTH_CONNECT permission — stopping foreground service safely")
            stopSelf()
            return
        }
        // Touch ancsClient to ensure its init {} block runs before BLE events arrive
        app.container.ancsClient
        createNotificationChannel()
        val fgStarted = runCatching {
            val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            } else {
                0
            }
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                buildNotification("等待连接 iPhone…"),
                fgType
            )
        }.onFailure { e ->
            Log.w(TAG, "Failed to enter foreground (permission revoked?): ${e.message}")
        }.isSuccess
        if (!fgStarted) {
            stopSelf()
            return
        }
        foregroundActive = true
        ContextCompat.registerReceiver(
            this,
            bluetoothStateReceiver,
            IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_EXPORTED
        )
        observeConnectionState()
        settings.bannerPaused.onEach { paused ->
            isBannerPaused = paused
            updateNotification(lastStatusText)
        }.launchIn(scope)

        // Load last connected device from settings and recover if service started while disconnected
        scope.launch {
            val saved = settings.lastDeviceAddress.first()
            if (targetAddress == null && saved != null) {
                targetAddress = saved
                if (reconnectEnabled && connectionManager.connectionState.value is ConnectionState.Disconnected) {
                    maybeReconnect()
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!foregroundActive || !hasBluetoothConnectPermission()) {
            stopSelf()
            return START_NOT_STICKY
        }
        when (intent?.action) {
            null -> {
                // System restarted this START_STICKY service after process eviction
                reconnectEnabled = true
                scope.launch {
                    val address = targetAddress ?: settings.lastDeviceAddress.first()
                    val autoReconnect = settings.autoReconnect.first()
                    if (address != null && autoReconnect &&
                        connectionManager.connectionState.value is ConnectionState.Disconnected
                    ) {
                        targetAddress = address
                        reconnectAttempt = 0
                        reconnectToAddress(address, autoConnect = false)
                    }
                }
            }
            ACTION_CONNECT -> {
                cancelPendingReconnect()
                reconnectEnabled = true
                reconnectAttempt = 0
                inPassiveWaitMode = false
                val address = intent.getStringExtra(EXTRA_DEVICE_ADDRESS)
                if (address != null) {
                    targetAddress = address
                    scope.launch { settings.setLastDeviceAddress(address) }
                    reconnectToAddress(address, autoConnect = false)
                } else {
                    scanAndConnect()
                }
            }
            ACTION_DISCONNECT -> {
                reconnectEnabled = false
                cancelPendingReconnect()
                connectionManager.disconnect()
                stopSelf()
            }
            ACTION_TOGGLE_PAUSE -> {
                scope.launch {
                    settings.toggleBannerPaused()
                }
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        runCatching { unregisterReceiver(bluetoothStateReceiver) }
        cancelPendingReconnect()
        app.container.repository.stopActiveCallAlert()
        scope.cancel()
        connectionManager.disconnect()
        super.onDestroy()
    }

    private fun hasBluetoothConnectPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.BLUETOOTH_CONNECT
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun reconnectToAddress(address: String, autoConnect: Boolean = false) {
        scope.launch {
            if (!hasBluetoothConnectPermission()) {
                Log.w(TAG, "Missing BLUETOOTH_CONNECT permission, skipping reconnect")
                updateNotification("缺少蓝牙连接权限")
                return@launch
            }
            @Suppress("MissingPermission")
            val adapter = (getSystemService(BLUETOOTH_SERVICE) as BluetoothManager).adapter
            if (adapter == null || !adapter.isEnabled) {
                Log.d(TAG, "Bluetooth adapter disabled, deferring reconnect")
                updateNotification("蓝牙已关闭")
                return@launch
            }
            inPassiveWaitMode = autoConnect
            val device = adapter.getRemoteDevice(address)
            connectionManager.connect(device, autoConnect = autoConnect)
        }
    }

    /**
     * Scans for a BLE peripheral advertising the ANCS service UUID and connects
     * to the first one found.  This works only after the iPhone is already bonded.
     */
    private fun scanAndConnect() {
        scope.launch {
            cancelPendingReconnect()
            updateNotification("正在搜索 iPhone…")
            val event = bleScanner.scanForAncsDevices()
                .filterIsInstance<ScanEvent.DeviceFound>()
                .firstOrNull()
                ?: run {
                    updateNotification("蓝牙未开启或未发现 iPhone")
                    return@launch
                }

            val device = event.result.device
            targetAddress = device.address
            settings.setLastDeviceAddress(device.address)
            Log.d(TAG, "Found ANCS device: ${device.address}")
            updateNotification("正在连接 ${device.name ?: device.address}…")
            connectionManager.connect(device)
        }
    }

    private fun observeConnectionState() {
        connectionManager.connectionState.onEach { state ->
            when (state) {
                is ConnectionState.ServiceDiscovered -> {
                    reconnectAttempt = 0
                    inPassiveWaitMode = false
                    cancelPendingReconnect()
                    updateNotification(if (state.hasAncs) "iPhone 已连接" else "已连接（未检测到 ANCS）")
                }
                ConnectionState.Disconnected -> {
                    app.container.repository.stopActiveCallAlert()
                    updateNotification("连接已断开")
                    maybeReconnect()
                }
                ConnectionState.Connecting -> {
                    cancelPendingReconnect()
                    updateNotification(
                        if (inPassiveWaitMode) "等待 iPhone 回到附近（低功耗待机）" else "正在连接 iPhone…"
                    )
                }
                ConnectionState.Connected -> {
                    cancelPendingReconnect()
                    updateNotification("正在发现通知服务…")
                }
                is ConnectionState.Error -> {
                    app.container.repository.stopActiveCallAlert()
                    updateNotification("连接异常：${state.message}")
                    maybeReconnect()
                }
            }
        }.launchIn(scope)
    }

    private fun maybeReconnect() {
        if (!reconnectEnabled) return
        val address = targetAddress ?: return
        if (reconnectJob?.isActive == true) return

        val adapter = (getSystemService(BLUETOOTH_SERVICE) as BluetoothManager).adapter
        if (adapter == null || !adapter.isEnabled) {
            updateNotification("蓝牙已关闭")
            return
        }

        reconnectJob = scope.launch {
            val autoReconnect = settings.autoReconnect.first()
            if (!autoReconnect) return@launch
            if (reconnectAttempt < fastRetryDelaysMs.size) {
                val delayMs = fastRetryDelaysMs[reconnectAttempt]
                reconnectAttempt++
                Log.d(TAG, "Fast direct reconnect in ${delayMs / 1000}s (attempt $reconnectAttempt)…")
                delay(delayMs)
                reconnectToAddress(address, autoConnect = false)
            } else {
                reconnectAttempt++
                Log.d(TAG, "iPhone appears out of range — switching to low-power hardware autoConnect")
                delay(2_000L)
                reconnectToAddress(address, autoConnect = true)
            }
        }
    }

    private fun cancelPendingReconnect() {
        reconnectJob?.cancel()
        reconnectJob = null
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "ANCS 后台连接服务",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "保持与 iPhone 的低功耗蓝牙连接"
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val togglePauseIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, AncsForegroundService::class.java).apply {
                action = ACTION_TOGGLE_PAUSE
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val displayText = if (isBannerPaused) "$text · 已暂停弹窗" else text
        val pauseLabel = if (isBannerPaused) "恢复弹窗" else "暂停弹窗"
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("果讯流转")
            .setContentText(displayText)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(0xFF0A84FF.toInt())
            .setContentIntent(openIntent)
            .addAction(R.drawable.ic_notification, pauseLabel, togglePauseIntent)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }

    private fun updateNotification(text: String) {
        lastStatusText = text
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, buildNotification(text))
    }
}
