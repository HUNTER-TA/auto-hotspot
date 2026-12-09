package com.btautotether.app.accessibility

import com.btautotether.app.data.LogRepository
import com.btautotether.app.data.SettingsRepository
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

    override fun requiresUnlockedScreenForWifi(): Boolean = true

    override fun requiresUnlockedScreenForTethering(): Boolean = true

    override suspend fun setWifiEnabled(enabled: Boolean): ActionResult {
        if (inspector.isWifiEnabled() == enabled) {
            logs.info(TAG, "Wi-Fiは既に ${if (enabled) "ON" else "OFF"} のため画面操作をスキップ")
            return ActionResult.Success("Wi-Fi既に目標状態")
        }

        val settings = settingsRepository.current()
        if (settings.deferWhileKeyguardLocked && inspector.isKeyguardLocked()) {
            return ActionResult.DeferredUntilUnlock("画面ロック中のためWi-Fi操作を保留")
        }

        val service = TetherAccessibilityService.instance
            ?: return ActionResult.Failed("ユーザー補助サービスが有効になっていません")

        logs.info(TAG, "ユーザー補助でWi-Fiを ${if (enabled) "ON" else "OFF"} に切替開始 (${settings.accessibilityStyle.displayName})")
        val result = service.performWifiToggle(
            desiredEnabled = enabled,
            style = settings.accessibilityStyle,
            customKeywords = settings.parsedWifiKeywords(),
            returnHomeAfter = settings.returnHomeAfterAccessibility,
            verifyState = { inspector.isWifiEnabled() }
        )
        logResult("Wi-Fi", result)
        return result
    }

    override suspend fun setWifiTetheringEnabled(enabled: Boolean): ActionResult {
        if (inspector.isWifiTetheringEnabled() == enabled) {
            logs.info(TAG, "テザリングは既に ${if (enabled) "ON" else "OFF"} のため画面操作をスキップ")
            return ActionResult.Success("テザリング既に目標状態")
        }

        val settings = settingsRepository.current()
        if (settings.deferWhileKeyguardLocked && inspector.isKeyguardLocked()) {
            return ActionResult.DeferredUntilUnlock("画面ロック中のためテザリング操作を保留")
        }

        val service = TetherAccessibilityService.instance
            ?: return ActionResult.Failed("ユーザー補助サービスが有効になっていません")

        logs.info(TAG, "ユーザー補助でテザリングを ${if (enabled) "ON" else "OFF"} に切替開始 (${settings.accessibilityStyle.displayName})")
        val result = service.performHotspotToggle(
            desiredEnabled = enabled,
            style = settings.accessibilityStyle,
            customKeywords = settings.parsedHotspotKeywords(),
            returnHomeAfter = settings.returnHomeAfterAccessibility,
            verifyState = { inspector.isWifiTetheringEnabled() }
        )
        logResult("テザリング", result)
        return result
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
