package com.notimirror.service

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.annotation.SuppressLint
import android.app.AppOpsManager
import android.app.NotificationManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.notimirror.MainActivity
import com.notimirror.utils.AppJumpMapper
import kotlin.math.abs

private const val TAG = "FloatingBannerManager"
private const val DEFAULT_BANNER_DISPLAY_MS = 5_000L
private const val QUEUED_SHORTEN_MS = 2_200L
private const val MAX_QUEUED_BANNERS = 5
private const val MAX_MERGED_LINES = 3

data class BannerPayload(
    val uid: Int,
    val appIdentifier: String,
    val appName: String,
    val title: String,
    val message: String,
    val icon: Bitmap?,
    val otpCode: String? = null,
    val url: String? = null,
    val silent: Boolean = false,
    val onlyUpdateIfVisible: Boolean = false,
    val durationMs: Long = DEFAULT_BANNER_DISPLAY_MS,
    val bannerStyleMode: String = "video_game_capsule",
    val bannerPosition: String = "top_center",
    val openTargetAppOnTap: Boolean = true,
    val autoCopyOtp: Boolean = true,
    val mergedUids: Set<Int> = setOf(uid)
)

/**
 * Displays a native-feeling top floating notification banner using SYSTEM_ALERT_WINDOW:
 * - Shows ONLY the original iOS app icon, sender/title, and message body (no NotiMirror icon)
 * - Merges consecutive messages from the same sender/app into up to 3 lines so bursts aren't lost
 * - Queues messages from different apps/senders so nothing gets overwritten immediately
 * - Shows a one-tap OTP copy pill (and optionally auto-copies OTP to clipboard)
 * - Tapping jumps straight into the matching local tablet app if installed
 */
class FloatingBannerManager(private val context: Context) {

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var currentView: View? = null
    private var currentItem: BannerPayload? = null
    private var currentMergedUids: MutableSet<Int> = mutableSetOf()
    private var currentMergedLines: MutableList<String> = mutableListOf()
    private val pendingQueue = ArrayDeque<BannerPayload>()
    private var dismissRunnable: Runnable? = null
    private var dismissDeadlineMs: Long = 0L
    private var activeRingtone: Ringtone? = null
    private var lastAutoCopiedOtp: String? = null
    private var lastAutoCopiedOtpAtMs: Long = 0L

    /** Invoked ONLY when the user explicitly swipes away a banner (not on auto-timeout). */
    var onUserSwipedDismiss: ((uids: Set<Int>) -> Unit)? = null

    private val knownVideoPackages = setOf(
        "tv.danmaku.bili",
        "tv.danmaku.bilibilihd",
        "com.bilibili.app.in",
        "com.qiyi.video",
        "com.qiyi.video.pad",
        "com.tencent.qqlive",
        "com.tencent.qqlive.pad",
        "com.youku.phone",
        "com.hunantv.imgo.activity",
        "com.google.android.youtube",
        "com.netflix.mediaclient",
        "com.miui.video",
        "com.ss.android.ugc.aweme",
        "com.ss.android.ugc.aweme.lite",
        "com.ss.android.article.video",
        "com.smile.gifmaker",
        "com.kuaishou.nebula",
        "air.tv.douyu.android",
        "com.duowan.kiwi",
        "org.videolan.vlc",
        "com.mxtech.videoplayer.ad",
        "com.mxtech.videoplayer.pro",
        "com.wuziqi.SenPlayer",
        "com.amazon.avod.thirdpartyclient",
        "com.disney.disneyplus"
    )

    private val musicPackageTokens = listOf(
        "music", "kuwo", "kugou", "spotify", "soundcloud",
        "podcast", "ximalaya", "radio", "audible", "karaoke"
    )

    private val videoPackageTokens = listOf(
        "video", "player", "movie", "cinema", "anime", "emby", "jellyfin",
        "plex", "kodi", "mpv", "vlc", "bili", "qiyi", "qqlive", "youku",
        "youtube", "netflix", "douyu", "huya", "senplayer", "vidhub",
        "afusekt", "nplayer", "infuse", "nova"
    )

