package com.btautotether.app.domain

import com.btautotether.app.data.AppSettings
import com.btautotether.app.data.WifiSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class TetherPhase(val label: String) {
    IDLE("待機中"),
    PAUSED("一時停止中"),
    CONNECT_DEBOUNCING("接続確認中"),
    EXECUTING("切替実行中"),
    ACTIVE("テザリング稼働中"),
    WAITING_UNLOCK("ロック解除待ち"),
    DISCONNECT_GRACE("切断猶予中")
}

enum class PendingOperation {
    CONNECT_TRIGGER,
    DISCONNECT_TRIGGER
}

data class TetherRuntimeState(
    val phase: TetherPhase = TetherPhase.IDLE,
    val connectedTargetDevices: Map<String, String> = emptyMap(), // address -> name
    val remainingCountdownSec: Int = 0,
    val pendingOperation: PendingOperation? = null,
    val lastActionSummary: String = "起動待機中",
    val lastUpdatedEpochMs: Long = 0L,
    val resolvedBackend: ResolvedBackendType = ResolvedBackendType.NOTIFICATION_ONLY
)

interface StateMachineHost {
    fun currentSettings(): AppSettings
    fun loadSnapshot(): WifiSnapshot
    fun saveSnapshot(snapshot: WifiSnapshot)
    fun clearSnapshot()
    fun isWifiEnabled(): Boolean
    fun isTetheringEnabled(): Boolean
    fun isKeyguardLocked(): Boolean
    fun resolveBackendType(): ResolvedBackendType
    fun requiresUnlockedScreen(disableWifi: Boolean, toggleTethering: Boolean): Boolean
    suspend fun executeConnectSequence(
        disableWifi: Boolean,
        enableTethering: Boolean,
        wifiToTetherDelayMs: Long
    ): SequenceExecutionResult

    suspend fun executeDisconnectSequence(
        disableTethering: Boolean,
        restoreWifi: Boolean
    ): SequenceExecutionResult

    fun nowEpochMs(): Long = System.currentTimeMillis()
    fun logInfo(tag: String, message: String)
    fun logWarn(tag: String, message: String)
    fun logError(tag: String, message: String)
}

/**
 * Bluetooth 接続/切断イベントに応じて Wi-Fi 無効化・テザリング開始/停止・元の状態への復元を
 * 決定論的に制御する状態遷移マシン。
 */
