package com.btautotether.app.root

import android.content.Context
import com.btautotether.app.data.LogRepository
import com.btautotether.app.domain.ActionResult
import com.btautotether.app.domain.ControlBackend
import com.btautotether.app.domain.ResolvedBackendType
import com.btautotether.app.domain.TetheringType

class RootControlBackend(
    private val context: Context,
    private val rootShell: RootShell,
    private val logs: LogRepository
) : ControlBackend {

    override val backendType: ResolvedBackendType = ResolvedBackendType.ROOT

    override fun requiresUnlockedScreenForWifi(): Boolean = false

    override fun requiresUnlockedScreenForTethering(): Boolean = false

    override suspend fun setWifiEnabled(enabled: Boolean): ActionResult {
        val stateArg = if (enabled) "enabled" else "disabled"
        val primary = rootShell.exec("cmd wifi set-wifi-enabled $stateArg")
        if (primary.isSuccess) {
            logs.info(TAG, "Root Wi-Fi ${if (enabled) "有効化" else "無効化"} 成功 (cmd wifi)")
            return ActionResult.Success("cmd wifi set-wifi-enabled $stateArg")
        }

        val fallbackArg = if (enabled) "enable" else "disable"
        logs.warn(TAG, "cmd wifi 失敗 (${primary.combinedOutput}) -> svc wifi へフォールバック")
        val fallback = rootShell.exec("svc wifi $fallbackArg")
        return if (fallback.isSuccess) {
            logs.info(TAG, "Root Wi-Fi ${if (enabled) "有効化" else "無効化"} 成功 (svc wifi)")
            ActionResult.Success("svc wifi $fallbackArg")
        } else {
            val reason = fallback.combinedOutput.ifEmpty { "exit=${fallback.exitCode}" }
            logs.error(TAG, "Root Wi-Fi 制御失敗: $reason")
            ActionResult.Failed(reason)
        }
    }

    override suspend fun setTetheringEnabled(type: TetheringType, enabled: Boolean): ActionResult {
        val apkPath = context.applicationInfo.sourceDir
        val actionArg = when (type) {
            TetheringType.WIFI_HOTSPOT -> if (enabled) "start-wifi" else "stop-wifi"
            TetheringType.BLUETOOTH -> if (enabled) "start-bt" else "stop-bt"
        }
        val helperClass = RootTetherHelper::class.java.name
        val appProcessCmd = "CLASSPATH=\"$apkPath\" app_process /system/bin $helperClass $actionArg"

        logs.info(TAG, "Root ${type.shortLabel}${if (enabled) "開始" else "停止"}を実行 (app_process ITetheringConnector)")
        val primary = rootShell.exec(appProcessCmd, timeoutSec = 15L)
        if (primary.isSuccess && primary.stdout.contains("OK:")) {
            logs.info(TAG, "Root ${type.shortLabel}${if (enabled) "開始" else "停止"} 成功 (${primary.stdout.trim()})")
            return ActionResult.Success(primary.stdout.trim())
        }

        logs.warn(TAG, "app_process 経由の${type.shortLabel}制御失敗 (${primary.combinedOutput}) -> cmd フォールバック試行")
        val code = type.tetheringManagerCode
        val subCmd = if (enabled) "start-tethering $code" else "stop-tethering $code"
        val cmdCandidates = listOf(
            "cmd connectivity tethering $subCmd",
            "cmd tethering $subCmd"
        )
        for (cmd in cmdCandidates) {
            val res = rootShell.exec(cmd, timeoutSec = 10L)
            if (res.isSuccess) {
                logs.info(TAG, "Root ${type.shortLabel}${if (enabled) "開始" else "停止"} 成功 ($cmd)")
                return ActionResult.Success(cmd)
            }
            logs.warn(TAG, "フォールバック失敗 ($cmd): ${res.combinedOutput}")
        }

        val reason = primary.combinedOutput.ifEmpty { "テザリングコマンド実行失敗" }
        logs.error(TAG, "Root ${type.shortLabel}制御に失敗しました: $reason")
        return ActionResult.Failed(reason)
    }

    companion object {
        private const val TAG = "RootBackend"
    }
}