    private val videoActivityTokens = listOf(
        "playeractivity", "videoplayer", "videoactivity", "movieplayer",
        "playvideo", "fullscreenplayer", "videodetail", "vodplayer", "mediaplayer"
    )

    fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(context)

    fun hasUsageStatsPermission(): Boolean {
        return runCatching {
            val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
            val mode = appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
            mode == AppOpsManager.MODE_ALLOWED
        }.getOrDefault(false)
    }

    fun show(payload: BannerPayload) {
        if (!canDrawOverlays()) return
        mainHandler.post {
            handleIncomingOnMainThread(payload)
        }
    }

    fun dismissIfMatches(uid: Int) {
        mainHandler.post {
            val iterator = pendingQueue.iterator()
            val updatedQueue = ArrayDeque<BannerPayload>()
            while (iterator.hasNext()) {
                val queued = iterator.next()
                if (uid in queued.mergedUids) {
                    val remaining = queued.mergedUids - uid
                    if (remaining.isNotEmpty()) {
                        updatedQueue.addLast(queued.copy(mergedUids = remaining))
                    }
                } else {
                    updatedQueue.addLast(queued)
                }
            }
            pendingQueue.clear()
            pendingQueue.addAll(updatedQueue)
            if (currentMergedUids.remove(uid) && currentMergedUids.isEmpty() && currentView != null) {
                dismissCurrent(animate = true)
            }
        }
    }

    fun dismissAll() {
        mainHandler.post {
            pendingQueue.clear()
            dismissCurrent(animate = false)
        }
    }

