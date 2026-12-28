package com.notimirror.service

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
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
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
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
import com.notimirror.MainActivity
import kotlin.math.abs

private const val TAG = "FloatingBannerManager"
private const val BANNER_DISPLAY_MS = 4_500L

/**
 * Displays a sleek, native-feeling top floating notification banner using SYSTEM_ALERT_WINDOW,
 * showing ONLY the original iOS app icon, sender/title, and message body (no NotiMirror app icon).
 */
class FloatingBannerManager(private val context: Context) {

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var currentView: View? = null
    private var currentUid: Int? = null
    private var dismissRunnable: Runnable? = null
    private var activeRingtone: Ringtone? = null

    fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(context)

    fun show(
        uid: Int,
        appName: String,
        title: String,
        message: String,
        icon: Bitmap?,
        silent: Boolean = false,
        onlyUpdateIfVisible: Boolean = false
    ) {
        if (!canDrawOverlays()) return
        mainHandler.post {
            showOnMainThread(uid, appName, title, message, icon, silent, onlyUpdateIfVisible)
        }
    }

    fun dismissIfMatches(uid: Int) {
        mainHandler.post {
            if (currentUid == uid) {
                dismissCurrent(animate = true)
            }
        }
    }

    fun dismissAll() {
        mainHandler.post {
            dismissCurrent(animate = false)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showOnMainThread(
        uid: Int,
        appName: String,
        title: String,
        message: String,
        icon: Bitmap?,
        silent: Boolean,
        onlyUpdateIfVisible: Boolean
    ) {
        val isUpdatingSame = (currentUid == uid && currentView != null)
        if (onlyUpdateIfVisible && !isUpdatingSame) return

        val dndActive = isDoNotDisturbActive()
        val screenOn = (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive ?: true

        if (!isUpdatingSame && !silent && !dndActive) {
            playAlertSoundAndHaptic()
        }

        // If screen is off or Total Silence DND is enabled, don't draw an overlay view
        if (!screenOn || isTotalSilenceActive()) {
            return
        }

        // Remove previous banner cleanly before attaching the new/updated one
        removeCurrentViewImmediate()

        val density = context.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        val isDark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

        val cardBgColor = if (isDark) Color.parseColor("#F024262B") else Color.parseColor("#F7FFFFFF")
        val cardBorderColor = if (isDark) Color.parseColor("#2AFFFFFF") else Color.parseColor("#18000000")
        val titleColor = if (isDark) Color.parseColor("#F5F5F7") else Color.parseColor("#18181B")
        val bodyColor = if (isDark) Color.parseColor("#D1D1D6") else Color.parseColor("#3F3F46")
        val metaColor = if (isDark) Color.parseColor("#8E8E93") else Color.parseColor("#71717A")

        val screenWidthPx = context.resources.displayMetrics.widthPixels
        val maxCardWidthPx = dp(420)
        val bannerWidthPx = minOf(screenWidthPx - dp(24), maxCardWidthPx)

        val rootContainer = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
            setPadding(dp(4), dp(4), dp(4), dp(12))
        }

        val cardBackground = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(22).toFloat()
            setColor(cardBgColor)
            setStroke(dp(1), cardBorderColor)
        }

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = cardBackground
            elevation = dp(10).toFloat()
            setPadding(dp(14), dp(12), dp(16), dp(12))
            layoutParams = FrameLayout.LayoutParams(
                bannerWidthPx,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        }

        // Left: Original iOS app icon (rounded)
        val iconView = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply {
                marginEnd = dp(12)
            }
            scaleType = ImageView.ScaleType.FIT_CENTER
            if (icon != null) {
                setImageBitmap(icon)
            }
        }
        card.addView(iconView)

        // Right: Text column
        val textColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        // Header row: Title + App Name badge
        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val displayTitle = title.ifBlank { appName.ifBlank { "iPhone 通知" } }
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

        if (appName.isNotBlank() && appName != displayTitle) {
            val appNameView = TextView(context).apply {
                text = appName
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

        if (message.isNotBlank()) {
            val messageView = TextView(context).apply {
                text = message
                setTextColor(bodyColor)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                maxLines = 2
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
        rootContainer.addView(card)

        // Swipe up / left / right to dismiss, tap to open NotiMirror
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
                    if (!dragging && abs(dx) < dp(10) && abs(dy) < dp(10)) {
                        // Tap -> open NotiMirror and dismiss banner
                        dismissCurrent(animate = false)
                        val launchIntent = Intent(context, MainActivity::class.java).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                        }
                        runCatching { context.startActivity(launchIntent) }
                    } else if (dy < -dp(32) || abs(dx) > dp(72)) {
                        dismissCurrent(animate = true, slideX = if (abs(dx) > dp(72)) (if (dx > 0) bannerWidthPx.toFloat() else -bannerWidthPx.toFloat()) else 0f)
                    } else {
                        v.animate().translationX(0f).translationY(0f).setDuration(150).start()
                    }
                    true
                }
                else -> false
            }
        }

        val statusBarHeight = getStatusBarHeight(dp(28))
        val layoutParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = statusBarHeight + dp(8)
        }

        try {
            windowManager.addView(rootContainer, layoutParams)
            currentView = rootContainer
            currentUid = uid

            if (!isUpdatingSame) {
                card.translationY = -dp(90).toFloat()
                card.alpha = 0f
                card.animate()
                    .translationY(0f)
                    .alpha(1f)
                    .setDuration(220)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            }

            scheduleDismiss()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to add floating banner view: ${e.message}")
            currentView = null
            currentUid = null
        }
    }

    private fun scheduleDismiss() {
        dismissRunnable?.let { mainHandler.removeCallbacks(it) }
        val runnable = Runnable { dismissCurrent(animate = true) }
        dismissRunnable = runnable
        mainHandler.postDelayed(runnable, BANNER_DISPLAY_MS)
    }

    private fun dismissCurrent(animate: Boolean, slideX: Float = 0f) {
        dismissRunnable?.let { mainHandler.removeCallbacks(it) }
        dismissRunnable = null
        val view = currentView ?: return

        if (!animate) {
            removeCurrentViewImmediate()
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
                    removeCurrentViewImmediate()
                }
            }
        }).start()
    }

    private fun removeCurrentViewImmediate() {
        dismissRunnable?.let { mainHandler.removeCallbacks(it) }
        dismissRunnable = null
        val view = currentView ?: return
        currentView = null
        currentUid = null
        runCatching { windowManager.removeViewImmediate(view) }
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
