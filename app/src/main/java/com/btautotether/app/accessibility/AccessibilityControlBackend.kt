package com.btautotether.app.accessibility

import com.btautotether.app.data.LogRepository
import com.btautotether.app.data.SettingsRepository
import com.btautotether.app.domain.AccessibilityOperationStyle
import com.btautotether.app.domain.ActionResult
import com.btautotether.app.domain.ControlBackend
import com.btautotether.app.domain.DeviceStateInspector
import com.btautotether.app.domain.ResolvedBackendType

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

    override suspend fun setWifiEnabled(enabled: Boolean): ActionResult {
        if (inspector.isWifiEnabled() == enabled) {
            logs.info(TAG, "Wi-Fiは既に ${if (enabled) "ON" else "OFF"} のため画面操作をスキップ")
            return ActionResult.Success("Wi-Fi既に目標状態")
        }

        val settings = settingsRepository.current()
        val locked = inspector.isKeyguardLocked()
        if (locked && !settings.allowQuickSettingsOnLockScreen) {
            return if (settings.deferWhileKeyguardLocked) {
                ActionResult.DeferredUntilUnlock("画面ロック中のためWi-Fi操作を保留")
            } else {
                ActionResult.Failed("画面ロック中のため設定画面を開けません")
            }
        }

        val service = TetherAccessibilityService.instance
            ?: return ActionResult.Failed("ユーザー補助サービスが有効になっていません")

        val effectiveStyle = if (locked) {
            AccessibilityOperationStyle.QUICK_SETTINGS
        } else {
            settings.accessibilityStyle
        }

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

    override suspend fun setWifiTetheringEnabled(enabled: Boolean): ActionResult {
        if (inspector.isWifiTetheringEnabled() == enabled) {
            logs.info(TAG, "テザリングは既に ${if (enabled) "ON" else "OFF"} のため画面操作をスキップ")
            return ActionResult.Success("テザリング既に目標状態")
        }

        val settings = settingsRepository.current()
        val locked = inspector.isKeyguardLocked()
        if (locked && !settings.allowQuickSettingsOnLockScreen) {
            return if (settings.deferWhileKeyguardLocked) {
                ActionResult.DeferredUntilUnlock("画面ロック中のためテザリング操作を保留")
            } else {
                ActionResult.Failed("画面ロック中のため設定画面を開けません")
            }
        }

        val service = TetherAccessibilityService.instance
            ?: return ActionResult.Failed("ユーザー補助サービスが有効になっていません")

        val effectiveStyle = if (locked) {
            AccessibilityOperationStyle.QUICK_SETTINGS
        } else {
            settings.accessibilityStyle
        }

        logs.info(
            TAG,
            "ユーザー補助でテザリングを ${if (enabled) "ON" else "OFF"} に切替開始 " +
                "(${effectiveStyle.displayName}${if (locked) " / ロック画面" else ""})"
        )
        val rawResult = service.performHotspotToggle(
            desiredEnabled = enabled,
            style = effectiveStyle,
            customKeywords = settings.parsedHotspotKeywords(),
            isLockScreen = locked,
            returnHomeAfter = settings.returnHomeAfterAccessibility,
            verifyState = { inspector.isWifiTetheringEnabled() }
        )

        val finalResult = if (locked && rawResult is ActionResult.Failed && settings.deferWhileKeyguardLocked) {
            logs.warn(TAG, "ロック画面からのテザリングクイック設定操作が完了できなかったためロック解除待ちへフォールバック (${rawResult.reason})")
            ActionResult.DeferredUntilUnlock(rawResult.reason)
        } else {
            rawResult
        }

        logResult("テザリング", finalResult)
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