    private fun handleIncomingOnMainThread(payload: BannerPayload) {
        val active = currentItem
        val isSameUid = active != null && currentView != null && payload.uid in currentMergedUids

        if (payload.onlyUpdateIfVisible && !isSameUid) {
            // Also refresh queued item in-place if its icon/name arrived while waiting
            val qIndex = pendingQueue.indexOfFirst { payload.uid in it.mergedUids }
            if (qIndex >= 0) {
                val prev = pendingQueue[qIndex]
                pendingQueue[qIndex] = prev.copy(
                    appName = payload.appName,
                    icon = payload.icon ?: prev.icon,
                    otpCode = payload.otpCode ?: prev.otpCode,
                    url = payload.url ?: prev.url
                )
            }
            return
        }

        // 1. In-place refresh of the currently visible notification (e.g. icon downloaded or modified)
        if (isSameUid && active != null) {
            val updatedMessage = if (currentMergedLines.size <= 1) {
                payload.message
            } else {
                currentMergedLines.joinToString("\n")
            }
            val merged = payload.copy(
                message = updatedMessage,
                otpCode = payload.otpCode ?: active.otpCode,
                url = payload.url ?: active.url
            )
            renderBanner(merged, animateEntrance = false, playAlert = false)
            return
        }

        // 2. Burst from the SAME app + SAME sender while currently visible -> merge lines cleanly!
        if (active != null && currentView != null &&
            payload.appIdentifier.isNotBlank() &&
            payload.appIdentifier == active.appIdentifier &&
            payload.title == active.title &&
            payload.message.isNotBlank()
        ) {
            currentMergedUids.add(payload.uid)
            if (currentMergedLines.lastOrNull() != payload.message) {
                currentMergedLines.add(payload.message)
                while (currentMergedLines.size > MAX_MERGED_LINES) {
                    currentMergedLines.removeAt(0)
                }
            }
            val merged = payload.copy(
                message = currentMergedLines.joinToString("\n"),
                otpCode = payload.otpCode ?: active.otpCode,
                url = payload.url ?: active.url
            )
            renderBanner(merged, animateEntrance = false, playAlert = !payload.silent)
            return
        }

        // 3. Different app or different sender while a banner is already visible -> enqueue so it won't overwrite
        if (active != null && currentView != null) {
            // Check if queue already has an entry from the same app+sender; merge into that queued entry
            val existingIdx = pendingQueue.indexOfFirst {
                payload.appIdentifier.isNotBlank() &&
                    it.appIdentifier == payload.appIdentifier &&
                    it.title == payload.title
            }
            if (existingIdx >= 0) {
                val prev = pendingQueue[existingIdx]
                val combinedLines = (prev.message.lines() + payload.message)
                    .filter { it.isNotBlank() }
                    .takeLast(MAX_MERGED_LINES)
                    .joinToString("\n")
                pendingQueue[existingIdx] = prev.copy(
                    uid = payload.uid,
                    message = combinedLines,
                    otpCode = payload.otpCode ?: prev.otpCode,
                    url = payload.url ?: prev.url,
                    icon = payload.icon ?: prev.icon,
                    mergedUids = prev.mergedUids + payload.uid
                )
            } else {
                while (pendingQueue.size >= MAX_QUEUED_BANNERS) {
                    pendingQueue.removeFirst()
                }
                pendingQueue.addLast(payload)
            }
            // Refresh current banner to show "+N" queue indicator and shorten its remaining time
            renderBanner(active, animateEntrance = false, playAlert = false, shortenForQueue = true)
            return
        }

        // 4. No banner visible right now -> display immediately
        currentMergedUids.clear()
        currentMergedUids.add(payload.uid)
        currentMergedLines.clear()
        if (payload.message.isNotBlank()) {
            currentMergedLines.add(payload.message)
        }
        renderBanner(payload, animateEntrance = true, playAlert = !payload.silent)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun renderBanner(
        item: BannerPayload,
        animateEntrance: Boolean,
        playAlert: Boolean,
        shortenForQueue: Boolean = false
    ) {
        val dndActive = isDoNotDisturbActive()
        val screenOn = (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive ?: true

        // Auto-copy OTP to clipboard if enabled (dedup within 30s so refreshes don't spam clipboard,
        // while a resent identical OTP later is still copied cleanly)
        var otpAutoCopied = false
        if (item.otpCode != null && item.autoCopyOtp) {
            val nowMs = System.currentTimeMillis()
            val recentlyCopiedSame = item.otpCode == lastAutoCopiedOtp &&
                (nowMs - lastAutoCopiedOtpAtMs) < 30_000L
            if (!recentlyCopiedSame) {
                otpAutoCopied = copyToClipboard(item.otpCode)
                if (otpAutoCopied) {
                    lastAutoCopiedOtp = item.otpCode
                    lastAutoCopiedOtpAtMs = nowMs
                }
            } else {
                otpAutoCopied = true
            }
        }

        if (playAlert && !dndActive) {
            playAlertSoundAndHaptic()
        }

        // If screen is off or Total Silence DND is enabled, skip drawing overlay view
        if (!screenOn || isTotalSilenceActive()) {
            removeCurrentViewImmediate(clearItem = true)
            pendingQueue.clear()
            return
        }

        removeCurrentViewImmediate(clearItem = false)

        val density = context.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        val isDark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val isLandscape = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val useCapsule = when (item.bannerStyleMode) {
            "capsule" -> true
            "landscape_capsule" -> isLandscape
            "video_game_capsule" -> isInVideoOrGameMode(isLandscape)
            else -> false
        }

        val cardBgColor = if (isDark) Color.parseColor("#F224262B") else Color.parseColor("#F8FFFFFF")
        val cardBorderColor = if (isDark) Color.parseColor("#2AFFFFFF") else Color.parseColor("#18000000")
        val titleColor = if (isDark) Color.parseColor("#F5F5F7") else Color.parseColor("#18181B")
        val bodyColor = if (isDark) Color.parseColor("#D1D1D6") else Color.parseColor("#3F3F46")
        val metaColor = if (isDark) Color.parseColor("#8E8E93") else Color.parseColor("#71717A")
        val otpBgColor = if (isDark) Color.parseColor("#FF0A84FF") else Color.parseColor("#FF007AFF")
        val linkBgColor = if (isDark) Color.parseColor("#FF30D158") else Color.parseColor("#FF34C759")

        val screenWidthPx = context.resources.displayMetrics.widthPixels
        val maxCardWidthPx = if (useCapsule) dp(380) else dp(440)
        val bannerWidthPx = minOf(screenWidthPx - dp(24), maxCardWidthPx)

        val rootContainer = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
            setPadding(dp(4), dp(4), dp(4), dp(10))
        }

        val cardBackground = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = if (useCapsule) dp(999).toFloat() else dp(22).toFloat()
            setColor(cardBgColor)
            setStroke(dp(1), cardBorderColor)
        }

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = cardBackground
            elevation = dp(10).toFloat()
            if (useCapsule) {
                setPadding(dp(10), dp(7), dp(12), dp(7))
            } else {
                setPadding(dp(14), dp(12), dp(14), dp(12))
            }
            layoutParams = FrameLayout.LayoutParams(
                if (useCapsule) FrameLayout.LayoutParams.WRAP_CONTENT else bannerWidthPx,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        }

        // Left: Original iOS app icon
        val iconSizePx = if (useCapsule) dp(26) else dp(44)
        val iconView = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams(iconSizePx, iconSizePx).apply {
                marginEnd = if (useCapsule) dp(8) else dp(12)
            }
            scaleType = ImageView.ScaleType.FIT_CENTER
            if (item.icon != null) {
                setImageBitmap(item.icon)
            }
        }
        card.addView(iconView)

