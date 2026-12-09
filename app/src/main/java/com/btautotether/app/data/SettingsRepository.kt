package com.btautotether.app.data

import android.content.Context
import android.content.SharedPreferences
import com.btautotether.app.domain.AccessibilityOperationStyle
import com.btautotether.app.domain.ControlModePreference
import com.btautotether.app.domain.TetheringType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class SettingsRepository(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(loadSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private val _wifiSnapshot = MutableStateFlow(loadWifiSnapshot())
    val wifiSnapshot: StateFlow<WifiSnapshot> = _wifiSnapshot.asStateFlow()

    fun current(): AppSettings = _settings.value

    fun update(transform: (AppSettings) -> AppSettings) {
        val updated = transform(_settings.value)
        saveSettings(updated)
        _settings.value = updated
    }

    fun toggleTargetDevice(address: String) {
        val normalized = address.trim().uppercase()
        if (normalized.isEmpty()) return
        update { current ->
            val mutable = current.normalizedTargets().toMutableSet()
            if (!mutable.add(normalized)) {
                mutable.remove(normalized)
            }
            current.copy(targetDeviceAddresses = mutable)
        }
    }

    fun saveWifiSnapshot(snapshot: WifiSnapshot) {
        prefs.edit()
            .putBoolean(KEY_SNAPSHOT_ACTIVE, snapshot.active)
            .putBoolean(KEY_SNAPSHOT_WIFI_ENABLED, snapshot.wifiWasEnabledBeforeTrigger)
            .putLong(KEY_SNAPSHOT_TRIGGERED_AT, snapshot.triggeredAtEpochMs)
            .apply()
        _wifiSnapshot.value = snapshot
    }

    fun clearWifiSnapshot() {
        saveWifiSnapshot(WifiSnapshot())
    }

    private fun loadSettings(): AppSettings {
        val modeName = prefs.getString(KEY_MODE_PREFERENCE, ControlModePreference.AUTO.name)
        val mode = runCatching { ControlModePreference.valueOf(modeName ?: "") }
            .getOrDefault(ControlModePreference.AUTO)

        val styleName = prefs.getString(KEY_A11Y_STYLE, AccessibilityOperationStyle.SETTINGS_SCREEN.name)
        val style = runCatching { AccessibilityOperationStyle.valueOf(styleName ?: "") }
            .getOrDefault(AccessibilityOperationStyle.SETTINGS_SCREEN)

        val tetherTypeName = prefs.getString(KEY_TETHERING_TYPE, TetheringType.WIFI_HOTSPOT.name)
        val tetherType = runCatching { TetheringType.valueOf(tetherTypeName ?: "") }
            .getOrDefault(TetheringType.WIFI_HOTSPOT)

        val addresses = prefs.getStringSet(KEY_TARGET_ADDRESSES, emptySet())
            ?.map { it.trim().uppercase() }
            ?.filter { it.isNotEmpty() }
            ?.toSet()
            ?: emptySet()

        return AppSettings(
            monitoringEnabled = prefs.getBoolean(KEY_MONITORING_ENABLED, true),
            paused = prefs.getBoolean(KEY_PAUSED, false),
            targetDeviceAddresses = addresses,
            modePreference = mode,
            tetheringType = tetherType,
            disableWifiOnConnect = prefs.getBoolean(KEY_DISABLE_WIFI_ON_CONNECT, true),
            enableTetheringOnConnect = prefs.getBoolean(KEY_ENABLE_TETHER_ON_CONNECT, true),
            connectDebounceSec = prefs.getInt(KEY_CONNECT_DEBOUNCE_SEC, 2).coerceIn(0, 60),
            wifiToTetherDelayMs = prefs.getLong(KEY_WIFI_TO_TETHER_DELAY_MS, 800L).coerceIn(0L, 10000L),
            disableTetheringOnDisconnect = prefs.getBoolean(KEY_DISABLE_TETHER_ON_DISCONNECT, true),
            restoreWifiOnDisconnect = prefs.getBoolean(KEY_RESTORE_WIFI_ON_DISCONNECT, true),
            disconnectGraceSec = prefs.getInt(KEY_DISCONNECT_GRACE_SEC, 15).coerceIn(0, 300),
            accessibilityStyle = style,
            allowQuickSettingsOnLockScreen = prefs.getBoolean(KEY_ALLOW_QS_ON_LOCK_SCREEN, true),
            returnHomeAfterAccessibility = prefs.getBoolean(KEY_RETURN_HOME_AFTER_A11Y, true),
            deferWhileKeyguardLocked = prefs.getBoolean(KEY_DEFER_WHILE_LOCKED, true),
            customHotspotKeywords = prefs.getString(KEY_CUSTOM_HOTSPOT_KEYWORDS, "") ?: "",
            customWifiKeywords = prefs.getString(KEY_CUSTOM_WIFI_KEYWORDS, "") ?: ""
        )
    }

    private fun saveSettings(s: AppSettings) {
        prefs.edit()
            .putBoolean(KEY_MONITORING_ENABLED, s.monitoringEnabled)
            .putBoolean(KEY_PAUSED, s.paused)
            .putStringSet(KEY_TARGET_ADDRESSES, s.normalizedTargets())
            .putString(KEY_MODE_PREFERENCE, s.modePreference.name)
            .putString(KEY_TETHERING_TYPE, s.tetheringType.name)
            .putBoolean(KEY_DISABLE_WIFI_ON_CONNECT, s.disableWifiOnConnect)
            .putBoolean(KEY_ENABLE_TETHER_ON_CONNECT, s.enableTetheringOnConnect)
            .putInt(KEY_CONNECT_DEBOUNCE_SEC, s.connectDebounceSec.coerceIn(0, 60))
            .putLong(KEY_WIFI_TO_TETHER_DELAY_MS, s.wifiToTetherDelayMs.coerceIn(0L, 10000L))
            .putBoolean(KEY_DISABLE_TETHER_ON_DISCONNECT, s.disableTetheringOnDisconnect)
            .putBoolean(KEY_RESTORE_WIFI_ON_DISCONNECT, s.restoreWifiOnDisconnect)
            .putInt(KEY_DISCONNECT_GRACE_SEC, s.disconnectGraceSec.coerceIn(0, 300))
            .putString(KEY_A11Y_STYLE, s.accessibilityStyle.name)
            .putBoolean(KEY_ALLOW_QS_ON_LOCK_SCREEN, s.allowQuickSettingsOnLockScreen)
            .putBoolean(KEY_RETURN_HOME_AFTER_A11Y, s.returnHomeAfterAccessibility)
            .putBoolean(KEY_DEFER_WHILE_LOCKED, s.deferWhileKeyguardLocked)
            .putString(KEY_CUSTOM_HOTSPOT_KEYWORDS, s.customHotspotKeywords)
            .putString(KEY_CUSTOM_WIFI_KEYWORDS, s.customWifiKeywords)
            .apply()
    }

    private fun loadWifiSnapshot(): WifiSnapshot {
        return WifiSnapshot(
            active = prefs.getBoolean(KEY_SNAPSHOT_ACTIVE, false),
            wifiWasEnabledBeforeTrigger = prefs.getBoolean(KEY_SNAPSHOT_WIFI_ENABLED, false),
            triggeredAtEpochMs = prefs.getLong(KEY_SNAPSHOT_TRIGGERED_AT, 0L)
        )
    }

    companion object {
        private const val PREFS_NAME = "bt_auto_tether_prefs"
        private const val KEY_MONITORING_ENABLED = "monitoring_enabled"
        private const val KEY_PAUSED = "paused"
        private const val KEY_TARGET_ADDRESSES = "target_addresses"
        private const val KEY_MODE_PREFERENCE = "mode_preference"
        private const val KEY_TETHERING_TYPE = "tethering_type"
        private const val KEY_DISABLE_WIFI_ON_CONNECT = "disable_wifi_on_connect"
        private const val KEY_ENABLE_TETHER_ON_CONNECT = "enable_tether_on_connect"
        private const val KEY_CONNECT_DEBOUNCE_SEC = "connect_debounce_sec"
        private const val KEY_WIFI_TO_TETHER_DELAY_MS = "wifi_to_tether_delay_ms"
        private const val KEY_DISABLE_TETHER_ON_DISCONNECT = "disable_tether_on_disconnect"
        private const val KEY_RESTORE_WIFI_ON_DISCONNECT = "restore_wifi_on_disconnect"
        private const val KEY_DISCONNECT_GRACE_SEC = "disconnect_grace_sec"
        private const val KEY_A11Y_STYLE = "accessibility_style"
        private const val KEY_ALLOW_QS_ON_LOCK_SCREEN = "allow_qs_on_lock_screen"
        private const val KEY_RETURN_HOME_AFTER_A11Y = "return_home_after_a11y"
        private const val KEY_DEFER_WHILE_LOCKED = "defer_while_locked"
        private const val KEY_CUSTOM_HOTSPOT_KEYWORDS = "custom_hotspot_keywords"
        private const val KEY_CUSTOM_WIFI_KEYWORDS = "custom_wifi_keywords"

        private const val KEY_SNAPSHOT_ACTIVE = "snapshot_active"
        private const val KEY_SNAPSHOT_WIFI_ENABLED = "snapshot_wifi_enabled"
        private const val KEY_SNAPSHOT_TRIGGERED_AT = "snapshot_triggered_at"
    }
}
