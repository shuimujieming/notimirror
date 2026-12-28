package com.notimirror.service

import android.app.NotificationChannel
import android.app.NotificationChannelGroup
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import androidx.core.graphics.drawable.IconCompat
import com.notimirror.MainActivity
import com.notimirror.R
import com.notimirror.data.IPhoneNotification
import com.notimirror.utils.AppJumpMapper
import com.notimirror.utils.AppNameFormatter

class NotificationHelper(private val context: Context) {

    companion object {
        const val CHANNEL_GROUP_ID = "iphone_apps"
        const val CHANNEL_GROUP_NAME = "iPhone 应用通知"
        const val CHANNEL_IPHONE_NOTIFICATIONS = "iphone_notifications"
        const val CHANNEL_IPHONE_SHADE_SILENT = "iphone_notifications_shade"
        private const val LEGACY_CHANNEL_PREFIX = "iphone_"
        const val NOTIFICATION_BASE_ID = 10000

        // Call notification specific
        const val CHANNEL_INCOMING_CALL = "iphone_incoming_call"
        const val ACTION_ANSWER_CALL = "com.notimirror.ACTION_ANSWER_CALL"
        const val ACTION_DECLINE_CALL = "com.notimirror.ACTION_DECLINE_CALL"
        const val EXTRA_NOTIFICATION_UID = "notification_uid"

        // Android Auto messaging actions
        const val ACTION_REPLY = "com.notimirror.ACTION_REPLY"
        const val ACTION_MARK_AS_READ = "com.notimirror.ACTION_MARK_AS_READ"
        const val KEY_TEXT_REPLY = "key_text_reply"

        // One-tap OTP copy action
        const val ACTION_COPY_OTP = "com.notimirror.ACTION_COPY_OTP"
        const val EXTRA_OTP_CODE = "otp_code"

        // Sync shade swipe-dismiss back to iPhone
        const val ACTION_DISMISS_REMOTE = "com.notimirror.ACTION_DISMISS_REMOTE"
    }

    private val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    init {
        createChannelGroup()
        createUnifiedNotificationsChannel()
        createShadeSilentChannel()
        createIncomingCallChannel()
        cleanupLegacyPerAppChannels()
    }