        val displayTitle = item.title.ifBlank { item.appName.ifBlank { "iPhone 通知" } }

        if (useCapsule) {
            // Ultra-compact single-line mini capsule for full-screen video / gaming / landscape
            val latestLine = item.message.lines().lastOrNull { it.isNotBlank() }.orEmpty()
            val capsuleSummary = if (latestLine.isNotBlank()) {
                "$displayTitle：$latestLine"
            } else {
                displayTitle
            }
            val capsuleText = TextView(context).apply {
                text = capsuleSummary
                setTextColor(titleColor)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                val hasActionPill = !item.otpCode.isNullOrBlank() || !item.url.isNullOrBlank()
                maxWidth = bannerWidthPx - dp(if (hasActionPill) 140 else 64)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
            card.addView(capsuleText)

            if (pendingQueue.isNotEmpty()) {
                val queueBadge = TextView(context).apply {
                    text = "+${pendingQueue.size}"
                    setTextColor(metaColor)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        marginStart = dp(6)
                    }
                }
                card.addView(queueBadge)
            }
        } else {
            // Standard rich card layout
            val textColumn = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val headerRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }

            val titleView = TextView(context).apply {
                text = displayTitle
                setTextColor(titleColor)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            headerRow.addView(titleView)

            val metaText = buildString {
                if (item.appName.isNotBlank() && item.appName != displayTitle) {
                    append(item.appName)
                }
                if (pendingQueue.isNotEmpty()) {
                    if (isNotEmpty()) append(" · ")
                    append("+${pendingQueue.size}")
                }
            }
            if (metaText.isNotBlank()) {
                val appNameView = TextView(context).apply {
                    text = metaText
                    setTextColor(metaColor)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        marginStart = dp(8)
                    }
                }
                headerRow.addView(appNameView)
            }

            textColumn.addView(headerRow)

