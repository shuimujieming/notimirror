package com.notimirror.data

import android.content.Context
import android.graphics.Bitmap
import com.notimirror.service.FloatingBannerManager
import com.notimirror.service.NotificationHelper
import com.notimirror.utils.AppIconCache
import com.notimirror.utils.AppNameFormatter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

class NotificationRepository(
    private val context: Context,
    private val appSettings: AppSettings
) {
    private val notificationHelper = NotificationHelper(context)
    val floatingBannerManager = FloatingBannerManager(context)
    val appIconCache = AppIconCache(context)
    private val scope = CoroutineScope(Dispatchers.Main)
    @Volatile
    private var showAndroidNotifications = true
    @Volatile
    private var showBody = true
    @Volatile
    private var floatingBannerEnabled = true
    @Volatile
    private var verboseDebugLogging = false
    @Volatile
    private var filteredApps: Set<String> = emptySet()

    private val _notifications = MutableStateFlow<List<IPhoneNotification>>(emptyList())
    val notifications: StateFlow<List<IPhoneNotification>> = _notifications.asStateFlow()

    // Raw debug log of ANCS events (capped at 200 entries)
    private val _debugEvents = MutableStateFlow<List<String>>(emptyList())
    val debugEvents: StateFlow<List<String>> = _debugEvents.asStateFlow()

    // Call history tracking
    private val _callHistory = MutableStateFlow(CallHistoryState())
    val callHistory: StateFlow<CallHistoryState> = _callHistory.asStateFlow()

    // App display name cache (bundle ID -> display name from iOS)
    private val _appDisplayNames = MutableStateFlow<Map<String, String>>(emptyMap())
    val appDisplayNames: StateFlow<Map<String, String>> = _appDisplayNames.asStateFlow()

    init {
        // Observe the setting for showing Android notifications
        appSettings.showAndroidNotifications.onEach { enabled ->
            showAndroidNotifications = enabled
        }.launchIn(scope)

        appSettings.showBody.onEach { enabled ->
            showBody = enabled
        }.launchIn(scope)

        appSettings.floatingBannerEnabled.onEach { enabled ->
            floatingBannerEnabled = enabled
        }.launchIn(scope)

        appSettings.appDisplayNames.onEach { names ->
            _appDisplayNames.value = names
            // Pre-fetch original iOS icons for already-known apps so future notifications have them immediately
            names.keys.forEach { appIconCache.fetchIconIfNeeded(it) }
        }.launchIn(scope)

        appSettings.verboseDebugLogging.onEach { enabled ->
            verboseDebugLogging = enabled
        }.launchIn(scope)

        appSettings.filteredApps.onEach { apps ->
            val newlyFiltered = apps - filteredApps
            filteredApps = apps
            if (newlyFiltered.isNotEmpty()) {
                _notifications.value
                    .filter { it.appIdentifier in newlyFiltered }
                    .forEach { notificationHelper.cancelNotification(it.uid) }
            }
        }.launchIn(scope)
    }

    fun stopActiveCallAlert() {
        notificationHelper.stopCallVibration()
    }

    fun addOrUpdate(notification: IPhoneNotification) {
        _notifications.update { current ->
            val index = current.indexOfFirst { it.uid == notification.uid }
            if (index >= 0) {
                current.toMutableList().also { it[index] = notification }
            } else {
                // Cap at 100 most recent notifications to avoid performance issues
                (listOf(notification) + current).take(100)
            }
        }
    }

    fun remove(uid: Int) {
        // Don't remove from repository list (keep accumulating like DMD2)
        // But DO cancel the Android system notification to stop vibration/sounds
        // Always cancel regardless of setting - if notification exists, stop it
        android.util.Log.d("NotificationRepository", "remove() called for uid=$uid")
        floatingBannerManager.dismissIfMatches(uid)
        notificationHelper.cancelNotification(uid)
    }

    fun updateAttributes(
        uid: Int,
        appIdentifier: String,
        title: String,
        subtitle: String,
        message: String,
        date: String
    ) {
        // Strip null terminator only for SMS to avoid affecting other apps
        val cleanAppId = if (appIdentifier.trimEnd('\u0000') == "com.apple.MobileSMS") {
            "com.apple.MobileSMS"
        } else {
            appIdentifier
        }

        // Log SMS notifications specifically for debugging
        if (cleanAppId == "com.apple.MobileSMS") {
            logDebugEvent("📱 SMS: title='$title', subtitle='$subtitle', message='${message.take(100)}'")
        }

        var updatedNotification: IPhoneNotification? = null
        _notifications.update { current ->
            current.map { n ->
                if (n.uid == uid) {
                    val updated = n.copy(
                        appIdentifier = cleanAppId,
                        title = title,
                        subtitle = subtitle,
                        message = message,
                        date = date
                    )
                    updatedNotification = updated
                    updated
                } else n
            }
        }

        val updated = updatedNotification ?: return

        // Record call history now that caller name and phone number are populated
        when (updated.categoryId.name) {
            "IncomingCall" -> addCallToHistory(updated, CallType.INCOMING)
            "MissedCall" -> addCallToHistory(updated, CallType.MISSED)
        }

        // Skip Android notification popup if app is filtered or this is an old pre-existing
        // lock-screen notification replayed on Bluetooth reconnect (except active incoming calls).
        val isFiltered = cleanAppId in filteredApps
        val isPreExistingNonCall = updated.eventFlags.isPreExisting &&
            updated.categoryId.name != "IncomingCall"
        val hasContent = if (cleanAppId == "com.apple.MobileSMS") {
            message.isNotBlank() || title.isNotBlank() || subtitle.isNotBlank()
        } else {
            title.isNotBlank() || message.isNotBlank()
        }

        val resolvedName = AppNameFormatter.format(cleanAppId, this)
        val cachedIcon = appIconCache.getCachedIcon(cleanAppId)
        val initialIcon = cachedIcon ?: appIconCache.getFallbackIcon(cleanAppId, resolvedName)
        val isModifiedUpdate = updated.eventId == AncsEventId.NotificationModified
        val useFloatingBanner = floatingBannerEnabled &&
            floatingBannerManager.canDrawOverlays() &&
            updated.categoryId.name != "IncomingCall"

        if (hasContent && !isFiltered && !isPreExistingNonCall) {
            if (useFloatingBanner) {
                showFloatingBannerFor(
                    updated,
                    resolvedName,
                    initialIcon,
                    silent = updated.eventFlags.isSilent || isModifiedUpdate,
                    onlyUpdateIfVisible = isModifiedUpdate
                )
            }
            if (showAndroidNotifications) {
                notificationHelper.showNotification(
                    updated,
                    resolvedAppName = resolvedName,
                    appIcon = initialIcon,
                    silentUpdate = isModifiedUpdate,
                    shadeOnlySilent = useFloatingBanner,
                    showBody = showBody
                )
            }
        }

        // If this app's original iOS icon isn't cached yet, fetch it from Apple's App Store API
        // and silently refresh the active banner & notification once downloaded.
        if (cachedIcon == null && cleanAppId.isNotBlank()) {
            appIconCache.fetchIconIfNeeded(cleanAppId) { downloadedIcon ->
                if (hasContent && cleanAppId !in filteredApps && !isPreExistingNonCall) {
                    val latestName = AppNameFormatter.format(cleanAppId, this)
                    val bannerActive = floatingBannerEnabled &&
                        floatingBannerManager.canDrawOverlays() &&
                        updated.categoryId.name != "IncomingCall"
                    if (bannerActive) {
                        showFloatingBannerFor(
                            updated,
                            latestName,
                            downloadedIcon,
                            silent = true,
                            onlyUpdateIfVisible = true
                        )
                    }
                    if (showAndroidNotifications) {
                        notificationHelper.showNotification(
                            updated,
                            resolvedAppName = latestName,
                            appIcon = downloadedIcon,
                            silentUpdate = true,
                            shadeOnlySilent = bannerActive,
                            showBody = showBody
                        )
                    }
                }
            }
        }
    }

    fun showTestFloatingBanner() {
        val sampleAppId = "com.tencent.xin"
        val sampleName = AppNameFormatter.format(sampleAppId, this)
        val icon = appIconCache.getCachedIcon(sampleAppId)
            ?: appIconCache.getFallbackIcon(sampleAppId, sampleName)
        floatingBannerManager.show(
            uid = -999,
            appName = sampleName,
            title = "测试联系人",
            message = "原版 iOS 图标悬浮横幅已启用，上滑或左右滑可关闭",
            icon = icon,
            silent = false
        )
    }

    private fun showFloatingBannerFor(
        notification: IPhoneNotification,
        appName: String,
        icon: Bitmap,
        silent: Boolean,
        onlyUpdateIfVisible: Boolean = false
    ) {
        val bannerTitle = when {
            notification.title.isNotBlank() -> notification.title
            notification.subtitle.isNotBlank() -> notification.subtitle
            else -> appName
        }
        val bannerMessage = if (!showBody) {
            "收到一条新通知"
        } else {
            when {
                notification.subtitle.isNotBlank() && notification.message.isNotBlank() &&
                    notification.subtitle != bannerTitle -> "${notification.subtitle} · ${notification.message}"
                notification.message.isNotBlank() -> notification.message
                notification.subtitle.isNotBlank() && notification.subtitle != bannerTitle -> notification.subtitle
                else -> ""
            }
        }
        floatingBannerManager.show(
            uid = notification.uid,
            appName = appName,
            title = bannerTitle,
            message = bannerMessage,
            icon = icon,
            silent = silent,
            onlyUpdateIfVisible = onlyUpdateIfVisible
        )
    }

    fun clear() {
        _notifications.update { emptyList() }
        floatingBannerManager.dismissAll()
        // Cancel all Android notifications when clearing
        if (showAndroidNotifications) {
            notificationHelper.cancelAllNotifications()
        }
    }

    fun logDebugEvent(event: String) {
        _debugEvents.update { current ->
            (listOf(event) + current).take(200)
        }
    }

    fun logVerboseDebugEvent(event: String) {
        if (verboseDebugLogging) {
            logDebugEvent(event)
        }
    }

    fun isVerboseDebugLoggingEnabled(): Boolean = verboseDebugLogging

    fun clearDebugEvents() {
        _debugEvents.update { emptyList() }
    }

    fun updateAppDisplayName(appIdentifier: String, displayName: String) {
        if (displayName.isBlank()) return
        _appDisplayNames.update { current ->
            current + (appIdentifier to displayName)
        }
        notificationHelper.updateChannelName(appIdentifier, displayName)
        if (showAndroidNotifications && appIdentifier !in filteredApps) {
            // Silently refresh the latest live notification for this app so its title/channel updates
            // immediately once iOS returns the real display name via GetAppAttributes.
            _notifications.value
                .firstOrNull {
                    it.appIdentifier == appIdentifier &&
                        !it.eventFlags.isPreExisting &&
                        (it.title.isNotBlank() || it.message.isNotBlank())
                }
                ?.let { latest ->
                    val icon = appIconCache.getCachedIcon(appIdentifier)
                        ?: appIconCache.getFallbackIcon(appIdentifier, displayName)
                    val bannerActive = floatingBannerEnabled &&
                        floatingBannerManager.canDrawOverlays() &&
                        latest.categoryId.name != "IncomingCall"
                    if (bannerActive) {
                        showFloatingBannerFor(
                            latest,
                            displayName,
                            icon,
                            silent = true,
                            onlyUpdateIfVisible = true
                        )
                    }
                    notificationHelper.showNotification(
                        latest,
                        resolvedAppName = displayName,
                        appIcon = icon,
                        silentUpdate = true,
                        shadeOnlySilent = bannerActive,
                        showBody = showBody
                    )
                }
        }
        scope.launch {
            appSettings.setAppDisplayName(appIdentifier, displayName)
        }
    }

    fun getAppDisplayName(appIdentifier: String): String {
        return _appDisplayNames.value[appIdentifier] ?: appIdentifier
    }

    // Call history methods
    private fun addCallToHistory(notification: IPhoneNotification, type: CallType) {
        val callerName = when {
            notification.title.isNotBlank() -> notification.title
            notification.subtitle.isNotBlank() -> notification.subtitle
            else -> "Unknown Caller"
        }

        val phoneNumber = when {
            notification.message.isNotBlank() -> notification.message
            notification.subtitle.isNotBlank() && notification.subtitle != callerName -> notification.subtitle
            else -> ""
        }

        val entry = CallHistoryEntry(
            callerName = callerName,
            phoneNumber = phoneNumber,
            callType = type,
            timestamp = notification.receivedAt
        )

        _callHistory.update { state ->
            val updatedEntries = (listOf(entry) + state.entries).take(100) // Keep last 100 calls
            val missedCount = if (type == CallType.MISSED) state.missedCallCount + 1 else state.missedCallCount
            CallHistoryState(
                entries = updatedEntries,
                missedCallCount = missedCount
            )
        }
    }

    fun markCallAsAnswered(notificationUid: Int) {
        // When a call is answered through the notification action
        val notification = _notifications.value.find { it.uid == notificationUid }
        if (notification?.categoryId?.name == "IncomingCall") {
            _callHistory.update { state ->
                val updatedEntries = state.entries.toMutableList()
                // Find the most recent incoming call and mark it as answered
                val index = updatedEntries.indexOfFirst {
                    it.callType == CallType.INCOMING && !it.wasAnswered
                }
                if (index >= 0) {
                    updatedEntries[index] = updatedEntries[index].copy(wasAnswered = true)
                }
                state.copy(entries = updatedEntries)
            }
        }
    }

    fun markCallAsDeclined(notificationUid: Int) {
        // When a call is declined through the notification action
        val notification = _notifications.value.find { it.uid == notificationUid }
        if (notification?.categoryId?.name == "IncomingCall") {
            _callHistory.update { state ->
                val updatedEntries = state.entries.toMutableList()
                // Find the most recent incoming call and change it to declined
                val index = updatedEntries.indexOfFirst {
                    it.callType == CallType.INCOMING && !it.wasAnswered
                }
                if (index >= 0) {
                    updatedEntries[index] = updatedEntries[index].copy(callType = CallType.DECLINED)
                }
                state.copy(entries = updatedEntries)
            }
        }
    }

    fun clearCallHistory() {
        _callHistory.update { CallHistoryState() }
    }

    fun clearMissedCallCount() {
        _callHistory.update { it.copy(missedCallCount = 0) }
    }
}
