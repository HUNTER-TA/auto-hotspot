package com.btautotether.app.data

import com.btautotether.app.domain.AccessibilityOperationStyle
import com.btautotether.app.domain.ControlModePreference
import com.btautotether.app.domain.TetheringType

data class AppSettings(
    val monitoringEnabled: Boolean = true,
    val paused: Boolean = false,
    val targetDeviceAddresses: Set<String> = emptySet(),
    val modePreference: ControlModePreference = ControlModePreference.AUTO,
    val tetheringType: TetheringType = TetheringType.WIFI_HOTSPOT,

    // 接続時アクション
    val disableWifiOnConnect: Boolean = true,
    val enableTetheringOnConnect: Boolean = true,
    val connectDebounceSec: Int = 2,
    val wifiToTetherDelayMs: Long = 800L,

    // 切断時アクション
    val disableTetheringOnDisconnect: Boolean = true,
    val restoreWifiOnDisconnect: Boolean = true,
    val disconnectGraceSec: Int = 15,

    // 非Root（ユーザー補助）詳細設定
    val accessibilityStyle: AccessibilityOperationStyle = AccessibilityOperationStyle.SETTINGS_SCREEN,
    val allowQuickSettingsOnLockScreen: Boolean = true,
    val returnHomeAfterAccessibility: Boolean = true,
    val deferWhileKeyguardLocked: Boolean = true,
    val customHotspotKeywords: String = "",
    val customWifiKeywords: String = ""
) {
    fun normalizedTargets(): Set<String> =
        targetDeviceAddresses.map { it.trim().uppercase() }.filter { it.isNotEmpty() }.toSet()

    fun parsedHotspotKeywords(): List<String> =
        customHotspotKeywords.split(",", "、", "\n").map { it.trim() }.filter { it.isNotEmpty() }

    fun parsedWifiKeywords(): List<String> =
        customWifiKeywords.split(",", "、", "\n").map { it.trim() }.filter { it.isNotEmpty() }
}

/**
 * 接続直前の Wi-Fi 状態スナップショット（切断時の安全な復元用）
 */
data class WifiSnapshot(
    val active: Boolean = false,
    val wifiWasEnabledBeforeTrigger: Boolean = false,
    val triggeredAtEpochMs: Long = 0L
)