            if (item.message.isNotBlank()) {
                val messageView = TextView(context).apply {
                    text = item.message
                    setTextColor(bodyColor)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    maxLines = MAX_MERGED_LINES
                    ellipsize = TextUtils.TruncateAt.END
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        topMargin = dp(2)
                    }
                }
                textColumn.addView(messageView)
            }

            card.addView(textColumn)
        }

        // Right (optional): One-tap OTP copy pill, or one-tap "打开链接" pill
        val otp = item.otpCode
        val linkUrl = item.url
        if (!otp.isNullOrBlank()) {
            val pillBg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(14).toFloat()
                setColor(otpBgColor)
            }
            val otpButton = TextView(context).apply {
                text = if (otpAutoCopied) "已复制 $otp" else "复制 $otp"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (useCapsule) 11.5f else 12.5f)
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                background = pillBg
                if (useCapsule) {
                    setPadding(dp(8), dp(4), dp(8), dp(4))
                } else {
                    setPadding(dp(10), dp(7), dp(10), dp(7))
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = dp(8)
                }
                setOnClickListener {
                    copyToClipboard(otp)
                    Toast.makeText(context, "已复制验证码：$otp", Toast.LENGTH_SHORT).show()
                    dismissCurrent(animate = true)
                }
            }
            card.addView(otpButton)
        } else if (!linkUrl.isNullOrBlank()) {
            val pillBg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(14).toFloat()
                setColor(linkBgColor)
            }
            val linkButton = TextView(context).apply {
                text = "打开链接"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (useCapsule) 11.5f else 12.5f)
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                background = pillBg
                if (useCapsule) {
                    setPadding(dp(8), dp(4), dp(8), dp(4))
                } else {
                    setPadding(dp(10), dp(7), dp(10), dp(7))
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = dp(8)
                }
                setOnClickListener {
                    val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse(linkUrl)).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    runCatching { context.startActivity(browserIntent) }
                        .onFailure {
                            Toast.makeText(context, "无法打开链接", Toast.LENGTH_SHORT).show()
                        }
                    dismissCurrent(animate = true)
                }
            }
            card.addView(linkButton)
        }

        rootContainer.addView(card)

        // Swipe up / left / right to dismiss; tap to jump to local app (or NotiMirror)
        var downX = 0f
        var downY = 0f
        var dragging = false
        card.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (!dragging && (abs(dx) > dp(8) || dy < -dp(8))) {
                        dragging = true
                    }
                    if (dragging) {
                        if (abs(dx) > abs(dy)) {
                            v.translationX = dx
                        } else if (dy < 0) {
                            v.translationY = dy
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    val isTap = event.actionMasked == MotionEvent.ACTION_UP &&
                        !dragging && abs(dx) < dp(10) && abs(dy) < dp(10)
                    val isSwipeDismiss = dy < -dp(18) || abs(dx) > dp(44)
                    if (isTap) {
                        dismissCurrent(animate = false)
                        openTargetOrFallback(item)
                    } else if (isSwipeDismiss) {
                        val swipedUids = currentMergedUids.toSet()
                        Log.d(TAG, "Banner swiped away by user, uids=$swipedUids")
                        val slideX = if (abs(dx) > dp(44)) {
                            if (dx > 0) bannerWidthPx.toFloat() else -bannerWidthPx.toFloat()
                        } else 0f
                        dismissCurrent(animate = true, slideX = slideX)
                        if (swipedUids.isNotEmpty()) {
                            onUserSwipedDismiss?.invoke(swipedUids)
                        }
                    } else {
                        v.animate().translationX(0f).translationY(0f).setDuration(150).start()
                    }
                    true
                }
                else -> false
            }
        }

        val statusBarHeight = getStatusBarHeight(dp(28))
        val alignEnd = item.bannerPosition == "top_end"
        val layoutParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = if (alignEnd) {
                Gravity.TOP or Gravity.END
            } else {
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            }
            x = if (alignEnd) dp(16) else 0
            y = statusBarHeight + dp(if (useCapsule) 4 else 8)
        }

        try {
            windowManager.addView(rootContainer, layoutParams)
            currentView = rootContainer
            currentItem = item

            if (animateEntrance) {
                card.translationY = -dp(90).toFloat()
                card.alpha = 0f
                card.animate()
                    .translationY(0f)
                    .alpha(1f)
                    .setDuration(220)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            }

            val delayMs = if (shortenForQueue) {
                val nowUptime = SystemClock.uptimeMillis()
                val remaining = if (dismissDeadlineMs > 0L) {
                    (dismissDeadlineMs - nowUptime).coerceAtLeast(300L)
                } else {
                    item.durationMs
                }
                minOf(remaining, minOf(item.durationMs, QUEUED_SHORTEN_MS))
            } else {
                item.durationMs
            }
            scheduleDismiss(delayMs)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to add floating banner view: ${e.message}")
            currentView = null
            currentItem = null
        }
    }

    private fun openTargetOrFallback(item: BannerPayload) {
        val targetIntent = if (item.openTargetAppOnTap) {
            AppJumpMapper.resolveLaunchIntent(context, item.appIdentifier)
        } else null

        val intentToLaunch = targetIntent ?: Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        runCatching { context.startActivity(intentToLaunch) }
    }

    private fun copyToClipboard(text: String): Boolean {
        return runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
            cm.setPrimaryClip(ClipData.newPlainText("NotiMirror", text))
            true
        }.getOrDefault(false)
    }

    private fun scheduleDismiss(delayMs: Long) {
        dismissRunnable?.let { mainHandler.removeCallbacks(it) }
        dismissDeadlineMs = SystemClock.uptimeMillis() + delayMs
        val runnable = Runnable { dismissCurrent(animate = true) }
        dismissRunnable = runnable
        mainHandler.postDelayed(runnable, delayMs)
    }

    private fun dismissCurrent(animate: Boolean, slideX: Float = 0f) {
        dismissRunnable?.let { mainHandler.removeCallbacks(it) }
        dismissRunnable = null
        val view = currentView ?: run {
            showNextQueuedIfAny()
            return
        }

        if (!animate) {
            removeCurrentViewImmediate(clearItem = true)
            showNextQueuedIfAny()
            return
        }

        val card = (view as? FrameLayout)?.getChildAt(0) ?: view
        val anim = card.animate()
            .alpha(0f)
            .setDuration(180)
        if (slideX != 0f) {
            anim.translationX(slideX)
        } else {
            anim.translationY(-140f)
        }
        anim.setListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (currentView === view) {
                    removeCurrentViewImmediate(clearItem = true)
                    showNextQueuedIfAny()
                }
            }
        }).start()
    }

    private fun showNextQueuedIfAny() {
        if (pendingQueue.isEmpty()) return
        val next = pendingQueue.removeFirst()
        currentMergedUids.clear()
        currentMergedUids.addAll(next.mergedUids)
        currentMergedLines.clear()
        next.message.lines().filter { it.isNotBlank() }.takeLast(MAX_MERGED_LINES).forEach {
            currentMergedLines.add(it)
        }
        renderBanner(next, animateEntrance = true, playAlert = !next.silent)
    }

    private fun removeCurrentViewImmediate(clearItem: Boolean) {
        dismissRunnable?.let { mainHandler.removeCallbacks(it) }
        dismissRunnable = null
        val view = currentView ?: return
        currentView = null
        if (clearItem) {
            currentItem = null
            currentMergedUids.clear()
            currentMergedLines.clear()
            dismissDeadlineMs = 0L
        }
        runCatching { windowManager.removeViewImmediate(view) }
    }

    /**
     * Accurately detects gaming or video playback WITHOUT false-triggering on background music:
     * 1. Xiaomi HyperOS Game Turbo (gb_boosting == 1)
     * 2. Active AudioPlaybackConfiguration explicitly marked USAGE_GAME or CONTENT_TYPE_MOVIE
     *    (ignores CONTENT_TYPE_MUSIC from music players)
     * 3. Foreground app check via UsageStatsManager (when granted): triggers capsule for
     *    game apps (any orientation) and video apps in landscape, ignoring browsers/chat/notes
     *    even while background music is playing.
     */
    private fun isInVideoOrGameMode(isLandscape: Boolean): Boolean {
        val isGameBoosting = runCatching {
            Settings.Secure.getInt(context.contentResolver, "gb_boosting", 0) == 1
        }.getOrDefault(false)
        if (isGameBoosting) return true

        val hasExplicitGameOrMovieAudio = runCatching {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            am?.activePlaybackConfigurations?.any { cfg ->
                val attrs = cfg.audioAttributes
                attrs.usage == AudioAttributes.USAGE_GAME ||
                    (isLandscape && attrs.contentType == AudioAttributes.CONTENT_TYPE_MOVIE)
            } == true
        }.getOrDefault(false)
        if (hasExplicitGameOrMovieAudio) return true

        if (hasUsageStatsPermission()) {
            val fg = getCurrentForegroundActivity()
            if (fg != null) {
                val (fgPkg, fgClass) = fg
                val pkgLower = fgPkg.lowercase()
                val classLower = fgClass.lowercase()

                // Explicitly exclude music/audio apps (e.g. cn.kuwo.player, com.apple.android.music)
                val isMusicApp = musicPackageTokens.any { pkgLower.contains(it) }
                if (isMusicApp) {
                    Log.d(TAG, "Foreground is music app ($fgPkg) -> standard card")
                    return false
                }

                val category = runCatching {
                    context.packageManager.getApplicationInfo(fgPkg, 0).category
                }.getOrDefault(ApplicationInfo.CATEGORY_UNDEFINED)

                if (category == ApplicationInfo.CATEGORY_GAME) return true

                if (isLandscape) {
                    val isVideoPkg = fgPkg in knownVideoPackages ||
                        category == ApplicationInfo.CATEGORY_VIDEO ||
                        videoPackageTokens.any { pkgLower.contains(it) }
                    val isVideoActivity = videoActivityTokens.any { classLower.contains(it) }
                    if (isVideoPkg || isVideoActivity) {
                        Log.d(TAG, "Foreground video detected ($fgPkg/$fgClass) -> mini capsule")
                        return true
                    }
                }
            }
        }
        return false
    }

    private fun getCurrentForegroundActivity(): Pair<String, String>? {
        return runCatching {
            val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return null
            val now = System.currentTimeMillis()
            // Fast 30-min scan first; fall back to 12-hour scan for long movies/shows without app switches
            queryLatestResumedActivity(usm, now - 1_800_000L, now)
                ?: queryLatestResumedActivity(usm, now - 43_200_000L, now)
                ?: usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, now - 86_400_000L, now)
                    ?.filter { it.lastTimeUsed > 0L && !it.packageName.isNullOrBlank() }
                    ?.maxByOrNull { it.lastTimeUsed }
                    ?.let { it.packageName to "" }
        }.getOrNull()
    }

    private fun queryLatestResumedActivity(
        usm: UsageStatsManager,
        startMs: Long,
        endMs: Long
    ): Pair<String, String>? {
        val events = usm.queryEvents(startMs, endMs)
        val event = UsageEvents.Event()
        var latestPkg: String? = null
        var latestClass: String? = null
        var latestTs = 0L
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED && event.timeStamp >= latestTs) {
                latestTs = event.timeStamp
                latestPkg = event.packageName
                latestClass = event.className.orEmpty()
            }
        }
        return if (latestPkg != null) latestPkg to latestClass.orEmpty() else null
    }

    private fun isDoNotDisturbActive(): Boolean {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return false
        val filter = nm.currentInterruptionFilter
        return filter != NotificationManager.INTERRUPTION_FILTER_ALL &&
            filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
    }

    private fun isTotalSilenceActive(): Boolean {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return false
        return nm.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_NONE
    }

    private fun playAlertSoundAndHaptic() {
        runCatching {
            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            val ringerMode = audioManager?.ringerMode ?: AudioManager.RINGER_MODE_NORMAL
            if (ringerMode == AudioManager.RINGER_MODE_SILENT) return

            if (ringerMode == AudioManager.RINGER_MODE_NORMAL) {
                runCatching { activeRingtone?.stop() }
                val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                val ringtone = RingtoneManager.getRingtone(context, uri)
                if (ringtone != null) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        ringtone.audioAttributes = AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    }
                    activeRingtone = ringtone
                    ringtone.play()
                }
            }

            val vibrator = context.getSystemService(Vibrator::class.java)
            if (vibrator != null && vibrator.hasVibrator()) {
                vibrator.vibrate(VibrationEffect.createOneShot(45L, VibrationEffect.DEFAULT_AMPLITUDE))
            }
        }
    }

    private fun getStatusBarHeight(fallbackPx: Int): Int {
        val resId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resId > 0) context.resources.getDimensionPixelSize(resId) else fallbackPx
    }
}
