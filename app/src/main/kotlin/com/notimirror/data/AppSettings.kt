package com.notimirror.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.net.URLDecoder
import java.net.URLEncoder
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

class AppSettings(private val context: Context) {

    private object Keys {
        val SHOW_BODY = booleanPreferencesKey("show_body")
        val KEEP_SCREEN_AWAKE = booleanPreferencesKey("keep_screen_awake")
        val AUTO_RECONNECT = booleanPreferencesKey("auto_reconnect")
        val FILTERED_APPS = stringPreferencesKey("filtered_apps")
        val LAST_DEVICE_ADDRESS = stringPreferencesKey("last_device")
        val ONBOARDING_DONE = booleanPreferencesKey("onboarding_done")
        val SHOW_ANDROID_NOTIFICATIONS = booleanPreferencesKey("show_android_notifications")
        val FLOATING_BANNER_ENABLED = booleanPreferencesKey("floating_banner_enabled")
        val BANNER_STYLE_MODE = stringPreferencesKey("banner_style_mode")
        val BANNER_POSITION = stringPreferencesKey("banner_position")
        val BANNER_PAUSED = booleanPreferencesKey("banner_paused")
        val BANNER_DURATION_SEC = intPreferencesKey("banner_duration_sec")
        val BANNER_SOUND_ENABLED = booleanPreferencesKey("banner_sound_enabled")
        val SYNC_DISMISS_TO_IPHONE = booleanPreferencesKey("sync_dismiss_to_iphone")
        val AUTO_COPY_OTP = booleanPreferencesKey("auto_copy_otp")
        val OPEN_TARGET_APP_ON_TAP = booleanPreferencesKey("open_target_app_on_tap")
        val BLOCKED_KEYWORDS = stringPreferencesKey("blocked_keywords")
        val VERBOSE_DEBUG_LOGGING = booleanPreferencesKey("verbose_debug_logging")
        val APP_DISPLAY_NAMES = stringPreferencesKey("app_display_names")
    }

    val showBody: Flow<Boolean> = context.dataStore.data.map { it[Keys.SHOW_BODY] ?: true }
    val keepScreenAwake: Flow<Boolean> = context.dataStore.data.map { it[Keys.KEEP_SCREEN_AWAKE] ?: false }
    val autoReconnect: Flow<Boolean> = context.dataStore.data.map { it[Keys.AUTO_RECONNECT] ?: true }
    val filteredApps: Flow<Set<String>> = context.dataStore.data.map {
        it[Keys.FILTERED_APPS]?.split(",")?.filter(String::isNotBlank)?.toSet() ?: emptySet()
    }
    val lastDeviceAddress: Flow<String?> = context.dataStore.data.map { it[Keys.LAST_DEVICE_ADDRESS] }
    val onboardingDone: Flow<Boolean> = context.dataStore.data.map { it[Keys.ONBOARDING_DONE] ?: false }
    val showAndroidNotifications: Flow<Boolean> = context.dataStore.data.map { it[Keys.SHOW_ANDROID_NOTIFICATIONS] ?: true }
    val floatingBannerEnabled: Flow<Boolean> = context.dataStore.data.map { it[Keys.FLOATING_BANNER_ENABLED] ?: true }
    /** "video_game_capsule" | "card" | "landscape_capsule" | "capsule" */
    val bannerStyleMode: Flow<String> = context.dataStore.data.map { it[Keys.BANNER_STYLE_MODE] ?: "video_game_capsule" }
    /** "top_center" | "top_end" */
    val bannerPosition: Flow<String> = context.dataStore.data.map { it[Keys.BANNER_POSITION] ?: "top_center" }
    val bannerPaused: Flow<Boolean> = context.dataStore.data.map { it[Keys.BANNER_PAUSED] ?: false }
    val bannerDurationSec: Flow<Int> = context.dataStore.data.map { (it[Keys.BANNER_DURATION_SEC] ?: 5).coerceIn(2, 12) }
    val bannerSoundEnabled: Flow<Boolean> = context.dataStore.data.map { it[Keys.BANNER_SOUND_ENABLED] ?: true }
    val syncDismissToIPhone: Flow<Boolean> = context.dataStore.data.map { it[Keys.SYNC_DISMISS_TO_IPHONE] ?: true }
    val autoCopyOtp: Flow<Boolean> = context.dataStore.data.map { it[Keys.AUTO_COPY_OTP] ?: true }
    val openTargetAppOnTap: Flow<Boolean> = context.dataStore.data.map { it[Keys.OPEN_TARGET_APP_ON_TAP] ?: true }
    val blockedKeywords: Flow<Set<String>> = context.dataStore.data.map { prefs ->
        prefs[Keys.BLOCKED_KEYWORDS]
            ?.lineSequence()
            ?.map { it.trim() }
            ?.filter { it.isNotBlank() }
            ?.toSet()
            ?: emptySet()
    }
    val verboseDebugLogging: Flow<Boolean> = context.dataStore.data.map { it[Keys.VERBOSE_DEBUG_LOGGING] ?: false }
    val appDisplayNames: Flow<Map<String, String>> = context.dataStore.data.map {
        decodeStringMap(it[Keys.APP_DISPLAY_NAMES].orEmpty())
    }