    private fun createChannelGroup() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val group = NotificationChannelGroup(CHANNEL_GROUP_ID, CHANNEL_GROUP_NAME)
            notificationManager.createNotificationChannelGroup(group)
        }
    }

    /**
     * Single unified channel for all mirrored iPhone app notifications.
     * On HyperOS / MIUI, floating notifications (悬浮通知) must be enabled per channel,
     * so sharing one channel lets the user enable floating banners once for all iPhone apps.
     */
    private fun createUnifiedNotificationsChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_IPHONE_NOTIFICATIONS,
                "iPhone 通知",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "同步来自 iPhone 的所有应用通知"
                group = CHANNEL_GROUP_ID
                enableVibration(true)
                setShowBadge(true)
                lockscreenVisibility = android.app.Notification.VISIBILITY_PRIVATE
            }
            notificationManager.createNotificationChannel(channel)
        }
    }

    /**
     * Quiet shade-only channel used when the custom floating banner is active, so messages stay
     * in the pull-down notification shade without double-popping HyperOS's own NotiMirror banner.
     */
    private fun createShadeSilentChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_IPHONE_SHADE_SILENT,
                "iPhone 通知栏记录（静音）",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "启用顶部悬浮横幅时，在通知栏静音保留历史消息"
                group = CHANNEL_GROUP_ID
                enableVibration(false)
                setSound(null, null)
                setShowBadge(true)
                lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
            }
            notificationManager.createNotificationChannel(channel)
        }
    }

    private fun cleanupLegacyPerAppChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            notificationManager.notificationChannels
                .filter { ch ->
                    ch.id.startsWith(LEGACY_CHANNEL_PREFIX) &&
                        ch.id != CHANNEL_IPHONE_NOTIFICATIONS &&
                        ch.id != CHANNEL_IPHONE_SHADE_SILENT &&
                        ch.id != CHANNEL_INCOMING_CALL
                }
                .forEach { ch ->
                    notificationManager.deleteNotificationChannel(ch.id)
                }
        }
    }

    private fun createIncomingCallChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_INCOMING_CALL,
                "iPhone 来电提醒",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "来自 iPhone 的来电通知"
                group = CHANNEL_GROUP_ID
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 1000, 500, 1000, 500, 1000) // Ring pattern
                setShowBadge(true)
                lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
                setBypassDnd(true) // Allow through Do Not Disturb for calls
            }
            notificationManager.createNotificationChannel(channel)
        }
    }

    fun updateChannelName(@Suppress("UNUSED_PARAMETER") appIdentifier: String, @Suppress("UNUSED_PARAMETER") appDisplayName: String) {
        // Unified single channel (CHANNEL_IPHONE_NOTIFICATIONS) is used for all iPhone apps.
    }

    private fun getNotificationsChannelId(): String {
        createUnifiedNotificationsChannel()
        return CHANNEL_IPHONE_NOTIFICATIONS
    }

    fun showNotification(
        notification: IPhoneNotification,
        resolvedAppName: String? = null,
        appIcon: Bitmap? = null,
        silentUpdate: Boolean = false,
        shadeOnlySilent: Boolean = false,
        showBody: Boolean = true,
        otpCode: String? = null,
        openTargetAppOnTap: Boolean = true,
        syncDismissToIPhone: Boolean = true
    ) {
        // Check if we have permission to post notifications
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) {
            return
        }

        // Check if this is an incoming or missed call
        when (notification.categoryId.name) {
            "IncomingCall" -> {
                showIncomingCallNotification(notification)
                return
            }
            "MissedCall" -> {
                showMissedCallNotification(
                    notification,
                    appIcon = appIcon,
                    shadeOnlySilent = shadeOnlySilent,
                    syncDismissToIPhone = syncDismissToIPhone
                )
                return
            }
        }

        val targetIntent = if (openTargetAppOnTap) {
            AppJumpMapper.resolveLaunchIntent(context, notification.appIdentifier)
        } else null
        val intent = targetIntent ?: Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }

        val pendingIntent = PendingIntent.getActivity(
            context,
            notification.uid,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val appName = resolvedAppName?.takeIf { it.isNotBlank() }
            ?: AppNameFormatter.format(notification.appIdentifier)

        // Use quiet shade channel when floating overlay banner already popped on screen,
        // avoiding double banners on HyperOS.
        val channelId = if (shadeOnlySilent) {
            createShadeSilentChannel()
            CHANNEL_IPHONE_SHADE_SILENT
        } else {
            getNotificationsChannelId()
        }

        // Build the notification title
        // For SMS, title is usually the sender's name
        val title = when {
            notification.title.isNotBlank() -> notification.title
            notification.subtitle.isNotBlank() && notification.appIdentifier == "com.apple.MobileSMS" -> notification.subtitle
            notification.appIdentifier.isNotBlank() -> appName
            else -> "iPhone 通知"
        }

        // Build the notification text (respect showBody privacy toggle)
        val text = if (!showBody) {
            "收到来自 iPhone 的新通知"
        } else {
            when {
                notification.message.isNotBlank() -> notification.message
                notification.subtitle.isNotBlank() && notification.appIdentifier != "com.apple.MobileSMS" -> notification.subtitle
                notification.title.isNotBlank() && notification.appIdentifier == "com.apple.MobileSMS" -> notification.title
                else -> "收到来自 iPhone 的新通知"
            }
        }

        // Select appropriate icon based on category
        val icon = when (notification.categoryId.name) {
            "IncomingCall" -> R.drawable.ic_call
            "MissedCall" -> R.drawable.ic_call_missed
            "Email" -> R.drawable.ic_email
            else -> R.drawable.ic_notification
        }

        // Determine if this is a messaging notification for Android Auto
        val isMessagingApp = notification.appIdentifier in listOf(
            "com.apple.MobileSMS",
            "com.tencent.xin",
            "com.tencent.mqq",
            "com.tencent.tim",
            "com.tencent.ww",
            "com.alibaba.DingTalk",
            "com.bytedance.ee.lark",
            "com.ss.android.lark",
            "net.whatsapp.WhatsApp",
            "com.facebook.Messenger",
            "ph.telegra.Telegraph",
            "com.viber.Viber",
            "com.discord.Discord",
            "com.slack.Slack",
            "com.burbn.instagram",
            "com.toyopagroup.picaboo",
            "com.atebits.Tweetie2",
            "com.linkedin.LinkedIn"
        ) || notification.categoryId.name == "Social"

        val builder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(icon)
            .setContentTitle(
                if (appName.isNotBlank() && appName != "Unknown" && title != appName) {
                    "$appName · $title"
                } else {
                    title
                }
            )
            .setContentText(text)
            .apply {
                if (appIcon != null) {
                    setLargeIcon(appIcon)
                }
            }
            .setPriority(
                if (shadeOnlySilent) NotificationCompat.PRIORITY_LOW
                else if (isMessagingApp || notification.eventFlags.isImportant)
                    NotificationCompat.PRIORITY_HIGH
                else
                    NotificationCompat.PRIORITY_DEFAULT
            )
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setWhen(System.currentTimeMillis())
            .setShowWhen(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC) // Show full title/text directly without hiding behind collapsed summary
            .setColor(0xFF0A84FF.toInt())
            .setCategory(
                if (isMessagingApp) NotificationCompat.CATEGORY_MESSAGE
                else when (notification.categoryId.name) {
                    "IncomingCall", "MissedCall" -> NotificationCompat.CATEGORY_CALL
                    "Email" -> NotificationCompat.CATEGORY_EMAIL
                    "Schedule" -> NotificationCompat.CATEGORY_EVENT
                    else -> NotificationCompat.CATEGORY_STATUS
                }
            )

        // Add original iPhone app name / subtitle as subtext
        val subText = when {
            notification.subtitle.isNotBlank() && notification.message.isNotBlank() -> notification.subtitle
            appName.isNotBlank() && appName != "Unknown" -> appName
            else -> null
        }
        if (subText != null) {
            builder.setSubText(subText)
        }

        // Use BigTextStyle for clean display of title, full message, and LargeIcon (original iOS app icon)
        // directly in the collapsed/shade view without HyperOS collapsing MessagingStyle avatars.
        if (text.length > 30) {
            builder.setStyle(NotificationCompat.BigTextStyle().bigText(text))
        }

        // Mark as silent if flagged, refreshing, or when custom floating banner already alerted
        if (notification.eventFlags.isSilent || silentUpdate || shadeOnlySilent) {
            builder.setSilent(true)
        }
        if (silentUpdate) {
            builder.setOnlyAlertOnce(true)
        }

        // When user swipes away this notification from Android shade, sync-dismiss it on iPhone too
        if (syncDismissToIPhone && notification.isLiveSession && notification.eventFlags.hasNegativeAction) {
            val dismissIntent = Intent(context, DismissRemoteReceiver::class.java).apply {
                action = ACTION_DISMISS_REMOTE
                putExtra(EXTRA_NOTIFICATION_UID, notification.uid)
            }
            val dismissPendingIntent = PendingIntent.getBroadcast(
                context,
                notification.uid * 5 + 2,
                dismissIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.setDeleteIntent(dismissPendingIntent)
        }

        // Add one-tap OTP copy button directly in the notification shade
        if (!otpCode.isNullOrBlank()) {
            val copyIntent = Intent(context, OtpCopyReceiver::class.java).apply {
                action = ACTION_COPY_OTP
                putExtra(EXTRA_OTP_CODE, otpCode)
                putExtra(EXTRA_NOTIFICATION_UID, notification.uid)
            }
            val copyPendingIntent = PendingIntent.getBroadcast(
                context,
                notification.uid * 5 + 1,
                copyIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(
                R.drawable.ic_notification,
                "复制验证码 $otpCode",
                copyPendingIntent
            )
        }

        with(NotificationManagerCompat.from(context)) {
            notify(NOTIFICATION_BASE_ID + notification.uid, builder.build())
        }
    }

    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val stopVibrationRunnable = Runnable { stopCallVibration() }

    private fun showIncomingCallNotification(notification: IPhoneNotification) {
        // Vibrate safely for incoming call, with a 35s auto-stop guard so it can never get stuck
        val vibrator = context.getSystemService(Vibrator::class.java)
        if (vibrator != null && vibrator.hasVibrator()) {
            val pattern = longArrayOf(0, 1000, 500, 1000, 500, 1000) // Ring pattern
            vibrator.vibrate(VibrationEffect.createWaveform(pattern, 0)) // Repeat
            mainHandler.removeCallbacks(stopVibrationRunnable)
            mainHandler.postDelayed(stopVibrationRunnable, 35_000L)
        }

        // Create intents for answer and decline actions
        val answerIntent = Intent(context, CallActionReceiver::class.java).apply {
            action = ACTION_ANSWER_CALL
            putExtra(EXTRA_NOTIFICATION_UID, notification.uid)
        }
        val answerPendingIntent = PendingIntent.getBroadcast(
            context,
            notification.uid * 2,
            answerIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val declineIntent = Intent(context, CallActionReceiver::class.java).apply {
            action = ACTION_DECLINE_CALL
            putExtra(EXTRA_NOTIFICATION_UID, notification.uid)
        }
        val declinePendingIntent = PendingIntent.getBroadcast(
            context,
            notification.uid * 2 + 1,
            declineIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // Open app when notification is tapped
        val contentIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            context,
            notification.uid,
            contentIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // Extract caller info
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

        // Build the notification with call-specific styling
        val builder = NotificationCompat.Builder(context, CHANNEL_INCOMING_CALL)
            .setSmallIcon(R.drawable.ic_call)
            .setContentTitle("iPhone 来电")
            .setContentText(callerName)
            .setSubText(phoneNumber)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setFullScreenIntent(contentPendingIntent, true) // Full screen intent for calls
            .setOngoing(true) // Cannot be dismissed by swipe
            .setAutoCancel(false)
            .setContentIntent(contentPendingIntent)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setWhen(System.currentTimeMillis())
            .setShowWhen(true)
            .setColor(context.getColor(android.R.color.holo_green_dark))

        // Add answer and decline actions
        if (notification.eventFlags.hasPositiveAction) {
            builder.addAction(
                R.drawable.ic_call,
                "接听",
                answerPendingIntent
            )
        }

        if (notification.eventFlags.hasNegativeAction) {
            builder.addAction(
                R.drawable.ic_call_missed,
                "挂断",
                declinePendingIntent
            )
        }

        // Display caller name and phone number clearly (avoid empty MessagingStyle hiding text on Android 14+)
        val callBody = if (phoneNumber.isNotBlank() && phoneNumber != callerName) {
            "$callerName\n$phoneNumber"
        } else {
            callerName
        }
        builder.setStyle(NotificationCompat.BigTextStyle().bigText(callBody))

        // Add Car Extender for Android Auto
        val carExtender = NotificationCompat.CarExtender()
            .setColor(context.getColor(android.R.color.holo_green_dark))

        builder.extend(carExtender)

        // Show the notification
        with(NotificationManagerCompat.from(context)) {
            notify(NOTIFICATION_BASE_ID + notification.uid, builder.build())
        }

        // Store the notification UID for later vibration cancellation
        activeCallNotificationUid = notification.uid
        android.util.Log.d("NotificationHelper", "Incoming call notification shown, stored activeCallUid=${notification.uid}")
    }

    private var activeCallNotificationUid: Int? = null

    private fun showMissedCallNotification(
        notification: IPhoneNotification,
        appIcon: Bitmap? = null,
        shadeOnlySilent: Boolean = false,
        syncDismissToIPhone: Boolean = true
    ) {
        // Extract caller info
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

        // Open app when notification is tapped
        val contentIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            context,
            notification.uid,
            contentIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val channelId = if (shadeOnlySilent) {
            createShadeSilentChannel()
            CHANNEL_IPHONE_SHADE_SILENT
        } else {
            getNotificationsChannelId()
        }

        val builder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_call_missed)
            .setContentTitle("iPhone 未接来电")
            .setContentText(callerName)
            .setSubText(phoneNumber)
            .apply {
                if (appIcon != null) {
                    setLargeIcon(appIcon)
                }
                if (shadeOnlySilent) {
                    setSilent(true)
                }
            }
            .setPriority(if (shadeOnlySilent) NotificationCompat.PRIORITY_LOW else NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setContentIntent(contentPendingIntent)
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setWhen(System.currentTimeMillis())
            .setShowWhen(true)
            .setColor(context.getColor(android.R.color.holo_red_dark))

        // Add call back action if available
        if (notification.eventFlags.hasPositiveAction) {
            val callBackIntent = Intent(context, CallActionReceiver::class.java).apply {
                action = ACTION_ANSWER_CALL
                putExtra(EXTRA_NOTIFICATION_UID, notification.uid)
            }
            val callBackPendingIntent = PendingIntent.getBroadcast(
                context,
                notification.uid * 2,
                callBackIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            builder.addAction(
                R.drawable.ic_call,
                "回拨",
                callBackPendingIntent
            )
        }

        if (syncDismissToIPhone && notification.isLiveSession && notification.eventFlags.hasNegativeAction) {
            val dismissIntent = Intent(context, DismissRemoteReceiver::class.java).apply {
                action = ACTION_DISMISS_REMOTE
                putExtra(EXTRA_NOTIFICATION_UID, notification.uid)
            }
            val dismissPendingIntent = PendingIntent.getBroadcast(
                context,
                notification.uid * 5 + 2,
                dismissIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.setDeleteIntent(dismissPendingIntent)
        }

        // Show the notification
        with(NotificationManagerCompat.from(context)) {
            notify(NOTIFICATION_BASE_ID + notification.uid, builder.build())
        }
    }

    fun stopCallVibration() {
        mainHandler.removeCallbacks(stopVibrationRunnable)
        context.getSystemService(Vibrator::class.java)?.cancel()
        activeCallNotificationUid = null
    }

    fun cancelNotification(uid: Int) {
        android.util.Log.d("NotificationHelper", "cancelNotification uid=$uid, activeCallUid=$activeCallNotificationUid")

        // Stop vibration if this was a call notification
        if (uid == activeCallNotificationUid) {
            android.util.Log.d("NotificationHelper", "Canceling vibration for call uid=$uid")
            stopCallVibration()
        }

        with(NotificationManagerCompat.from(context)) {
            cancel(NOTIFICATION_BASE_ID + uid)
        }
    }

    fun cancelAllNotifications() {
        // Stop any active call vibration
        if (activeCallNotificationUid != null) {
            stopCallVibration()
        }

        with(NotificationManagerCompat.from(context)) {
            cancelAll()
        }
    }

    // Android Auto required actions
    private fun createReplyAction(notificationUid: Int): NotificationCompat.Action {
        // Create RemoteInput for voice reply from Android Auto
        val remoteInput = RemoteInput.Builder(KEY_TEXT_REPLY)
            .setLabel("Reply")
            .build()

        // Create PendingIntent for reply
        val replyIntent = Intent(context, MessagingActionReceiver::class.java).apply {
            action = ACTION_REPLY
            putExtra(EXTRA_NOTIFICATION_UID, notificationUid)
        }

        val replyPendingIntent = PendingIntent.getBroadcast(
            context,
            notificationUid * 3,  // Unique request code
            replyIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        )

        // Create and return the reply action with semantic action for Android Auto
        return NotificationCompat.Action.Builder(
            R.drawable.ic_send,
            "Reply",
            replyPendingIntent
        )
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
            .setShowsUserInterface(false)  // Critical for Android Auto
            .addRemoteInput(remoteInput)
            .build()
    }

    private fun createMarkAsReadAction(notificationUid: Int): NotificationCompat.Action {
        // Create PendingIntent for mark as read
        val markAsReadIntent = Intent(context, MessagingActionReceiver::class.java).apply {
            action = ACTION_MARK_AS_READ
            putExtra(EXTRA_NOTIFICATION_UID, notificationUid)
        }

        val markAsReadPendingIntent = PendingIntent.getBroadcast(
            context,
            notificationUid * 4,  // Unique request code
            markAsReadIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // Create and return the mark as read action with semantic action for Android Auto
        return NotificationCompat.Action.Builder(
            R.drawable.ic_mark_read,
            "Mark as read",
            markAsReadPendingIntent
        )
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ)
            .setShowsUserInterface(false)  // Critical for Android Auto
            .build()
    }
}

// Broadcast receiver to handle call actions
class CallActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val notificationUid = intent.getIntExtra(NotificationHelper.EXTRA_NOTIFICATION_UID, -1)
        if (notificationUid == -1) return

        // Stop vibration safely and clear active call alert state
        val app = context.applicationContext as? com.notimirror.NotiMirrorApp
        val connectionManager = app?.container?.connectionManager
        val repository = app?.container?.repository
        repository?.stopActiveCallAlert()
        context.getSystemService(Vibrator::class.java)?.cancel()

        when (intent.action) {
            NotificationHelper.ACTION_ANSWER_CALL -> {
                // Send PERFORM_NOTIFICATION_ACTION command to iPhone to answer
                connectionManager?.performNotificationAction(notificationUid, isPositive = true)
                repository?.markCallAsAnswered(notificationUid)
                NotificationManagerCompat.from(context).cancel(10000 + notificationUid)
            }
            NotificationHelper.ACTION_DECLINE_CALL -> {
                // Send PERFORM_NOTIFICATION_ACTION command to iPhone to decline
                connectionManager?.performNotificationAction(notificationUid, isPositive = false)
                repository?.markCallAsDeclined(notificationUid)
                NotificationManagerCompat.from(context).cancel(10000 + notificationUid)
            }
        }
    }
}

// Broadcast receiver to handle messaging actions for Android Auto
class MessagingActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val notificationUid = intent.getIntExtra(NotificationHelper.EXTRA_NOTIFICATION_UID, -1)
        if (notificationUid == -1) return

        val app = context.applicationContext as? com.notimirror.NotiMirrorApp
        val repository = app?.container?.repository

        when (intent.action) {
            NotificationHelper.ACTION_REPLY -> {
                // Extract the reply text from RemoteInput (from Android Auto voice input)
                val remoteInput = RemoteInput.getResultsFromIntent(intent)
                val replyText = remoteInput?.getCharSequence(NotificationHelper.KEY_TEXT_REPLY)?.toString()

                if (!replyText.isNullOrEmpty()) {
                    // Log the reply attempt - we can't actually send it to iPhone via ANCS
                    android.util.Log.d("MessagingActionReceiver", "Reply from Android Auto: $replyText")
                    repository?.logDebugEvent("🚗 Android Auto reply: $replyText (Note: Cannot send to iPhone via ANCS)")

                    // Cancel the notification after "reply" (simulated)
                    NotificationManagerCompat.from(context).cancel(NotificationHelper.NOTIFICATION_BASE_ID + notificationUid)
                }
            }
            NotificationHelper.ACTION_MARK_AS_READ -> {
                // Mark as read - we can't sync this to iPhone, but we can dismiss the notification
                android.util.Log.d("MessagingActionReceiver", "Marked as read from Android Auto")
                repository?.logDebugEvent("🚗 Android Auto marked as read uid=$notificationUid")

                // Cancel the notification
                NotificationManagerCompat.from(context).cancel(NotificationHelper.NOTIFICATION_BASE_ID + notificationUid)
            }
        }
    }
}

class OtpCopyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != NotificationHelper.ACTION_COPY_OTP) return
        val otpCode = intent.getStringExtra(NotificationHelper.EXTRA_OTP_CODE) ?: return
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("验证码", otpCode))
        Toast.makeText(context, "已复制验证码：$otpCode", Toast.LENGTH_SHORT).show()
    }
}

class DismissRemoteReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != NotificationHelper.ACTION_DISMISS_REMOTE) return
        val uid = intent.getIntExtra(NotificationHelper.EXTRA_NOTIFICATION_UID, -1)
        if (uid < 0) return
        val app = context.applicationContext as? com.notimirror.NotiMirrorApp
        app?.container?.repository?.dismissOnIPhone(uid)
    }
}
