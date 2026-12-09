package com.btautotether.app.domain

data class EnvironmentCapabilities(
    val rootAvailable: Boolean = false,
    val shizukuRunning: Boolean = false,
    val shizukuPermissionGranted: Boolean = false,
    val accessibilityServiceEnabled: Boolean = false
) {
    val shizukuReady: Boolean get() = shizukuRunning && shizukuPermissionGranted
}

sealed class ActionResult {
    data class Success(val detail: String = "") : ActionResult()
    data class DeferredUntilUnlock(val reason: String) : ActionResult()
    data class Failed(val reason: String, val permissionDenied: Boolean = false) : ActionResult()
}

data class SequenceExecutionResult(
    val wifiResult: ActionResult?,
    val tetheringResult: ActionResult?,
    val usedBackend: ResolvedBackendType,
    val deferredUntilUnlock: Boolean = false
) {
    val isOverallSuccess: Boolean
        get() {
            val wifiOk = wifiResult == null || wifiResult is ActionResult.Success
            val tetherOk = tetheringResult == null || tetheringResult is ActionResult.Success
            return !deferredUntilUnlock && wifiOk && tetherOk
        }
}

interface ControlBackend {
    val backendType: ResolvedBackendType
    fun requiresUnlockedScreenForWifi(): Boolean
    fun requiresUnlockedScreenForTethering(): Boolean
    suspend fun setWifiEnabled(enabled: Boolean): ActionResult
    suspend fun setTetheringEnabled(type: TetheringType, enabled: Boolean): ActionResult
}

/**
 * 端末環境とユーザー設定から最適な制御バックエンドを決定・実行するルーター
 */
class ControlBackendRouter(
    private val rootBackend: ControlBackend,
    private val shizukuBackend: ControlBackend,
    private val accessibilityBackend: ControlBackend,
    private val notificationBackend: ControlBackend,
    private val log: (String) -> Unit = {}
) {

    fun resolveBackendType(
        preference: ControlModePreference,
        capabilities: EnvironmentCapabilities
    ): ResolvedBackendType {
        return when (preference) {
            ControlModePreference.AUTO -> when {
                capabilities.rootAvailable -> ResolvedBackendType.ROOT
                capabilities.shizukuReady -> ResolvedBackendType.SHIZUKU_HYBRID
                capabilities.accessibilityServiceEnabled -> ResolvedBackendType.ACCESSIBILITY
                else -> ResolvedBackendType.NOTIFICATION_ONLY
            }

            ControlModePreference.ROOT -> {
                if (capabilities.rootAvailable) ResolvedBackendType.ROOT
                else ResolvedBackendType.NOTIFICATION_ONLY
            }

            ControlModePreference.SHIZUKU_HYBRID -> when {
                capabilities.shizukuReady -> ResolvedBackendType.SHIZUKU_HYBRID
                capabilities.accessibilityServiceEnabled -> ResolvedBackendType.ACCESSIBILITY
                else -> ResolvedBackendType.NOTIFICATION_ONLY
            }

            ControlModePreference.ACCESSIBILITY -> {
                if (capabilities.accessibilityServiceEnabled) ResolvedBackendType.ACCESSIBILITY
                else ResolvedBackendType.NOTIFICATION_ONLY
            }
        }
    }

    fun backendFor(type: ResolvedBackendType): ControlBackend = when (type) {
        ResolvedBackendType.ROOT -> rootBackend
        ResolvedBackendType.SHIZUKU_HYBRID -> shizukuBackend
        ResolvedBackendType.ACCESSIBILITY -> accessibilityBackend
        ResolvedBackendType.NOTIFICATION_ONLY -> notificationBackend
    }

    suspend fun setWifiEnabled(
        enabled: Boolean,
        preference: ControlModePreference,
        capabilities: EnvironmentCapabilities
    ): Pair<ResolvedBackendType, ActionResult> {
        val resolved = resolveBackendType(preference, capabilities)
        val primary = backendFor(resolved)
        val result = primary.setWifiEnabled(enabled)
        if (result is ActionResult.Success || result is ActionResult.DeferredUntilUnlock) {
            return resolved to result
        }

        // Shizuku で失敗し、ユーザー補助が使える場合は自動フォールバック
        if (resolved == ResolvedBackendType.SHIZUKU_HYBRID && capabilities.accessibilityServiceEnabled) {
            log("ShizukuでのWi-Fi制御に失敗 (${(result as ActionResult.Failed).reason}) -> ユーザー補助へフォールバック")
            val fallback = accessibilityBackend.setWifiEnabled(enabled)
            return ResolvedBackendType.ACCESSIBILITY to fallback
        }

        return resolved to result
    }

    suspend fun setTetheringEnabled(
        type: TetheringType,
        enabled: Boolean,
        preference: ControlModePreference,
        capabilities: EnvironmentCapabilities
    ): Pair<ResolvedBackendType, ActionResult> {
        val resolved = resolveBackendType(preference, capabilities)
        val primary = backendFor(resolved)
        val result = primary.setTetheringEnabled(type, enabled)
        if (result is ActionResult.Success || result is ActionResult.DeferredUntilUnlock) {
            return resolved to result
        }

        // Shizuku (UID 2000) は Android 15/16 で TETHER_PRIVILEGED が拒否される場合があるため、
        // ユーザー補助が有効ならシームレスにフォールバックする
        if (resolved == ResolvedBackendType.SHIZUKU_HYBRID && capabilities.accessibilityServiceEnabled) {
            log("Shizukuでの${type.shortLabel}制御が制限されたためユーザー補助へフォールバック (${(result as ActionResult.Failed).reason})")
            val fallback = accessibilityBackend.setTetheringEnabled(type, enabled)
            return ResolvedBackendType.ACCESSIBILITY to fallback
        }

        // それ以外で失敗した場合は通知フォールバックを提示（ただし通知自体でない場合）
        if (resolved != ResolvedBackendType.NOTIFICATION_ONLY) {
            log("${type.shortLabel}制御失敗 (${(result as ActionResult.Failed).reason}) -> 補助通知を表示")
            notificationBackend.setTetheringEnabled(type, enabled)
        }
        return resolved to result
    }
}