    suspend fun setShowBody(v: Boolean) = context.dataStore.edit { it[Keys.SHOW_BODY] = v }
    suspend fun setKeepScreenAwake(v: Boolean) = context.dataStore.edit { it[Keys.KEEP_SCREEN_AWAKE] = v }
    suspend fun setAutoReconnect(v: Boolean) = context.dataStore.edit { it[Keys.AUTO_RECONNECT] = v }
    suspend fun setLastDeviceAddress(addr: String) = context.dataStore.edit { it[Keys.LAST_DEVICE_ADDRESS] = addr }
    suspend fun setOnboardingDone(v: Boolean) = context.dataStore.edit { it[Keys.ONBOARDING_DONE] = v }
    suspend fun setShowAndroidNotifications(v: Boolean) = context.dataStore.edit { it[Keys.SHOW_ANDROID_NOTIFICATIONS] = v }
    suspend fun setFloatingBannerEnabled(v: Boolean) = context.dataStore.edit { it[Keys.FLOATING_BANNER_ENABLED] = v }
    suspend fun setBannerStyleMode(mode: String) = context.dataStore.edit { it[Keys.BANNER_STYLE_MODE] = mode }
    suspend fun setBannerPosition(pos: String) = context.dataStore.edit { it[Keys.BANNER_POSITION] = pos }
    suspend fun setBannerPaused(v: Boolean) = context.dataStore.edit { it[Keys.BANNER_PAUSED] = v }
    suspend fun toggleBannerPaused() = context.dataStore.edit {
        it[Keys.BANNER_PAUSED] = !(it[Keys.BANNER_PAUSED] ?: false)
    }
    suspend fun setBannerDurationSec(v: Int) = context.dataStore.edit { it[Keys.BANNER_DURATION_SEC] = v.coerceIn(2, 12) }
    suspend fun setBannerSoundEnabled(v: Boolean) = context.dataStore.edit { it[Keys.BANNER_SOUND_ENABLED] = v }
    suspend fun setSyncDismissToIPhone(v: Boolean) = context.dataStore.edit { it[Keys.SYNC_DISMISS_TO_IPHONE] = v }
    suspend fun setAutoCopyOtp(v: Boolean) = context.dataStore.edit { it[Keys.AUTO_COPY_OTP] = v }
    suspend fun setOpenTargetAppOnTap(v: Boolean) = context.dataStore.edit { it[Keys.OPEN_TARGET_APP_ON_TAP] = v }
    suspend fun addBlockedKeyword(keyword: String) {
        val clean = keyword.trim()
        if (clean.isBlank()) return
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.BLOCKED_KEYWORDS]
                ?.lineSequence()
                ?.map { it.trim() }
                ?.filter { it.isNotBlank() }
                ?.toMutableSet()
                ?: mutableSetOf()
            current.add(clean)
            prefs[Keys.BLOCKED_KEYWORDS] = current.joinToString("\n")
        }
    }
    suspend fun removeBlockedKeyword(keyword: String) {
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.BLOCKED_KEYWORDS]
                ?.lineSequence()
                ?.map { it.trim() }
                ?.filter { it.isNotBlank() }
                ?.toMutableSet()
                ?: mutableSetOf()
            current.remove(keyword)
            prefs[Keys.BLOCKED_KEYWORDS] = current.joinToString("\n")
        }
    }
    suspend fun setVerboseDebugLogging(v: Boolean) = context.dataStore.edit { it[Keys.VERBOSE_DEBUG_LOGGING] = v }
    suspend fun setAppDisplayName(bundleId: String, displayName: String) = context.dataStore.edit { prefs ->
        val current = decodeStringMap(prefs[Keys.APP_DISPLAY_NAMES].orEmpty()).toMutableMap()
        current[bundleId] = displayName
        prefs[Keys.APP_DISPLAY_NAMES] = encodeStringMap(current)
    }
    suspend fun toggleFilteredApp(bundleId: String) = context.dataStore.edit { prefs ->
        val current = prefs[Keys.FILTERED_APPS]?.split(",")?.filter(String::isNotBlank)?.toMutableSet() ?: mutableSetOf()
        if (current.contains(bundleId)) current.remove(bundleId) else current.add(bundleId)
        prefs[Keys.FILTERED_APPS] = current.joinToString(",")
    }

    private fun encodeStringMap(values: Map<String, String>): String =
        values.entries.joinToString("\n") { (key, value) ->
            "${key.urlEncode()}=${value.urlEncode()}"
        }

    private fun decodeStringMap(encoded: String): Map<String, String> =
        encoded.lineSequence()
            .filter(String::isNotBlank)
            .mapNotNull { line ->
                val separator = line.indexOf('=')
                if (separator <= 0) {
                    null
                } else {
                    runCatching {
                        line.substring(0, separator).urlDecode() to line.substring(separator + 1).urlDecode()
                    }.getOrNull()
                }
            }
            .toMap()

    private fun String.urlEncode(): String = URLEncoder.encode(this, Charsets.UTF_8.name())
    private fun String.urlDecode(): String = URLDecoder.decode(this, Charsets.UTF_8.name())
}
