package com.notimirror.data

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import com.notimirror.service.BannerPayload
import com.notimirror.service.FloatingBannerManager
import com.notimirror.service.NotificationHelper
import com.notimirror.utils.AppIconCache
import com.notimirror.utils.AppNameFormatter
import com.notimirror.utils.LinkExtractor
import com.notimirror.utils.OtpExtractor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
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
    private val historyStore = NotificationHistoryStore(context)
    val floatingBannerManager = FloatingBannerManager(context)
    val appIconCache = AppIconCache(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var historySaveJob: Job? = null

    /** Wired by AppContainer to send ANCS PerformNotificationAction(NEGATIVE) back to iPhone. */
    var onDismissOnIPhone: ((Int) -> Unit)? = null

    @Volatile
    private var showAndroidNotifications = true
    @Volatile
    private var showBody = true
    @Volatile
    private var floatingBannerEnabled = true
    @Volatile
    private var bannerStyleMode = "video_game_capsule"
    @Volatile
    private var bannerPosition = "top_center"
    @Volatile
    private var bannerPaused = false
    @Volatile
    private var bannerDurationSec = 5
    @Volatile
    private var bannerSoundEnabled = true
    @Volatile
    private var syncDismissToIPhone = true
    @Volatile
    private var autoCopyOtp = true
    @Volatile
    private var openTargetAppOnTap = true
    @Volatile
    private var verboseDebugLogging = false
    @Volatile
    private var filteredApps: Set<String> = emptySet()
    @Volatile
    private var blockedKeywords: Set<String> = emptySet()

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
        // Load persisted notification history on startup so reboot/kill never loses past messages
        ioScope.launch {
            val saved = historyStore.load()
            if (saved.isNotEmpty()) {
                _notifications.update { current ->
                    val existingKeys = current.map { dedupKey(it) }.toSet()
                    val filteredSaved = saved.filter { dedupKey(it) !in existingKeys }
                    (current + filteredSaved).take(100)
                }
                saved.map { it.appIdentifier }.distinct().forEach { appIconCache.fetchIconIfNeeded(it) }
            }
        }

        // Sync explicit banner swipe-to-dismiss back to iPhone when enabled
        floatingBannerManager.onUserSwipedDismiss = { swipedUids ->
            if (syncDismissToIPhone) {
                swipedUids.forEach { uid ->
                    if (uid >= 0) dismissOnIPhone(uid)
                }
            }
        }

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

        appSettings.bannerStyleMode.onEach { mode ->
            bannerStyleMode = mode
        }.launchIn(scope)

        appSettings.bannerPosition.onEach { pos ->
            bannerPosition = pos
        }.launchIn(scope)

        appSettings.bannerPaused.onEach { paused ->
            bannerPaused = paused
            if (paused) {
                floatingBannerManager.dismissAll()
            }
        }.launchIn(scope)

        appSettings.bannerDurationSec.onEach { sec ->
            bannerDurationSec = sec
        }.launchIn(scope)

        appSettings.bannerSoundEnabled.onEach { enabled ->
            bannerSoundEnabled = enabled
        }.launchIn(scope)

        appSettings.syncDismissToIPhone.onEach { enabled ->
            syncDismissToIPhone = enabled
        }.launchIn(scope)

        appSettings.autoCopyOtp.onEach { enabled ->
            autoCopyOtp = enabled
        }.launchIn(scope)

        appSettings.openTargetAppOnTap.onEach { enabled ->
            openTargetAppOnTap = enabled
        }.launchIn(scope)

        appSettings.blockedKeywords.onEach { keywords ->
            blockedKeywords = keywords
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
            val index = current.indexOfFirst { it.isLiveSession && it.uid == notification.uid }
            if (index >= 0) {
                current.toMutableList().also { it[index] = notification.copy(isLiveSession = true) }
            } else {
                // Cap at 100 most recent notifications to avoid performance issues
                (listOf(notification.copy(isLiveSession = true)) + current).take(100)
            }
        }
    }

    fun markSessionDisconnected() {
        _notifications.update { current ->
            current.map { if (it.isLiveSession) it.copy(isLiveSession = false) else it }
        }
    }

    /**
     * Sends ANCS PerformNotificationAction(NEGATIVE) back to iPhone to clear the notification
     * on the iPhone lock screen / notification center, and cancels local tablet notification.
     */
    fun dismissOnIPhone(uid: Int): Boolean {
        val target = _notifications.value.firstOrNull { it.isLiveSession && it.uid == uid } ?: return false
        if (!target.eventFlags.hasNegativeAction) return false

        onDismissOnIPhone?.invoke(uid)
        floatingBannerManager.dismissIfMatches(uid)
        notificationHelper.cancelNotification(uid)
        _notifications.update { current ->
            current.map { n ->
                if (n.isLiveSession && n.uid == uid) n.copy(isLiveSession = false) else n
            }
        }
        logDebugEvent("已同步清除 iPhone 通知 uid=$uid")
        return true
    }

    fun remove(uid: Int) {
        // Don't remove from repository list (keep accumulating history)
        // Mark as no longer live on iPhone and cancel local tablet notification/banner
        android.util.Log.d("NotificationRepository", "remove() called for uid=$uid")
        floatingBannerManager.dismissIfMatches(uid)
        notificationHelper.cancelNotification(uid)
        _notifications.update { current ->
            current.map { n ->
                if (n.isLiveSession && n.uid == uid) n.copy(isLiveSession = false) else n
            }
        }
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
            val mapped = current.map { n ->
                if (n.isLiveSession && n.uid == uid) {
                    val updated = n.copy(
                        appIdentifier = cleanAppId,
                        title = title,
                        subtitle = subtitle,
                        message = message,
                        date = date,
                        isLiveSession = true
                    )
                    updatedNotification = updated
                    updated
                } else n
            }
            val liveItem = updatedNotification
            if (liveItem != null) {
                val liveKey = dedupKey(liveItem)
                // Remove stale persisted offline duplicate when iPhone replays PreExisting on reconnect
                mapped.filter { n ->
                    (n.isLiveSession && n.uid == uid) || n.isLiveSession || dedupKey(n) != liveKey
                }
            } else {
                mapped
            }
        }

        val updated = updatedNotification ?: return
        scheduleHistorySave()

        // Record call history now that caller name and phone number are populated
        when (updated.categoryId.name) {
            "IncomingCall" -> addCallToHistory(updated, CallType.INCOMING)
            "MissedCall" -> addCallToHistory(updated, CallType.MISSED)
        }

        // Skip Android notification popup if app is filtered, matches blocked keyword, or is
        // an old pre-existing lock-screen notification replayed on reconnect (except active calls).
        val isFiltered = cleanAppId in filteredApps
        val isKeywordBlocked = isBlockedByKeyword(updated)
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
        val otpCode = if (showBody) OtpExtractor.extract(title, subtitle, message) else null
        val detectedUrl = if (showBody) LinkExtractor.extractFirstUrl(title, subtitle, message) else null
        val isPausedNormal = bannerPaused && updated.categoryId.name != "IncomingCall"
        val useFloatingBanner = floatingBannerEnabled &&
            !isPausedNormal &&
            floatingBannerManager.canDrawOverlays() &&
            updated.categoryId.name != "IncomingCall"

        if (hasContent && !isFiltered && !isKeywordBlocked && !isPreExistingNonCall) {
            if (useFloatingBanner) {
                showFloatingBannerFor(
                    updated,
                    resolvedName,
                    initialIcon,
                    otpCode = otpCode,
                    url = detectedUrl,
                    silent = updated.eventFlags.isSilent || isModifiedUpdate || !bannerSoundEnabled,
                    onlyUpdateIfVisible = isModifiedUpdate
                )
            } else if (autoCopyOtp && otpCode != null && !isModifiedUpdate) {
                copyTextToClipboard(otpCode)
            }
            if (showAndroidNotifications) {
                notificationHelper.showNotification(
                    updated,
                    resolvedAppName = resolvedName,
                    appIcon = initialIcon,
                    silentUpdate = isModifiedUpdate || isPausedNormal,
                    shadeOnlySilent = useFloatingBanner || isPausedNormal,
                    showBody = showBody,
                    otpCode = otpCode,
                    openTargetAppOnTap = openTargetAppOnTap,
                    syncDismissToIPhone = syncDismissToIPhone
                )
            }
        }

        // If this app's original iOS icon isn't cached yet, fetch it from Apple's App Store API
        // and silently refresh the active banner & notification once downloaded.
        if (cachedIcon == null && cleanAppId.isNotBlank()) {
            appIconCache.fetchIconIfNeeded(cleanAppId) { downloadedIcon ->
                if (hasContent && cleanAppId !in filteredApps && !isBlockedByKeyword(updated) && !isPreExistingNonCall) {
                    val latestName = AppNameFormatter.format(cleanAppId, this)
                    val pausedNow = bannerPaused && updated.categoryId.name != "IncomingCall"
                    val bannerActive = floatingBannerEnabled &&
                        !pausedNow &&
                        floatingBannerManager.canDrawOverlays() &&
                        updated.categoryId.name != "IncomingCall"
                    if (bannerActive) {
                        showFloatingBannerFor(
                            updated,
                            latestName,
                            downloadedIcon,
                            otpCode = otpCode,
                            url = detectedUrl,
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
                            shadeOnlySilent = bannerActive || pausedNow,
                            showBody = showBody,
                            otpCode = otpCode,
                            openTargetAppOnTap = openTargetAppOnTap,
                            syncDismissToIPhone = syncDismissToIPhone
                        )
                    }
                }
            }
        }
    }

    fun isBlockedByKeyword(notification: IPhoneNotification): Boolean {
        val keywords = blockedKeywords
        if (keywords.isEmpty()) return false
        val combined = "${notification.title} ${notification.subtitle} ${notification.message}"
        return keywords.any { kw -> kw.isNotBlank() && combined.contains(kw, ignoreCase = true) }
    }

    fun copyTextToClipboard(text: String): Boolean {
        return runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
            cm.setPrimaryClip(ClipData.newPlainText("NotiMirror", text))
            true
        }.getOrDefault(false)
    }

    fun showTestFloatingBanner() {
        val sampleAppId = "com.tencent.xin"
        val sampleName = AppNameFormatter.format(sampleAppId, this)
        val icon = appIconCache.getCachedIcon(sampleAppId)
            ?: appIconCache.getFallbackIcon(sampleAppId, sampleName)
        floatingBannerManager.show(
            BannerPayload(
                uid = -999,
                appIdentifier = sampleAppId,
                appName = sampleName,
                title = "测试联系人",
                message = "您的登录验证码为 849201，点击右侧按钮可直接复制，点击横幅可跳转平板应用",
                icon = icon,
                otpCode = "849201",
                silent = !bannerSoundEnabled,
                durationMs = bannerDurationSec * 1000L,
                bannerStyleMode = bannerStyleMode,
                bannerPosition = bannerPosition,
                openTargetAppOnTap = openTargetAppOnTap,
                autoCopyOtp = false
            )
        )
    }

    private fun dedupKey(n: IPhoneNotification): String =
        "${n.appIdentifier}|${n.title}|${n.message}|${n.date}"

    private fun scheduleHistorySave() {
        historySaveJob?.cancel()
        historySaveJob = ioScope.launch {
            delay(500)
            historyStore.save(_notifications.value)
        }
    }

    private fun showFloatingBannerFor(
        notification: IPhoneNotification,
        appName: String,
        icon: Bitmap,
        otpCode: String? = null,
        url: String? = null,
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
            BannerPayload(
                uid = notification.uid,
                appIdentifier = notification.appIdentifier,
                appName = appName,
                title = bannerTitle,
                message = bannerMessage,
                icon = icon,
                otpCode = otpCode,
                url = url,
                silent = silent,
                onlyUpdateIfVisible = onlyUpdateIfVisible,
                durationMs = bannerDurationSec * 1000L,
                bannerStyleMode = bannerStyleMode,
                bannerPosition = bannerPosition,
                openTargetAppOnTap = openTargetAppOnTap,
                autoCopyOtp = autoCopyOtp
            )
        )
    }

    fun clear() {
        _notifications.update { emptyList() }
        floatingBannerManager.dismissAll()
        historySaveJob?.cancel()
        ioScope.launch { historyStore.clear() }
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
        if (appIdentifier !in filteredApps) {
            // Silently refresh the latest live notification for this app so its title/channel updates
            // immediately once iOS returns the real display name via GetAppAttributes.
            _notifications.value
                .firstOrNull {
                    it.isLiveSession &&
                        it.appIdentifier == appIdentifier &&
                        !it.eventFlags.isPreExisting &&
                        !isBlockedByKeyword(it) &&
                        (it.title.isNotBlank() || it.message.isNotBlank())
                }
                ?.let { latest ->
                    val icon = appIconCache.getCachedIcon(appIdentifier)
                        ?: appIconCache.getFallbackIcon(appIdentifier, displayName)
                    val pausedNow = bannerPaused && latest.categoryId.name != "IncomingCall"
                    val bannerActive = floatingBannerEnabled &&
                        !pausedNow &&
                        floatingBannerManager.canDrawOverlays() &&
                        latest.categoryId.name != "IncomingCall"
                    val latestOtp = if (showBody) OtpExtractor.extract(latest.title, latest.subtitle, latest.message) else null
                    val latestUrl = if (showBody) LinkExtractor.extractFirstUrl(latest.title, latest.subtitle, latest.message) else null
                    if (bannerActive) {
                        showFloatingBannerFor(
                            latest,
                            displayName,
                            icon,
                            otpCode = latestOtp,
                            url = latestUrl,
                            silent = true,
                            onlyUpdateIfVisible = true
                        )
                    }
                    if (showAndroidNotifications) {
                        notificationHelper.showNotification(
                            latest,
                            resolvedAppName = displayName,
                            appIcon = icon,
                            silentUpdate = true,
                            shadeOnlySilent = bannerActive || pausedNow,
                            showBody = showBody,
                            otpCode = latestOtp,
                            openTargetAppOnTap = openTargetAppOnTap,
                            syncDismissToIPhone = syncDismissToIPhone
                        )
                    }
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
            else -> "未知来电"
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
