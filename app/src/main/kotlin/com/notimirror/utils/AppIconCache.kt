package com.notimirror.utils

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.util.Log
import android.util.LruCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Collections

private const val TAG = "AppIconCache"
private const val ICON_SIZE_PX = 128

/**
 * Fetches and caches original iOS app icons from Apple's public iTunes Lookup API.
 * Icons are persisted to internal storage so each app is downloaded only once.
 */
class AppIconCache(context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val cacheDir = File(context.filesDir, "app_icons").apply { mkdirs() }

    private val memoryCache = LruCache<String, Bitmap>(64)
    private val fallbackCache = LruCache<String, Bitmap>(64)
    private val inFlight = Collections.synchronizedSet(mutableSetOf<String>())
    private val notFoundInSession = Collections.synchronizedSet(mutableSetOf<String>())

    private val _iconVersion = MutableStateFlow(0)
    val iconVersion: StateFlow<Int> = _iconVersion.asStateFlow()

    // Built-in Apple system apps that are not listed on the App Store
    private val nonStoreBundleIds = setOf(
        "com.apple.MobileSMS",
        "com.apple.mobilephone",
        "com.apple.Preferences",
        "com.apple.facetime",
        "com.apple.wallet",
        "com.apple.findmy",
        "com.apple.Health",
        "com.apple.Fitness"
    )

    fun getCachedIcon(appIdentifier: String): Bitmap? {
        if (appIdentifier.isBlank()) return null
        memoryCache.get(appIdentifier)?.let { return it }

        val file = iconFile(appIdentifier)
        if (file.exists() && file.length() > 0) {
            val bmp = BitmapFactory.decodeFile(file.absolutePath)
            if (bmp != null) {
                memoryCache.put(appIdentifier, bmp)
                return bmp
            }
        }
        return null
    }

    fun fetchIconIfNeeded(appIdentifier: String, onLoaded: ((Bitmap) -> Unit)? = null) {
        if (appIdentifier.isBlank()) return
        getCachedIcon(appIdentifier)?.let {
            onLoaded?.invoke(it)
            return
        }
        if (appIdentifier in nonStoreBundleIds || appIdentifier in notFoundInSession) return
        if (!inFlight.add(appIdentifier)) return

        scope.launch {
            try {
                val artworkUrl = lookupArtworkUrl(appIdentifier, "cn")
                    ?: lookupArtworkUrl(appIdentifier, null)

                if (artworkUrl == null) {
                    Log.d(TAG, "No App Store icon found for $appIdentifier")
                    notFoundInSession.add(appIdentifier)
                    return@launch
                }

                val rawBitmap = downloadBitmap(artworkUrl) ?: return@launch
                val rounded = toRoundedIcon(rawBitmap, ICON_SIZE_PX)
                if (rawBitmap !== rounded) rawBitmap.recycle()

                saveToDisk(appIdentifier, rounded)
                memoryCache.put(appIdentifier, rounded)
                _iconVersion.value = _iconVersion.value + 1
                Log.d(TAG, "Cached original iOS icon for $appIdentifier")
                onLoaded?.invoke(rounded)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to fetch icon for $appIdentifier: ${e.message}")
            } finally {
                inFlight.remove(appIdentifier)
            }
        }
    }

    fun getFallbackIcon(appIdentifier: String, displayName: String): Bitmap {
        val key = "$appIdentifier|$displayName"
        fallbackCache.get(key)?.let { return it }

        val (bgColor, label) = when (appIdentifier) {
            "com.apple.MobileSMS" -> Color.parseColor("#34C759") to "信"
            "com.apple.mobilephone" -> Color.parseColor("#34C759") to "电"
            "com.apple.mobilemail" -> Color.parseColor("#007AFF") to "邮"
            "com.apple.mobilecal" -> Color.parseColor("#FF3B30") to "历"
            "com.apple.reminders" -> Color.parseColor("#FF9500") to "提"
            "com.apple.facetime" -> Color.parseColor("#30D158") to "视"
            else -> {
                val palette = intArrayOf(
                    Color.parseColor("#007AFF"),
                    Color.parseColor("#34C759"),
                    Color.parseColor("#FF9500"),
                    Color.parseColor("#AF52DE"),
                    Color.parseColor("#FF2D55"),
                    Color.parseColor("#5856D6"),
                    Color.parseColor("#00C7BE")
                )
                val color = palette[(appIdentifier.hashCode() and Int.MAX_VALUE) % palette.size]
                val clean = displayName.trim().ifBlank { appIdentifier.substringAfterLast('.') }
                val ch = clean.firstOrNull()?.uppercase() ?: "i"
                color to ch
            }
        }

        val bitmap = Bitmap.createBitmap(ICON_SIZE_PX, ICON_SIZE_PX, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val radius = ICON_SIZE_PX * 0.225f

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = bgColor }
        canvas.drawRoundRect(RectF(0f, 0f, ICON_SIZE_PX.toFloat(), ICON_SIZE_PX.toFloat()), radius, radius, bgPaint)

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = ICON_SIZE_PX * 0.50f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val fm = textPaint.fontMetrics
        val baseline = ICON_SIZE_PX / 2f - (fm.ascent + fm.descent) / 2f
        canvas.drawText(label, ICON_SIZE_PX / 2f, baseline, textPaint)

        fallbackCache.put(key, bitmap)
        return bitmap
    }

    private fun lookupArtworkUrl(bundleId: String, country: String?): String? {
        val encoded = URLEncoder.encode(bundleId, "UTF-8")
        val urlStr = if (country != null) {
            "https://itunes.apple.com/lookup?bundleId=$encoded&country=$country"
        } else {
            "https://itunes.apple.com/lookup?bundleId=$encoded"
        }
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 5_000
            readTimeout = 5_000
            requestMethod = "GET"
            setRequestProperty("Accept", "application/json")
        }
        return try {
            if (conn.responseCode != 200) return null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            if (json.optInt("resultCount", 0) <= 0) return null
            val item = json.getJSONArray("results").getJSONObject(0)
            item.optString("artworkUrl100").takeIf { it.isNotBlank() }
                ?: item.optString("artworkUrl512").takeIf { it.isNotBlank() }
                ?: item.optString("artworkUrl60").takeIf { it.isNotBlank() }
        } finally {
            conn.disconnect()
        }
    }

    private fun downloadBitmap(urlStr: String): Bitmap? {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 5_000
            readTimeout = 5_000
            requestMethod = "GET"
        }
        return try {
            if (conn.responseCode != 200) return null
            conn.inputStream.use { BitmapFactory.decodeStream(it) }
        } finally {
            conn.disconnect()
        }
    }

    private fun toRoundedIcon(source: Bitmap, sizePx: Int): Bitmap {
        val scaled = if (source.width == sizePx && source.height == sizePx) {
            source
        } else {
            Bitmap.createScaledBitmap(source, sizePx, sizePx, true)
        }
        val output = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val rect = Rect(0, 0, sizePx, sizePx)
        val rectF = RectF(rect)
        val radius = sizePx * 0.225f

        canvas.drawARGB(0, 0, 0, 0)
        canvas.drawRoundRect(rectF, radius, radius, paint)
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        canvas.drawBitmap(scaled, rect, rect, paint)

        if (scaled !== source) scaled.recycle()
        return output
    }

    private fun saveToDisk(appIdentifier: String, bitmap: Bitmap) {
        val file = iconFile(appIdentifier)
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
    }

    private fun iconFile(appIdentifier: String): File {
        val safeName = appIdentifier.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        return File(cacheDir, "$safeName.png")
    }
}