class TetherStateMachine(
    private val scope: CoroutineScope,
    private val host: StateMachineHost
) {
    private val _state = MutableStateFlow(
        TetherRuntimeState(
            phase = if (host.currentSettings().paused) TetherPhase.PAUSED else TetherPhase.IDLE,
            resolvedBackend = host.resolveBackendType(),
            lastUpdatedEpochMs = host.nowEpochMs()
        )
    )
    val state: StateFlow<TetherRuntimeState> = _state.asStateFlow()

    private var timerJob: Job? = null
    private var executionJob: Job? = null

    fun refreshEnvironmentState() {
        val settings = host.currentSettings()
        val backend = host.resolveBackendType()
        val current = _state.value
        val nextPhase = when {
            settings.paused -> TetherPhase.PAUSED
            current.phase == TetherPhase.PAUSED && !settings.paused -> {
                if (current.connectedTargetDevices.isNotEmpty()) TetherPhase.ACTIVE else TetherPhase.IDLE
            }
            else -> current.phase
        }
        _state.value = current.copy(
            phase = nextPhase,
            resolvedBackend = backend,
            lastUpdatedEpochMs = host.nowEpochMs()
        )
    }

    fun syncInitiallyConnectedDevices(connectedTargets: Map<String, String>) {
        val normalized = connectedTargets.mapKeys { it.key.trim().uppercase() }
        val settings = host.currentSettings()
        if (normalized.isEmpty()) return

        _state.value = _state.value.copy(
            connectedTargetDevices = normalized,
            resolvedBackend = host.resolveBackendType(),
            lastUpdatedEpochMs = host.nowEpochMs()
        )
        host.logInfo(TAG, "起動時同期: 対象Bluetooth接続済み (${normalized.values.joinToString()})")

        if (!settings.monitoringEnabled || settings.paused) return
        val needsWifiOff = settings.disableWifiOnConnect && host.isWifiEnabled()
        val needsTetherOn = settings.enableTetheringOnConnect && !host.isTetheringEnabled()
        if (needsWifiOff || needsTetherOn) {
            scheduleConnectTrigger(settings, immediate = true)
        } else {
            _state.value = _state.value.copy(
                phase = TetherPhase.ACTIVE,
                lastActionSummary = "既に接続・テザリング稼働中"
            )
        }
    }

    fun onBluetoothConnected(address: String, deviceName: String?) {
        val normalizedAddr = address.trim().uppercase()
        val settings = host.currentSettings()
        if (normalizedAddr !in settings.normalizedTargets()) {
            return
        }

        val label = deviceName?.takeIf { it.isNotBlank() } ?: normalizedAddr
        val updatedDevices = _state.value.connectedTargetDevices + (normalizedAddr to label)
        _state.value = _state.value.copy(
            connectedTargetDevices = updatedDevices,
            resolvedBackend = host.resolveBackendType(),
            lastUpdatedEpochMs = host.nowEpochMs()
        )

        if (!settings.monitoringEnabled || settings.paused) {
            host.logInfo(TAG, "対象BT接続 ($label) を検知しましたが、監視停止/一時停止中のためスキップ")
            return
        }

        // 切断猶予中だった場合はキャンセルしてアクティブ状態へ復帰
        if (_state.value.phase == TetherPhase.DISCONNECT_GRACE) {
            cancelTimers()
            host.logInfo(TAG, "切断猶予中に対象BT ($label) が再接続されたため停止をキャンセル")
            _state.value = _state.value.copy(
                phase = TetherPhase.ACTIVE,
                remainingCountdownSec = 0,
                pendingOperation = null,
                lastActionSummary = "再接続によりテザリング維持 ($label)",
                lastUpdatedEpochMs = host.nowEpochMs()
            )
            return
        }

        // 既に稼働中かつ目標状態を満たしているなら重複実行しない
        if (_state.value.phase == TetherPhase.ACTIVE &&
            (!settings.disableWifiOnConnect || !host.isWifiEnabled()) &&
            (!settings.enableTetheringOnConnect || host.isTetheringEnabled())
        ) {
            host.logInfo(TAG, "対象BT ($label) 追加接続: 既に目標状態のため維持")
            return
        }

        host.logInfo(TAG, "対象BT接続検知: $label ($normalizedAddr)")
        scheduleConnectTrigger(settings, immediate = false)
    }

    fun onBluetoothDisconnected(address: String, deviceName: String?) {
        val normalizedAddr = address.trim().uppercase()
        val currentDevices = _state.value.connectedTargetDevices
        if (normalizedAddr !in currentDevices) {
            return
        }

        val label = deviceName?.takeIf { it.isNotBlank() } ?: currentDevices[normalizedAddr] ?: normalizedAddr
        val remainingDevices = currentDevices - normalizedAddr
        _state.value = _state.value.copy(
            connectedTargetDevices = remainingDevices,
            lastUpdatedEpochMs = host.nowEpochMs()
        )

        val settings = host.currentSettings()
        if (remainingDevices.isNotEmpty()) {
            host.logInfo(TAG, "BT切断 ($label) 但し他の対象BTが接続中のため維持 (${remainingDevices.values.joinToString()})")
            return
        }

        // 接続デバウンス中やロック解除待ちだった場合はそのままキャンセルして待機へ
        if (_state.value.phase == TetherPhase.CONNECT_DEBOUNCING ||
            (_state.value.phase == TetherPhase.WAITING_UNLOCK &&
                _state.value.pendingOperation == PendingOperation.CONNECT_TRIGGER)
        ) {
            cancelTimers()
            host.logInfo(TAG, "接続確定前に対象BT ($label) が切断されたためトリガーをキャンセル")
            _state.value = _state.value.copy(
                phase = if (settings.paused) TetherPhase.PAUSED else TetherPhase.IDLE,
                remainingCountdownSec = 0,
                pendingOperation = null,
                lastActionSummary = "接続前切断によりキャンセル ($label)",
                lastUpdatedEpochMs = host.nowEpochMs()
            )
            return
        }

        if (!settings.monitoringEnabled || settings.paused) {
            host.logInfo(TAG, "対象BT切断 ($label): 監視停止/一時停止中のためスキップ")
            return
        }

        if (!settings.disableTetheringOnDisconnect && !settings.restoreWifiOnDisconnect) {
            host.logInfo(TAG, "対象BT切断 ($label): 切断時自動停止・復元がいずれもOFFのため待機へ移行")
            host.clearSnapshot()
            _state.value = _state.value.copy(
                phase = TetherPhase.IDLE,
                remainingCountdownSec = 0,
                pendingOperation = null,
                lastActionSummary = "BT切断 ($label) — 自動停止OFF",
                lastUpdatedEpochMs = host.nowEpochMs()
            )
            return
        }

        host.logInfo(TAG, "全対象BT切断 ($label): 猶予タイマー ${settings.disconnectGraceSec}秒 を開始")
        scheduleDisconnectTrigger(settings)
    }

    /**
     * 画面ロック解除イベント（ACTION_USER_PRESENT）で保留中の自動操作を即座に実行
     */
    fun onUserPresent() {
        val current = _state.value
        if (current.phase != TetherPhase.WAITING_UNLOCK) return
        val pending = current.pendingOperation ?: return
        val settings = host.currentSettings()
        if (!settings.monitoringEnabled || settings.paused) return

        host.logInfo(TAG, "ロック解除を検知: 保留中の操作 ($pending) を即時実行します")
        when (pending) {
            PendingOperation.CONNECT_TRIGGER -> {
                if (current.connectedTargetDevices.isNotEmpty()) {
                    executeConnectNow(settings)
                } else {
                    _state.value = current.copy(
                        phase = TetherPhase.IDLE,
                        pendingOperation = null,
                        lastActionSummary = "ロック解除時にはBT切断済みのためキャンセル"
                    )
                }
            }

            PendingOperation.DISCONNECT_TRIGGER -> {
                if (current.connectedTargetDevices.isEmpty()) {
                    executeDisconnectNow(settings)
                } else {
                    _state.value = current.copy(
                        phase = TetherPhase.ACTIVE,
                        pendingOperation = null,
                        lastActionSummary = "ロック解除時にはBT再接続済みのため維持"
                    )
                }
            }
        }
    }

    fun setPaused(paused: Boolean) {
        if (paused) {
            cancelTimers()
            _state.value = _state.value.copy(
                phase = TetherPhase.PAUSED,
                remainingCountdownSec = 0,
                pendingOperation = null,
                lastActionSummary = "ユーザー操作により一時停止中",
                lastUpdatedEpochMs = host.nowEpochMs()
            )
            host.logInfo(TAG, "自動制御を一時停止しました")
        } else {
            val nextPhase = if (_state.value.connectedTargetDevices.isNotEmpty()) {
                TetherPhase.ACTIVE
            } else {
                TetherPhase.IDLE
            }
            _state.value = _state.value.copy(
                phase = nextPhase,
                lastActionSummary = "自動制御を再開しました",
                lastUpdatedEpochMs = host.nowEpochMs()
            )
            host.logInfo(TAG, "自動制御を再開しました")
        }
    }

    /**
     * 手動テスト実行（ホーム画面のテストボタン用）
     */
    fun triggerManualConnect() {
        cancelTimers()
        val settings = host.currentSettings()
        host.logInfo(TAG, "手動テスト: Wi-Fi無効化 & テザリング開始を実行")
        executeConnectNow(settings)
    }

    fun triggerManualDisconnect() {
        cancelTimers()
        val settings = host.currentSettings()
        host.logInfo(TAG, "手動テスト: テザリング停止 & Wi-Fi復元を実行")
        executeDisconnectNow(settings, forceRestoreWifiIfSnapshotMissing = true)
    }

    fun shutdown() {
        cancelTimers()
        executionJob?.cancel()
        executionJob = null
    }

    private fun scheduleConnectTrigger(settings: AppSettings, immediate: Boolean) {
        cancelTimers()
        val waitSec = if (immediate) 0 else settings.connectDebounceSec.coerceAtLeast(0)
        if (waitSec == 0) {
            executeConnectNow(settings)
            return
        }

        timerJob = scope.launch {
            for (remaining in waitSec downTo 1) {
                _state.value = _state.value.copy(
                    phase = TetherPhase.CONNECT_DEBOUNCING,
                    remainingCountdownSec = remaining,
                    lastActionSummary = "接続確定まで ${remaining}秒...",
                    lastUpdatedEpochMs = host.nowEpochMs()
                )
                delay(1000L)
            }
            _state.value = _state.value.copy(remainingCountdownSec = 0)
            executeConnectNow(host.currentSettings())
        }
    }

    private fun scheduleDisconnectTrigger(settings: AppSettings) {
        cancelTimers()
        val waitSec = settings.disconnectGraceSec.coerceAtLeast(0)
        if (waitSec == 0) {
            executeDisconnectNow(settings)
            return
        }

        timerJob = scope.launch {
            for (remaining in waitSec downTo 1) {
                _state.value = _state.value.copy(
                    phase = TetherPhase.DISCONNECT_GRACE,
                    remainingCountdownSec = remaining,
                    lastActionSummary = "切断猶予中: ${remaining}秒後に停止・復元",
                    lastUpdatedEpochMs = host.nowEpochMs()
                )
                delay(1000L)
            }
            _state.value = _state.value.copy(remainingCountdownSec = 0)
            executeDisconnectNow(host.currentSettings())
        }
    }

    private fun executeConnectNow(settings: AppSettings) {
        executionJob?.cancel()
        executionJob = scope.launch {
            val needWifiOff = settings.disableWifiOnConnect
            val needTetherOn = settings.enableTetheringOnConnect
            if (!needWifiOff && !needTetherOn) {
                _state.value = _state.value.copy(
                    phase = TetherPhase.ACTIVE,
                    lastActionSummary = "接続検知（実行項目なし）",
                    lastUpdatedEpochMs = host.nowEpochMs()
                )
                return@launch
            }

            // ロック中かつユーザー補助など画面ロック解除が必要なモードなら保留
            if (settings.deferWhileKeyguardLocked &&
                host.isKeyguardLocked() &&
                host.requiresUnlockedScreen(disableWifi = needWifiOff, toggleTethering = needTetherOn)
            ) {
                host.logWarn(TAG, "画面ロック中のため、ロック解除待ちへ移行しました（解除直後に自動実行／「ロック解除延長」併用推奨）")
                _state.value = _state.value.copy(
                    phase = TetherPhase.WAITING_UNLOCK,
                    pendingOperation = PendingOperation.CONNECT_TRIGGER,
                    resolvedBackend = host.resolveBackendType(),
                    lastActionSummary = "画面ロック解除待ち（解除後に自動開始）",
                    lastUpdatedEpochMs = host.nowEpochMs()
                )
                return@launch
            }

            // 未保存の場合のみ接続前の Wi-Fi 状態をスナップショット保存
            val existingSnapshot = host.loadSnapshot()
            if (!existingSnapshot.active) {
                val wifiWasOn = host.isWifiEnabled()
                host.saveSnapshot(
                    WifiSnapshot(
                        active = true,
                        wifiWasEnabledBeforeTrigger = wifiWasOn,
                        triggeredAtEpochMs = host.nowEpochMs()
                    )
                )
                host.logInfo(TAG, "Wi-Fiスナップショット保存: 実行前Wi-Fi=${if (wifiWasOn) "ON" else "OFF"}")
            }

            _state.value = _state.value.copy(
                phase = TetherPhase.EXECUTING,
                pendingOperation = null,
                resolvedBackend = host.resolveBackendType(),
                lastActionSummary = "Wi-Fi無効化・テザリング開始を実行中...",
                lastUpdatedEpochMs = host.nowEpochMs()
            )

            val result = host.executeConnectSequence(
                disableWifi = needWifiOff,
                enableTethering = needTetherOn,
                wifiToTetherDelayMs = settings.wifiToTetherDelayMs
            )

            if (result.deferredUntilUnlock) {
                _state.value = _state.value.copy(
                    phase = TetherPhase.WAITING_UNLOCK,
                    pendingOperation = PendingOperation.CONNECT_TRIGGER,
                    resolvedBackend = result.usedBackend,
                    lastActionSummary = "画面ロック解除待ち（解除後に自動開始）",
                    lastUpdatedEpochMs = host.nowEpochMs()
                )
                return@launch
            }

            val summary = buildSummary("接続トリガー", result)
            if (result.isOverallSuccess) {
                host.logInfo(TAG, summary)
            } else {
                host.logWarn(TAG, summary)
            }
            _state.value = _state.value.copy(
                phase = TetherPhase.ACTIVE,
                resolvedBackend = result.usedBackend,
                lastActionSummary = summary,
                lastUpdatedEpochMs = host.nowEpochMs()
            )
        }
    }

    private fun executeDisconnectNow(
        settings: AppSettings,
        forceRestoreWifiIfSnapshotMissing: Boolean = false
    ) {
        executionJob?.cancel()
        executionJob = scope.launch {
            val snapshot = host.loadSnapshot()
            val shouldDisableTether = settings.disableTetheringOnDisconnect
            val shouldRestoreWifi = settings.restoreWifiOnDisconnect &&
                if (snapshot.active) snapshot.wifiWasEnabledBeforeTrigger else forceRestoreWifiIfSnapshotMissing

            host.logInfo(
                TAG,
                "切断シーケンス判定: tetherOff=$shouldDisableTether, restoreWifi=$shouldRestoreWifi " +
                    "(snapshotActive=${snapshot.active}, beforeWifiOn=${snapshot.wifiWasEnabledBeforeTrigger})"
            )

            if (!shouldDisableTether && !shouldRestoreWifi) {
                host.clearSnapshot()
                _state.value = _state.value.copy(
                    phase = TetherPhase.IDLE,
                    pendingOperation = null,
                    lastActionSummary = "BT切断: 復元対象なし（元のWi-Fi OFF）",
                    lastUpdatedEpochMs = host.nowEpochMs()
                )
                return@launch
            }

            if (settings.deferWhileKeyguardLocked &&
                host.isKeyguardLocked() &&
                host.requiresUnlockedScreen(disableWifi = shouldRestoreWifi, toggleTethering = shouldDisableTether)
            ) {
                host.logWarn(TAG, "切断時の停止/復元は画面ロック中のため、ロック解除待ちへ移行しました")
                _state.value = _state.value.copy(
                    phase = TetherPhase.WAITING_UNLOCK,
                    pendingOperation = PendingOperation.DISCONNECT_TRIGGER,
                    resolvedBackend = host.resolveBackendType(),
                    lastActionSummary = "ロック解除待ち（解除後にテザリング停止・Wi-Fi復元）",
                    lastUpdatedEpochMs = host.nowEpochMs()
                )
                return@launch
            }

            _state.value = _state.value.copy(
                phase = TetherPhase.EXECUTING,
                pendingOperation = null,
                resolvedBackend = host.resolveBackendType(),
                lastActionSummary = "テザリング停止・Wi-Fi復元を実行中...",
                lastUpdatedEpochMs = host.nowEpochMs()
            )

            val result = host.executeDisconnectSequence(
                disableTethering = shouldDisableTether,
                restoreWifi = shouldRestoreWifi
            )

            if (result.deferredUntilUnlock) {
                _state.value = _state.value.copy(
                    phase = TetherPhase.WAITING_UNLOCK,
                    pendingOperation = PendingOperation.DISCONNECT_TRIGGER,
                    resolvedBackend = result.usedBackend,
                    lastActionSummary = "ロック解除待ち（解除後に停止・復元）",
                    lastUpdatedEpochMs = host.nowEpochMs()
                )
                return@launch
            }

            host.clearSnapshot()
            val summary = buildSummary("切断復元", result)
            if (result.isOverallSuccess) {
                host.logInfo(TAG, summary)
            } else {
                host.logWarn(TAG, summary)
            }
            _state.value = _state.value.copy(
                phase = TetherPhase.IDLE,
                resolvedBackend = result.usedBackend,
                lastActionSummary = summary,
                lastUpdatedEpochMs = host.nowEpochMs()
            )
        }
    }

    private fun cancelTimers() {
        timerJob?.cancel()
        timerJob = null
    }

    private fun buildSummary(prefix: String, result: SequenceExecutionResult): String {
        val parts = mutableListOf<String>()
        result.wifiResult?.let {
            parts += when (it) {
                is ActionResult.Success -> "Wi-Fi:成功"
                is ActionResult.DeferredUntilUnlock -> "Wi-Fi:ロック解除待ち"
                is ActionResult.Failed -> "Wi-Fi:失敗(${it.reason})"
            }
        }
        result.tetheringResult?.let {
            parts += when (it) {
                is ActionResult.Success -> "テザリング:成功"
                is ActionResult.DeferredUntilUnlock -> "テザリング:ロック解除待ち"
                is ActionResult.Failed -> "テザリング:失敗(${it.reason})"
            }
        }
        return "$prefix [${result.usedBackend.shortLabel}] ${parts.joinToString(" / ")}"
    }

    companion object {
        private const val TAG = "StateMachine"
    }
}
