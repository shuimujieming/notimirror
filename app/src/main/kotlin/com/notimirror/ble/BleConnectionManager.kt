package com.notimirror.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

private const val TAG = "BleConnectionManager"
private const val REQUESTED_MTU = 517
private const val DESCRIPTOR_WRITE_TIMEOUT_MS = 5_000L
private const val MTU_DISCOVERY_FALLBACK_MS = 1_500L
private const val CONNECT_TIMEOUT_MS = 35_000L

sealed class ConnectionState {
    object Disconnected : ConnectionState()
    object Connecting : ConnectionState()
    object Connected : ConnectionState()
    data class ServiceDiscovered(val hasAncs: Boolean) : ConnectionState()
    data class Error(val message: String) : ConnectionState()
}

sealed class GattEvent {
    data class CharacteristicChanged(val uuid: UUID, val data: ByteArray) : GattEvent()
    data class WriteResult(val uuid: UUID, val status: Int, val commandId: Byte = -1) : GattEvent()
}

@SuppressLint("MissingPermission")
class BleConnectionManager(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val gattLock = Any()
    private val writeLock = Any()

    @Volatile
    private var gatt: BluetoothGatt? = null
    private var connectedDevice: BluetoothDevice? = null
    private var isPassiveAutoConnect = false
    private var discoveryStarted = false
    private var mtuFallbackJob: Job? = null
    private var connectTimeoutJob: Job? = null

    private val _connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _gattEvents = MutableSharedFlow<GattEvent>(replay = 0, extraBufferCapacity = 128)
    val gattEvents: SharedFlow<GattEvent> = _gattEvents.asSharedFlow()

    // Pending write queue — Android BLE allows only one in-flight write at a time
    private val writeQueue = ArrayDeque<Pair<UUID, ByteArray>>()
    private var writeInFlight = false
    private var inFlightWriteCommandId: Byte = -1
    private var pendingDescriptorWrite: CompletableDeferred<Int>? = null

    private fun isActiveGatt(candidate: BluetoothGatt): Boolean = synchronized(gattLock) {
        candidate === this.gatt
    }

    private fun triggerServiceDiscovery(activeGatt: BluetoothGatt) {
        val shouldDiscover = synchronized(gattLock) {
            if (activeGatt !== this.gatt || discoveryStarted) {
                false
            } else {
                discoveryStarted = true
                mtuFallbackJob?.cancel()
                mtuFallbackJob = null
                true
            }
        }
        if (shouldDiscover) {
            Log.d(TAG, "Discovering GATT services…")
            activeGatt.discoverServices()
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {

        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (!isActiveGatt(gatt)) {
                Log.d(TAG, "Ignoring onConnectionStateChange from stale GATT (status=$status, newState=$newState)")
                gatt.close()
                return
            }

            when {
                newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS -> {
                    Log.d(TAG, "Connected to GATT, negotiating MTU before service discovery…")
                    synchronized(gattLock) {
                        connectTimeoutJob?.cancel()
                        connectTimeoutJob = null
                        discoveryStarted = false
                    }
                    _connectionState.value = ConnectionState.Connected
                    val mtuRequested = gatt.requestMtu(REQUESTED_MTU)
                    if (!mtuRequested) {
                        Log.d(TAG, "requestMtu returned false, discovering services directly")
                        triggerServiceDiscovery(gatt)
                    } else {
                        synchronized(gattLock) {
                            mtuFallbackJob?.cancel()
                            mtuFallbackJob = scope.launch {
                                delay(MTU_DISCOVERY_FALLBACK_MS)
                                triggerServiceDiscovery(gatt)
                            }
                        }
                    }
                }
                newState == BluetoothProfile.STATE_DISCONNECTED -> {
                    Log.d(TAG, "Disconnected from GATT (status=$status)")
                    closeActiveGattLocked(gatt)
                    _connectionState.value = ConnectionState.Disconnected
                }
                else -> {
                    Log.w(TAG, "GATT status=$status newState=$newState")
                    closeActiveGattLocked(gatt)
                    _connectionState.value = ConnectionState.Error("GATT error status=$status")
                }
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            if (!isActiveGatt(gatt)) return
            Log.d(TAG, "MTU changed: mtu=$mtu status=$status")
            triggerServiceDiscovery(gatt)
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (!isActiveGatt(gatt)) return
            if (status != BluetoothGatt.GATT_SUCCESS) {
                _connectionState.value = ConnectionState.Error("Service discovery failed status=$status")
                return
            }
            val hasAncs = gatt.getService(AncsUuids.SERVICE) != null
            Log.d(TAG, "Services discovered, hasAncs=$hasAncs")
            _connectionState.value = ConnectionState.ServiceDiscovered(hasAncs)
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            if (!isActiveGatt(gatt)) return
            // CRITICAL: Copy byte array IMMEDIATELY - Android BLE reuses buffers
            val dataCopy = value.copyOf()
            Log.d(TAG, "Characteristic changed: ${characteristic.uuid}, ${dataCopy.size} bytes")
            _gattEvents.tryEmit(GattEvent.CharacteristicChanged(characteristic.uuid, dataCopy))
        }

        @Deprecated("Used on older API levels")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic
        ) {
            if (Build.VERSION.SDK_INT >= 33) return
            if (!isActiveGatt(gatt)) return
            @Suppress("DEPRECATION")
            val value = characteristic.value ?: return
            val dataCopy = value.copyOf()
            Log.d(TAG, "Characteristic changed (legacy): ${characteristic.uuid}, ${dataCopy.size} bytes")
            _gattEvents.tryEmit(GattEvent.CharacteristicChanged(characteristic.uuid, dataCopy))
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            if (!isActiveGatt(gatt)) return
            val cmdId = synchronized(writeLock) {
                val id = inFlightWriteCommandId
                inFlightWriteCommandId = -1
                writeInFlight = false
                id
            }
            _gattEvents.tryEmit(GattEvent.WriteResult(characteristic.uuid, status, cmdId))
            drainWriteQueue()
        }

        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int
        ) {
            if (!isActiveGatt(gatt)) return
            Log.d(TAG, "Descriptor write ${descriptor.uuid} (char=${descriptor.characteristic?.uuid}) status=$status")
            val deferred = synchronized(gattLock) {
                val current = pendingDescriptorWrite
                pendingDescriptorWrite = null
                current
            }
            deferred?.complete(status)
        }
    }

    private fun closeActiveGattLocked(expectedGatt: BluetoothGatt? = null) {
        val toClose: BluetoothGatt?
        val pendingDesc: CompletableDeferred<Int>?
        synchronized(gattLock) {
            if (expectedGatt != null && this.gatt !== expectedGatt) {
                expectedGatt.close()
                return
            }
            connectTimeoutJob?.cancel()
            connectTimeoutJob = null
            mtuFallbackJob?.cancel()
            mtuFallbackJob = null
            discoveryStarted = false
            isPassiveAutoConnect = false
            pendingDesc = pendingDescriptorWrite
            pendingDescriptorWrite = null
            toClose = this.gatt
            this.gatt = null
        }
        synchronized(writeLock) {
            writeQueue.clear()
            writeInFlight = false
            inFlightWriteCommandId = -1
        }
        pendingDesc?.complete(BluetoothGatt.GATT_FAILURE)
        toClose?.close()
    }

    /**
     * Connects to the iPhone over BLE.
     *
     * @param autoConnect When false, performs a fast direct connect with a 35s timeout.
     *   When true, hands off to the BLE hardware Filter Accept List for ultra-low-power
     *   passive reconnection when the iPhone returns into range.
     */
    fun connect(device: BluetoothDevice, autoConnect: Boolean = false) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT)
            != PackageManager.PERMISSION_GRANTED
        ) {
            Log.w(TAG, "Cannot connect to ${device.address}: BLUETOOTH_CONNECT permission missing")
            _connectionState.value = ConnectionState.Error("缺少蓝牙连接权限")
            return
        }
        synchronized(gattLock) {
            val currentState = _connectionState.value
            val sameDevice = connectedDevice?.address == device.address
            val upgradingPassiveToDirect = isPassiveAutoConnect && !autoConnect && currentState is ConnectionState.Connecting
            if (this.gatt != null && sameDevice && !upgradingPassiveToDirect &&
                currentState !is ConnectionState.Disconnected &&
                currentState !is ConnectionState.Error
            ) {
                Log.d(TAG, "Already connecting/connected to ${device.address} (state=$currentState, passive=$isPassiveAutoConnect), skipping duplicate connect")
                return
            }

            val oldGatt = this.gatt
            if (oldGatt != null) {
                Log.d(TAG, "Closing previous GATT instance before connecting to ${device.address} (autoConnect=$autoConnect)")
                connectTimeoutJob?.cancel()
                connectTimeoutJob = null
                mtuFallbackJob?.cancel()
                mtuFallbackJob = null
                discoveryStarted = false
                pendingDescriptorWrite?.complete(BluetoothGatt.GATT_FAILURE)
                pendingDescriptorWrite = null
                this.gatt = null
                oldGatt.disconnect()
                oldGatt.close()
            }
            synchronized(writeLock) {
                writeQueue.clear()
                writeInFlight = false
                inFlightWriteCommandId = -1
            }

            connectedDevice = device
            isPassiveAutoConnect = autoConnect
            Log.d(TAG, "Connecting to ${device.address} (autoConnect=$autoConnect)")
            _connectionState.value = ConnectionState.Connecting
            val newGatt = try {
                device.connectGatt(context, autoConnect, gattCallback, BluetoothDevice.TRANSPORT_LE)
            } catch (e: SecurityException) {
                Log.w(TAG, "connectGatt blocked by SecurityException: ${e.message}")
                isPassiveAutoConnect = false
                _connectionState.value = ConnectionState.Error("缺少蓝牙连接权限")
                return
            }
            if (newGatt == null) {
                Log.w(TAG, "connectGatt returned null for ${device.address}")
                isPassiveAutoConnect = false
                _connectionState.value = ConnectionState.Disconnected
                return
            }
            this.gatt = newGatt
            connectTimeoutJob?.cancel()
            connectTimeoutJob = if (!autoConnect) {
                scope.launch {
                    delay(CONNECT_TIMEOUT_MS)
                    val timedOut = synchronized(gattLock) {
                        this@BleConnectionManager.gatt === newGatt &&
                            _connectionState.value is ConnectionState.Connecting
                    }
                    if (timedOut) {
                        Log.w(TAG, "GATT direct connect timed out after ${CONNECT_TIMEOUT_MS / 1000}s — closing and resetting")
                        closeActiveGattLocked(newGatt)
                        _connectionState.value = ConnectionState.Disconnected
                    }
                }
            } else {
                null // Hardware passive autoConnect stays armed at near-zero power until iPhone returns
            }
        }
    }

    fun disconnect() {
        val currentGatt = synchronized(gattLock) { this.gatt }
        currentGatt?.disconnect()
        closeActiveGattLocked()
        _connectionState.value = ConnectionState.Disconnected
    }

    fun reconnect() {
        val device = connectedDevice ?: return
        closeActiveGattLocked()
        _connectionState.value = ConnectionState.Disconnected
        scope.launch {
            delay(1500)
            connect(device)
        }
    }

    /**
     * Enables notifications on a characteristic by writing 0x0100 to its CCCD descriptor,
     * suspending until Android invokes onDescriptorWrite so sequential subscriptions never collide.
     */
    suspend fun enableNotifications(characteristicUuid: UUID): Boolean {
        val deferred = CompletableDeferred<Int>()
        val started = synchronized(gattLock) {
            val activeGatt = this.gatt ?: return false
            val service = activeGatt.getService(AncsUuids.SERVICE) ?: return false
            val characteristic = service.getCharacteristic(characteristicUuid) ?: return false

            activeGatt.setCharacteristicNotification(characteristic, true)

            val descriptor = characteristic.getDescriptor(AncsUuids.CLIENT_CHARACTERISTIC_CONFIG)
                ?: return false

            pendingDescriptorWrite?.complete(BluetoothGatt.GATT_FAILURE)
            pendingDescriptorWrite = deferred

            val ok = if (Build.VERSION.SDK_INT >= 33) {
                activeGatt.writeDescriptor(
                    descriptor,
                    BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                ) == BluetoothGatt.GATT_SUCCESS
            } else {
                @Suppress("DEPRECATION")
                descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                @Suppress("DEPRECATION")
                activeGatt.writeDescriptor(descriptor)
            }

            if (!ok) {
                pendingDescriptorWrite = null
            }
            ok
        }

        if (!started) {
            Log.w(TAG, "Failed to initiate writeDescriptor for $characteristicUuid")
            return false
        }

        val status = withTimeoutOrNull(DESCRIPTOR_WRITE_TIMEOUT_MS) {
            deferred.await()
        }
        synchronized(gattLock) {
            if (pendingDescriptorWrite === deferred) {
                pendingDescriptorWrite = null
            }
        }
        if (status == null) {
            Log.w(TAG, "Timed out waiting for onDescriptorWrite for $characteristicUuid")
            return false
        }
        return status == BluetoothGatt.GATT_SUCCESS
    }

    /**
     * Queued write to the ANCS Control Point characteristic.
     * Android BLE only allows one in-flight GATT write; this queue serialises them.
     */
    fun writeControlPoint(data: ByteArray) {
        synchronized(writeLock) {
            writeQueue.addLast(Pair(AncsUuids.CONTROL_POINT, data))
        }
        drainWriteQueue()
    }

    private fun drainWriteQueue() {
        val next = synchronized(writeLock) {
            if (writeInFlight || writeQueue.isEmpty()) return
            val item = writeQueue.removeFirst()
            writeInFlight = true
            inFlightWriteCommandId = item.second.firstOrNull() ?: -1
            item
        }
        performWrite(next.first, next.second)
    }

    private fun performWrite(uuid: UUID, data: ByteArray) {
        val activeGatt = synchronized(gattLock) { this.gatt }
        val service = activeGatt?.getService(AncsUuids.SERVICE)
        val characteristic = service?.getCharacteristic(uuid)
        val cmdId = data.firstOrNull() ?: -1
        if (activeGatt == null || characteristic == null) {
            synchronized(writeLock) {
                writeInFlight = false
                inFlightWriteCommandId = -1
            }
            _gattEvents.tryEmit(GattEvent.WriteResult(uuid, BluetoothGatt.GATT_FAILURE, cmdId))
            drainWriteQueue()
            return
        }

        val initiated = if (Build.VERSION.SDK_INT >= 33) {
            activeGatt.writeCharacteristic(
                characteristic,
                data,
                BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            ) == BluetoothGatt.GATT_SUCCESS
        } else {
            @Suppress("DEPRECATION")
            characteristic.value = data
            @Suppress("DEPRECATION")
            activeGatt.writeCharacteristic(characteristic)
        }

        if (!initiated) {
            Log.w(TAG, "writeCharacteristic failed immediately for $uuid")
            synchronized(writeLock) {
                writeInFlight = false
                inFlightWriteCommandId = -1
            }
            _gattEvents.tryEmit(GattEvent.WriteResult(uuid, BluetoothGatt.GATT_FAILURE, cmdId))
            drainWriteQueue()
        }
    }

    fun performNotificationAction(uid: Int, isPositive: Boolean) {
        val actionId = if (isPositive) NotificationActionId.POSITIVE else NotificationActionId.NEGATIVE
        val command = buildPerformNotificationActionCommand(uid, actionId)
        writeControlPoint(command)
    }

    fun isConnected() = _connectionState.value is ConnectionState.ServiceDiscovered
}
