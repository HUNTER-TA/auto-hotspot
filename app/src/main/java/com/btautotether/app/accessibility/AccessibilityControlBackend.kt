package com.btautotether.app.accessibility

import com.btautotether.app.data.LogRepository
import com.btautotether.app.data.SettingsRepository
import com.btautotether.app.domain.AccessibilityOperationStyle
import com.btautotether.app.domain.ActionResult
import com.btautotether.app.domain.ControlBackend
import com.btautotether.app.domain.DeviceStateInspector
import com.btautotether.app.domain.ResolvedBackendType
import com.btautotether.app.domain.TetheringType

class AccessibilityControlBackend(
    private val settingsRepository: SettingsRepository,
    private val inspector: DeviceStateInspector,
    private val logs: LogRepository
) : ControlBackend {

    override val backendType: ResolvedBackendType = ResolvedBackendType.ACCESSIBILITY

    fun isServiceEnabled(): Boolean = TetherAccessibilityService.instance != null

    override fun requiresUnlockedScreenForWifi(): Boolean =
        !settingsRepository.current().allowQuickSettingsOnLockScreen

    override fun requiresUnlockedScreenForTethering(): Boolean =
        !settingsRepository.current().allowQuickSettingsOnLockScreen

    fun shouldUseQuickSettingsBatch(type: TetheringType): Boolean {
        if (type != TetheringType.WIFI_HOTSPOT) return false
        val settings = settingsRepository.current()
        val locked = inspector.isKeyguardLocked()
        return if (locked) {
            settings.allowQuickSettingsOnLockScreen
        } else {
            settings.accessibilityStyle == AccessibilityOperationStyle.QUICK_SETTINGS
        }
    }

    /**
     * 開始シーケンス（Wi-Fi 無効化 + Wi-Fi アクセスポイント開始）を
     * クイック設定パネル「1回展開」で連続完結させる。
     */
    suspend fun executeConnectQuickSettingsBatch(
        disableWifi: Boolean,
        enableTethering: Boolean,
        wifiToTetherDelayMs: Long
    ): Pair<ActionResult?, ActionResult?> {
        val settings = settingsRepository.current()
        val locked = inspector.isKeyguardLocked()
        val service = TetherAccessibilityService.instance
            ?: return (if (disableWifi) ActionResult.Failed("ユーザー補助サービスが有効になっていません") else null) to
                (if (enableTethering) ActionResult.Failed("ユーザー補助サービスが有効になっていません") else null)

        val steps = mutableListOf<QuickSettingsBatchStep>()
        var wifiIndex = -1
        var tetherIndex = -1
        if (disableWifi) {
            wifiIndex = steps.size
            steps += QuickSettingsBatchStep.ToggleWifi(
                desiredEnabled = false,
                verifyState = { inspector.isWifiEnabled() }
            )
        }
        if (enableTethering) {
            tetherIndex = steps.size
            steps += QuickSettingsBatchStep.ToggleHotspot(
                desiredEnabled = true,
                verifyState = { inspector.isWifiTetheringEnabled() }
            )
        }

        logs.info(
            TAG,
            "クイック設定1回完結バッチ開始 (Wi-Fi OFF=$disableWifi, AP ON=$enableTethering${if (locked) " / ロック画面" else ""})"
        )
        val rawResults = service.performQuickSettingsBatch(
            steps = steps,
            delayBetweenStepsMs = wifiToTetherDelayMs,
            customWifiKeywords = settings.parsedWifiKeywords(),
            customHotspotKeywords = settings.parsedHotspotKeywords(),
            isLockScreen = locked,
            returnHomeAfter = settings.returnHomeAfterAccessibility
        )

        val wifiRes = wifiIndex.takeIf { it >= 0 }?.let { rawResults[it] }?.let { wrapLockFallback(it, locked, settings.deferWhileKeyguardLocked, "Wi-Fi") }
        val tetherRes = tetherIndex.takeIf { it >= 0 }?.let { rawResults[it] }?.let { wrapLockFallback(it, locked, settings.deferWhileKeyguardLocked, "Wi-Fi AP") }
        wifiRes?.let { logResult("Wi-Fi", it) }
        tetherRes?.let { logResult("Wi-Fi AP", it) }
        return wifiRes to tetherRes
    }

    /**
     * 終了シーケンス（Wi-Fi アクセスポイント停止 + Wi-Fi 復元）を
     * クイック設定パネル「1回展開」で連続完結させる。
     */
    suspend fun executeDisconnectQuickSettingsBatch(
        disableTethering: Boolean,
        restoreWifi: Boolean
    ): Pair<ActionResult?, ActionResult?> {
        val settings = settingsRepository.current()
        val locked = inspector.isKeyguardLocked()
        val service = TetherAccessibilityService.instance
            ?: return (if (restoreWifi) ActionResult.Failed("ユーザー補助サービスが有効になっていません") else null) to
                (if (disableTethering) ActionResult.Failed("ユーザー補助サービスが有効になっていません") else null)

        val steps = mutableListOf<QuickSettingsBatchStep>()
        var tetherIndex = -1
        var wifiIndex = -1
        if (disableTethering) {
            tetherIndex = steps.size
            steps += QuickSettingsBatchStep.ToggleHotspot(
                desiredEnabled = false,
                verifyState = { inspector.isWifiTetheringEnabled() }
            )
        }
        if (restoreWifi) {
            wifiIndex = steps.size
            steps += QuickSettingsBatchStep.ToggleWifi(
                desiredEnabled = true,
                verifyState = { inspector.isWifiEnabled() }
            )
        }

        logs.info(
            TAG,
            "クイック設定1回完結バッチ終了復元 (AP OFF=$disableTethering, Wi-Fi ON=$restoreWifi${if (locked) " / ロック画面" else ""})"
        )
        val rawResults = service.performQuickSettingsBatch(
            steps = steps,
            delayBetweenStepsMs = 600L,
            customWifiKeywords = settings.parsedWifiKeywords(),
            customHotspotKeywords = settings.parsedHotspotKeywords(),
            isLockScreen = locked,
            returnHomeAfter = settings.returnHomeAfterAccessibility
        )

        val tetherRes = tetherIndex.takeIf { it >= 0 }?.let { rawResults[it] }?.let { wrapLockFallback(it, locked, settings.deferWhileKeyguardLocked, "Wi-Fi AP") }
        val wifiRes = wifiIndex.takeIf { it >= 0 }?.let { rawResults[it] }?.let { wrapLockFallback(it, locked, settings.deferWhileKeyguardLocked, "Wi-Fi") }
        tetherRes?.let { logResult("Wi-Fi AP", it) }
        wifiRes?.let { logResult("Wi-Fi", it) }
        return wifiRes to tetherRes
    }

    private fun wrapLockFallback(
        result: ActionResult,
        locked: Boolean,
        deferWhileLocked: Boolean,
        target: String
    ): ActionResult {
        return if (locked && result is ActionResult.Failed && deferWhileLocked) {
            logs.warn(TAG, "ロック画面からの${target}操作が完了できなかったためロック解除待ちへフォールバック (${result.reason})")
            ActionResult.DeferredUntilUnlock(result.reason)
        } else {
            result
        }
    }

    override suspend fun setWifiEnabled(enabled: Boolean): ActionResult {
        val settings = settingsRepository.current()
        val locked = inspector.isKeyguardLocked()
        val effectiveStyle = if (locked) {
            AccessibilityOperationStyle.QUICK_SETTINGS
        } else {
            settings.accessibilityStyle
        }

        // Android 16 の独立 Wi-Fi タイルは UI 上 OFF でも isWifiEnabled=true を返すことがあるため、
        // クイック設定で Wi-Fi ON へ戻す場合はタイル自身の ON/OFF 表示を確認する
        val canPreSkip = if (effectiveStyle == AccessibilityOperationStyle.QUICK_SETTINGS && enabled) {
            false
        } else {
            inspector.isWifiEnabled() == enabled
        }
        if (canPreSkip) {
            logs.info(TAG, "Wi-Fiは既に ${if (enabled) "ON" else "OFF"} のため画面操作をスキップ")
            return ActionResult.Success("Wi-Fi既に目標状態")
        }

        if (locked && !settings.allowQuickSettingsOnLockScreen) {
            return if (settings.deferWhileKeyguardLocked) {
                ActionResult.DeferredUntilUnlock("画面ロック中のためWi-Fi操作を保留")
            } else {
                ActionResult.Failed("画面ロック中のため設定画面を開けません")
            }
        }

        val service = TetherAccessibilityService.instance
            ?: return ActionResult.Failed("ユーザー補助サービスが有効になっていません")

        logs.info(
            TAG,
            "ユーザー補助でWi-Fiを ${if (enabled) "ON" else "OFF"} に切替開始 " +
                "(${effectiveStyle.displayName}${if (locked) " / ロック画面" else ""})"
        )
        val rawResult = service.performWifiToggle(
            desiredEnabled = enabled,
            style = effectiveStyle,
            customKeywords = settings.parsedWifiKeywords(),
            isLockScreen = locked,
            returnHomeAfter = settings.returnHomeAfterAccessibility,
            verifyState = { inspector.isWifiEnabled() }
        )

        val finalResult = if (locked && rawResult is ActionResult.Failed && settings.deferWhileKeyguardLocked) {
            logs.warn(TAG, "ロック画面からのWi-Fiクイック設定操作が完了できなかったためロック解除待ちへフォールバック (${rawResult.reason})")
            ActionResult.DeferredUntilUnlock(rawResult.reason)
        } else {
            rawResult
        }

        logResult("Wi-Fi", finalResult)
        return finalResult
    }

    override suspend fun setTetheringEnabled(type: TetheringType, enabled: Boolean): ActionResult {
        if (inspector.isTetheringEnabled(type) == enabled) {
            logs.info(TAG, "${type.shortLabel}は既に ${if (enabled) "ON" else "OFF"} のため画面操作をスキップ")
            return ActionResult.Success("${type.shortLabel}既に目標状態")
        }

        val settings = settingsRepository.current()
        val locked = inspector.isKeyguardLocked()
        val canUseQuickSettingsOnLock = settings.allowQuickSettingsOnLockScreen && type == TetheringType.WIFI_HOTSPOT
        if (locked && !canUseQuickSettingsOnLock) {
            return if (settings.deferWhileKeyguardLocked) {
                ActionResult.DeferredUntilUnlock("画面ロック中のため${type.shortLabel}操作を保留")
            } else {
                ActionResult.Failed("画面ロック中のため設定画面を開けません")
            }
        }

        val service = TetherAccessibilityService.instance
            ?: return ActionResult.Failed("ユーザー補助サービスが有効になっていません")

        val effectiveStyle = if (locked && type == TetheringType.WIFI_HOTSPOT) {
            AccessibilityOperationStyle.QUICK_SETTINGS
        } else {
            settings.accessibilityStyle
        }

        logs.info(
            TAG,
            "ユーザー補助で${type.shortLabel}を ${if (enabled) "ON" else "OFF"} に切替開始 " +
                "(${effectiveStyle.displayName}${if (locked) " / ロック画面" else ""})"
        )
        val rawResult = service.performTetheringToggle(
            tetheringType = type,
            desiredEnabled = enabled,
            style = effectiveStyle,
            customKeywords = settings.parsedHotspotKeywords(),
            isLockScreen = locked,
            returnHomeAfter = settings.returnHomeAfterAccessibility,
            verifyState = { inspector.isTetheringEnabled(type) }
        )

        val finalResult = if (locked && rawResult is ActionResult.Failed && settings.deferWhileKeyguardLocked) {
            logs.warn(TAG, "ロック画面からの${type.shortLabel}操作が完了できなかったためロック解除待ちへフォールバック (${rawResult.reason})")
            ActionResult.DeferredUntilUnlock(rawResult.reason)
        } else {
            rawResult
        }

        logResult(type.shortLabel, finalResult)
        return finalResult
    }

    private fun logResult(target: String, result: ActionResult) {
        when (result) {
            is ActionResult.Success -> logs.info(TAG, "ユーザー補助 $target 成功: ${result.detail}")
            is ActionResult.DeferredUntilUnlock -> logs.warn(TAG, "ユーザー補助 $target 保留: ${result.reason}")
            is ActionResult.Failed -> logs.error(TAG, "ユーザー補助 $target 失敗: ${result.reason}")
        }
    }

    companion object {
        private const val TAG = "A11yBackend"
    }
}
