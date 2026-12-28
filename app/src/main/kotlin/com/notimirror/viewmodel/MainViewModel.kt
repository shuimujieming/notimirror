package com.notimirror.viewmodel

import android.bluetooth.le.ScanResult
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.notimirror.ble.BleConnectionManager
import com.notimirror.ble.BleScanner
import com.notimirror.ble.ConnectionState
import com.notimirror.ble.ScanEvent
import com.notimirror.data.AppSettings
import com.notimirror.data.IPhoneNotification
import com.notimirror.data.NotificationRepository
import com.notimirror.di.AppContainer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class MainViewModel(
    val repository: NotificationRepository,
    val connectionManager: BleConnectionManager,
    val bleScanner: BleScanner,
    val settings: AppSettings
) : ViewModel() {

    val notifications: StateFlow<List<IPhoneNotification>> = repository.notifications
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val connectionState: StateFlow<ConnectionState> = connectionManager.connectionState
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ConnectionState.Disconnected)

    val debugEvents: StateFlow<List<String>> = repository.debugEvents
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val showBody: StateFlow<Boolean> = settings.showBody
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    val keepScreenAwake: StateFlow<Boolean> = settings.keepScreenAwake
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val autoReconnect: StateFlow<Boolean> = settings.autoReconnect
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    val filteredApps: StateFlow<Set<String>> = settings.filteredApps
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    val showAndroidNotifications: StateFlow<Boolean> = settings.showAndroidNotifications
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    val floatingBannerEnabled: StateFlow<Boolean> = settings.floatingBannerEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    val bannerStyleMode: StateFlow<String> = settings.bannerStyleMode
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "video_game_capsule")

    val bannerPosition: StateFlow<String> = settings.bannerPosition
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "top_center")

    val bannerPaused: StateFlow<Boolean> = settings.bannerPaused
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val bannerDurationSec: StateFlow<Int> = settings.bannerDurationSec
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 5)

    val bannerSoundEnabled: StateFlow<Boolean> = settings.bannerSoundEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    val syncDismissToIPhone: StateFlow<Boolean> = settings.syncDismissToIPhone
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    val autoCopyOtp: StateFlow<Boolean> = settings.autoCopyOtp
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    val openTargetAppOnTap: StateFlow<Boolean> = settings.openTargetAppOnTap
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    val blockedKeywords: StateFlow<Set<String>> = settings.blockedKeywords
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    val verboseDebugLogging: StateFlow<Boolean> = settings.verboseDebugLogging
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val lastDeviceAddress: StateFlow<String?> = settings.lastDeviceAddress
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    private val _scanResults = MutableStateFlow<List<ScanResult>>(emptyList())
    val scanResults: StateFlow<List<ScanResult>> = _scanResults.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private var scanJob: Job? = null
    private var hasAttemptedAutoConnect = false
    private var manuallyDisconnected = false

    fun shouldAutoConnectOnLaunch(): Boolean {
        if (hasAttemptedAutoConnect || manuallyDisconnected) return false
        hasAttemptedAutoConnect = true
        return true
    }

    fun markManuallyDisconnected() {
        manuallyDisconnected = true
    }

    fun clearManualDisconnect() {
        manuallyDisconnected = false
        hasAttemptedAutoConnect = true
    }

    fun startScan() {
        scanJob?.cancel()
        _scanResults.update { emptyList() }
        _isScanning.update { true }
        scanJob = viewModelScope.launch {
            try {
                bleScanner.scanForAllDevices().collect { event ->
                    when (event) {
                        is ScanEvent.DeviceFound -> {
                            _scanResults.update { current ->
                                val existing = current.indexOfFirst { it.device.address == event.result.device.address }
                                if (existing >= 0) current else current + event.result
                            }
                        }
                        is ScanEvent.ScanFailed -> _isScanning.update { false }
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
            } finally {
                _isScanning.update { false }
            }
        }
    }

    fun stopScan() {
        scanJob?.cancel()
        scanJob = null
        _isScanning.update { false }
    }

    fun clearNotifications() = repository.clear()
    fun clearDebugEvents() = repository.clearDebugEvents()

    fun setShowBody(v: Boolean) = viewModelScope.launch { settings.setShowBody(v) }
    fun setKeepScreenAwake(v: Boolean) = viewModelScope.launch { settings.setKeepScreenAwake(v) }
    fun setAutoReconnect(v: Boolean) = viewModelScope.launch { settings.setAutoReconnect(v) }
    fun setShowAndroidNotifications(v: Boolean) = viewModelScope.launch { settings.setShowAndroidNotifications(v) }
    fun setFloatingBannerEnabled(v: Boolean) = viewModelScope.launch { settings.setFloatingBannerEnabled(v) }
    fun setBannerStyleMode(mode: String) = viewModelScope.launch { settings.setBannerStyleMode(mode) }
    fun setBannerPosition(pos: String) = viewModelScope.launch { settings.setBannerPosition(pos) }
    fun setBannerPaused(v: Boolean) = viewModelScope.launch { settings.setBannerPaused(v) }
    fun toggleBannerPaused() = viewModelScope.launch { settings.setBannerPaused(!bannerPaused.value) }
    fun setBannerDurationSec(sec: Int) = viewModelScope.launch { settings.setBannerDurationSec(sec) }
    fun setBannerSoundEnabled(v: Boolean) = viewModelScope.launch { settings.setBannerSoundEnabled(v) }
    fun setSyncDismissToIPhone(v: Boolean) = viewModelScope.launch { settings.setSyncDismissToIPhone(v) }
    fun dismissOnIPhone(uid: Int): Boolean = repository.dismissOnIPhone(uid)
    fun setAutoCopyOtp(v: Boolean) = viewModelScope.launch { settings.setAutoCopyOtp(v) }
    fun setOpenTargetAppOnTap(v: Boolean) = viewModelScope.launch { settings.setOpenTargetAppOnTap(v) }
    fun addBlockedKeyword(keyword: String) = viewModelScope.launch { settings.addBlockedKeyword(keyword) }
    fun removeBlockedKeyword(keyword: String) = viewModelScope.launch { settings.removeBlockedKeyword(keyword) }
    fun testFloatingBanner() = repository.showTestFloatingBanner()
    fun setVerboseDebugLogging(v: Boolean) = viewModelScope.launch { settings.setVerboseDebugLogging(v) }
    fun toggleFilteredApp(bundleId: String) = viewModelScope.launch { settings.toggleFilteredApp(bundleId) }
    fun setLastDeviceAddress(address: String) = viewModelScope.launch { settings.setLastDeviceAddress(address) }

    class Factory(private val container: AppContainer) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            MainViewModel(
                container.repository,
                container.connectionManager,
                container.bleScanner,
                container.settings
            ) as T
    }
}
