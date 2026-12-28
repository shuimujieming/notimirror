package com.notimirror.data

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant

private const val TAG = "NotificationHistoryStore"
private const val HISTORY_FILE_NAME = "notification_history.json"
private const val MAX_PERSISTED_ITEMS = 100

/**
 * Lightweight atomic JSON persistence for mirrored iPhone notifications so history
 * survives tablet reboots and background process restarts.
 */
class NotificationHistoryStore(private val historyFile: File) {

    constructor(context: Context) : this(File(context.filesDir, HISTORY_FILE_NAME))

    @Synchronized
    fun load(): List<IPhoneNotification> {
        if (!historyFile.exists() || historyFile.length() == 0L) return emptyList()
        return runCatching {
            val raw = historyFile.readText(Charsets.UTF_8)
            decodeJson(raw)
        }.onFailure { e ->
            Log.w(TAG, "Failed to load notification history: ${e.message}")
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun save(notifications: List<IPhoneNotification>) {
        runCatching {
            val toPersist = notifications
                .filter { it.appIdentifier.isNotBlank() || it.title.isNotBlank() || it.message.isNotBlank() }
                .take(MAX_PERSISTED_ITEMS)
            val json = encodeJson(toPersist)
            historyFile.parentFile?.mkdirs()
            val tempFile = File(historyFile.parentFile, "$HISTORY_FILE_NAME.tmp")
            tempFile.writeText(json, Charsets.UTF_8)
            if (!tempFile.renameTo(historyFile)) {
                historyFile.writeText(json, Charsets.UTF_8)
                tempFile.delete()
            }
        }.onFailure { e ->
            Log.w(TAG, "Failed to save notification history: ${e.message}")
        }
    }

    @Synchronized
    fun clear() {
        runCatching {
            val tempFile = File(historyFile.parentFile, "$HISTORY_FILE_NAME.tmp")
            if (tempFile.exists()) tempFile.delete()
            if (historyFile.exists()) historyFile.delete()
        }
    }

    companion object {
        fun encodeJson(notifications: List<IPhoneNotification>): String {
            val arr = JSONArray()
            for (n in notifications) {
                val obj = JSONObject().apply {
                    put("uid", n.uid)
                    put("eventId", n.eventId.id.toInt())
                    put("eventFlags", n.eventFlags.raw.toInt())
                    put("categoryId", n.categoryId.id.toInt())
                    put("categoryCount", n.categoryCount)
                    put("appIdentifier", n.appIdentifier)
                    put("title", n.title)
                    put("subtitle", n.subtitle)
                    put("message", n.message)
                    put("date", n.date)
                    put("receivedAtMs", n.receivedAt.toEpochMilli())
                }
                arr.put(obj)
            }
            return arr.toString()
        }

        fun decodeJson(raw: String): List<IPhoneNotification> {
            val arr = JSONArray(raw)
            val result = ArrayList<IPhoneNotification>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val eventId = AncsEventId.from(obj.optInt("eventId", 0).toByte()) ?: AncsEventId.NotificationAdded
                val eventFlags = AncsEventFlags(obj.optInt("eventFlags", 0).toByte())
                val categoryId = AncsCategoryId.from(obj.optInt("categoryId", 0).toByte())
                result.add(
                    IPhoneNotification(
                        uid = obj.optInt("uid", -(i + 1)),
                        eventId = eventId,
                        eventFlags = eventFlags,
                        categoryId = categoryId,
                        categoryCount = obj.optInt("categoryCount", 1),
                        appIdentifier = obj.optString("appIdentifier", ""),
                        title = obj.optString("title", ""),
                        subtitle = obj.optString("subtitle", ""),
                        message = obj.optString("message", ""),
                        date = obj.optString("date", ""),
                        receivedAt = Instant.ofEpochMilli(obj.optLong("receivedAtMs", System.currentTimeMillis())),
                        isLiveSession = false
                    )
                )
            }
            return result
        }
    }
}
