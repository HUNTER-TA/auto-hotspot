package com.btautotether.app.service

import com.btautotether.app.data.LogRepository
import com.btautotether.app.domain.ActionResult
import com.btautotether.app.domain.ControlBackend
import com.btautotether.app.domain.ResolvedBackendType
import com.btautotether.app.domain.TetheringType

class NotificationControlBackend(
    private val notificationHelper: NotificationHelper,
    private val logs: LogRepository
) : ControlBackend {

    override val backendType: ResolvedBackendType = ResolvedBackendType.NOTIFICATION_ONLY

    override fun requiresUnlockedScreenForWifi(): Boolean = false

    override fun requiresUnlockedScreenForTethering(): Boolean = false

    override suspend fun setWifiEnabled(enabled: Boolean): ActionResult {
        val label = if (enabled) "ON" else "OFF"
        notificationHelper.showManualFallbackNotification(
            title = "Wi-Fi を $label にしてください",
            message = "自動制御権限（Root / Shizuku / ユーザー補助）が未設定のため、タップして Wi-Fi 設定を開いてください。",
            openTetherSettings = false
        )
        logs.warn(TAG, "フォールバック通知を表示: Wi-Fi=$label")
        return ActionResult.Failed("自動制御権限未設定（通知を表示しました）")
    }

    override suspend fun setTetheringEnabled(type: TetheringType, enabled: Boolean): ActionResult {
        val label = if (enabled) "開始（ON）" else "停止（OFF）"
        notificationHelper.showManualFallbackNotification(
            title = "${type.displayName}を$label してください",
            message = "自動制御権限（Root / ユーザー補助）が未設定のため、タップしてテザリング設定を開いてください。",
            openTetherSettings = true
        )
        logs.warn(TAG, "フォールバック通知を表示: ${type.shortLabel}=$label")
        return ActionResult.Failed("自動制御権限未設定（通知を表示しました）")
    }

    companion object {
        private const val TAG = "NotifFallback"
    }
}
