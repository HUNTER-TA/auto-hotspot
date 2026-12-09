package com.btautotether.app

import android.app.Application
import com.btautotether.app.accessibility.AccessibilityControlBackend
import com.btautotether.app.data.AppSettings
import com.btautotether.app.data.LogRepository
import com.btautotether.app.data.SettingsRepository
import com.btautotether.app.data.WifiSnapshot
import com.btautotether.app.domain.ActionResult
import com.btautotether.app.domain.ControlBackendRouter
import com.btautotether.app.domain.DeviceStateInspector
import com.btautotether.app.domain.EnvironmentCapabilities
import com.btautotether.app.domain.ResolvedBackendType
import com.btautotether.app.domain.SequenceExecutionResult
import com.btautotether.app.domain.StateMachineHost
import com.btautotether.app.domain.TetherStateMachine
import com.btautotether.app.root.RootControlBackend
import com.btautotether.app.root.RootShell
import com.btautotether.app.service.NotificationControlBackend
import com.btautotether.app.service.NotificationHelper
import com.btautotether.app.shizuku.ShizukuControlBackend
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class BTAutoTetherApp : Application() {

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    lateinit var settingsRepository: SettingsRepository
        private set
    lateinit var logs: LogRepository
        private set
    lateinit var inspector: DeviceStateInspector
        private set
    lateinit var notificationHelper: NotificationHelper
        private set

    lateinit var rootShell: RootShell
        private set
    lateinit var rootBackend: RootControlBackend
        private set
    lateinit var shizukuBackend: ShizukuControlBackend
        private set
    lateinit var accessibilityBackend: AccessibilityControlBackend
        private set
    lateinit var notificationBackend: NotificationControlBackend
        private set
    lateinit var backendRouter: ControlBackendRouter
        private set
    lateinit var stateMachine: TetherStateMachine
        private set

    private val _capabilities = MutableStateFlow(EnvironmentCapabilities())
    val capabilities: StateFlow<EnvironmentCapabilities> = _capabilities.asStateFlow()

    @Volatile
    private var cachedRootAvailable: Boolean = false

    override fun onCreate() {
        super.onCreate()

        settingsRepository = SettingsRepository(this)
        logs = LogRepository()
        inspector = DeviceStateInspector(this)
        notificationHelper = NotificationHelper(this).apply { ensureChannels() }

        rootShell = RootShell()
        rootBackend = RootControlBackend(this, rootShell, logs)
        shizukuBackend = ShizukuControlBackend(logs)
        accessibilityBackend = AccessibilityControlBackend(settingsRepository, inspector, logs)
        notificationBackend = NotificationControlBackend(notificationHelper, logs)
        backendRouter = ControlBackendRouter(
            rootBackend = rootBackend,
            shizukuBackend = shizukuBackend,
            accessibilityBackend = accessibilityBackend,
            notificationBackend = notificationBackend,
            log = { msg -> logs.info("Router", msg) }
        )

        stateMachine = TetherStateMachine(
            scope = appScope,
            host = createStateMachineHost()
        )

        appScope.launch {
            refreshCapabilities(checkRoot = true)
        }
    }

    suspend fun refreshCapabilities(checkRoot: Boolean = false): EnvironmentCapabilities {
        if (checkRoot) {
            cachedRootAvailable = rootShell.isRootAvailable()
        }
        val caps = EnvironmentCapabilities(
            rootAvailable = cachedRootAvailable,
            shizukuRunning = shizukuBackend.isShizukuRunning(),
            shizukuPermissionGranted = shizukuBackend.hasShizukuPermission(),
            accessibilityServiceEnabled = accessibilityBackend.isServiceEnabled()
        )
        _capabilities.value = caps
        stateMachine.refreshEnvironmentState()
        return caps
    }

    fun currentResolvedBackend(): ResolvedBackendType {
        val caps = _capabilities.value.copy(
            shizukuRunning = shizukuBackend.isShizukuRunning(),
            shizukuPermissionGranted = shizukuBackend.hasShizukuPermission(),
            accessibilityServiceEnabled = accessibilityBackend.isServiceEnabled()
        )
        _capabilities.value = caps
        return backendRouter.resolveBackendType(settingsRepository.current().modePreference, caps)
    }

    private fun createStateMachineHost(): StateMachineHost = object : StateMachineHost {
        override fun currentSettings(): AppSettings = settingsRepository.current()
        override fun loadSnapshot(): WifiSnapshot = settingsRepository.wifiSnapshot.value
        override fun saveSnapshot(snapshot: WifiSnapshot) = settingsRepository.saveWifiSnapshot(snapshot)
        override fun clearSnapshot() = settingsRepository.clearWifiSnapshot()
        override fun isWifiEnabled(): Boolean = inspector.isWifiEnabled()
        override fun isTetheringEnabled(): Boolean =
            inspector.isTetheringEnabled(settingsRepository.current().tetheringType)
        override fun isKeyguardLocked(): Boolean = inspector.isKeyguardLocked()

        override fun resolveBackendType(): ResolvedBackendType = currentResolvedBackend()

        override fun requiresUnlockedScreen(disableWifi: Boolean, toggleTethering: Boolean): Boolean {
            // ロック画面クイック設定自動実行が有効な場合は、事前ブロックせずバックエンドに試行させる
            // （OS側でPIN/指紋を求められて失敗した場合のみ DeferredUntilUnlock でロック解除待ちへフォールバック）
            if (settingsRepository.current().allowQuickSettingsOnLockScreen) {
                return false
            }
            val resolved = resolveBackendType()
            val caps = _capabilities.value
            val backend = backendRouter.backendFor(resolved)
            val wifiNeedsUnlock = disableWifi && backend.requiresUnlockedScreenForWifi()
            val tetherNeedsUnlock = toggleTethering && (
                backend.requiresUnlockedScreenForTethering() ||
                    // Shizuku ハイブリッドでテザリングがユーザー補助フォールバックになる場合を考慮
                    (resolved == ResolvedBackendType.SHIZUKU_HYBRID &&
                        !caps.rootAvailable &&
                        caps.accessibilityServiceEnabled)
                )
            return wifiNeedsUnlock || tetherNeedsUnlock
        }

        override suspend fun executeConnectSequence(
            disableWifi: Boolean,
            enableTethering: Boolean,
            wifiToTetherDelayMs: Long
        ): SequenceExecutionResult {
            val caps = refreshCapabilities(checkRoot = false)
            val currentSettings = settingsRepository.current()
            val pref = currentSettings.modePreference
            val tetherType = currentSettings.tetheringType

            var usedBackend = backendRouter.resolveBackendType(pref, caps)

            // ユーザー補助 + クイック設定（またはロック画面）の場合は1回のパネル展開で連続完結
            if (usedBackend == ResolvedBackendType.ACCESSIBILITY &&
                accessibilityBackend.shouldUseQuickSettingsBatch(tetherType)
            ) {
                val (wifiRes, tetherRes) = accessibilityBackend.executeConnectQuickSettingsBatch(
                    disableWifi = disableWifi,
                    enableTethering = enableTethering,
                    wifiToTetherDelayMs = wifiToTetherDelayMs
                )
                val deferred = wifiRes is ActionResult.DeferredUntilUnlock ||
                    tetherRes is ActionResult.DeferredUntilUnlock
                return SequenceExecutionResult(
                    wifiResult = wifiRes,
                    tetheringResult = tetherRes,
                    usedBackend = ResolvedBackendType.ACCESSIBILITY,
                    deferredUntilUnlock = deferred
                )
            }

            var wifiRes: ActionResult? = null
            var tetherRes: ActionResult? = null

            if (disableWifi) {
                val (backend, res) = backendRouter.setWifiEnabled(false, pref, caps)
                usedBackend = backend
                wifiRes = res
                if (res is ActionResult.DeferredUntilUnlock) {
                    return SequenceExecutionResult(
                        wifiResult = wifiRes,
                        tetheringResult = null,
                        usedBackend = usedBackend,
                        deferredUntilUnlock = true
                    )
                }
            }

            if (disableWifi && enableTethering && wifiToTetherDelayMs > 0L) {
                delay(wifiToTetherDelayMs)
            }

            if (enableTethering) {
                val (backend, res) = backendRouter.setTetheringEnabled(tetherType, true, pref, caps)
                usedBackend = backend
                tetherRes = res
                if (res is ActionResult.DeferredUntilUnlock) {
                    return SequenceExecutionResult(
                        wifiResult = wifiRes,
                        tetheringResult = tetherRes,
                        usedBackend = usedBackend,
                        deferredUntilUnlock = true
                    )
                }
            }

            // Pixel 9a は STA+AP 同時動作対応のため、テザリング起動後に Wi-Fi が残っていれば再無効化を試行
            if (disableWifi && enableTethering && tetherRes is ActionResult.Success) {
                delay(500L)
                if (inspector.isWifiEnabled()) {
                    logs.warn("ConnectSeq", "テザリング開始後もWi-FiがONのまま残っているため再無効化を実行します")
                    val (_, retryWifi) = backendRouter.setWifiEnabled(false, pref, caps)
                    wifiRes = retryWifi
                }
            }

            return SequenceExecutionResult(
                wifiResult = wifiRes,
                tetheringResult = tetherRes,
                usedBackend = usedBackend,
                deferredUntilUnlock = false
            )
        }

        override suspend fun executeDisconnectSequence(
            disableTethering: Boolean,
            restoreWifi: Boolean
        ): SequenceExecutionResult {
            val caps = refreshCapabilities(checkRoot = false)
            val currentSettings = settingsRepository.current()
            val pref = currentSettings.modePreference
            val tetherType = currentSettings.tetheringType

            var usedBackend = backendRouter.resolveBackendType(pref, caps)

            // ユーザー補助 + クイック設定（またはロック画面）の場合は1回のパネル展開で連続完結
            if (usedBackend == ResolvedBackendType.ACCESSIBILITY &&
                accessibilityBackend.shouldUseQuickSettingsBatch(tetherType)
            ) {
                val (wifiRes, tetherRes) = accessibilityBackend.executeDisconnectQuickSettingsBatch(
                    disableTethering = disableTethering,
                    restoreWifi = restoreWifi
                )
                val deferred = wifiRes is ActionResult.DeferredUntilUnlock ||
                    tetherRes is ActionResult.DeferredUntilUnlock
                return SequenceExecutionResult(
                    wifiResult = wifiRes,
                    tetheringResult = tetherRes,
                    usedBackend = ResolvedBackendType.ACCESSIBILITY,
                    deferredUntilUnlock = deferred
                )
            }

            var tetherRes: ActionResult? = null
            var wifiRes: ActionResult? = null

            if (disableTethering) {
                val (backend, res) = backendRouter.setTetheringEnabled(tetherType, false, pref, caps)
                usedBackend = backend
                tetherRes = res
                if (res is ActionResult.DeferredUntilUnlock) {
                    return SequenceExecutionResult(
                        wifiResult = null,
                        tetheringResult = tetherRes,
                        usedBackend = usedBackend,
                        deferredUntilUnlock = true
                    )
                }
            }

            if (disableTethering && restoreWifi) {
                delay(600L)
            }

            if (restoreWifi) {
                val (backend, res) = backendRouter.setWifiEnabled(true, pref, caps)
                usedBackend = backend
                wifiRes = res
                if (res is ActionResult.DeferredUntilUnlock) {
                    return SequenceExecutionResult(
                        wifiResult = wifiRes,
                        tetheringResult = tetherRes,
                        usedBackend = usedBackend,
                        deferredUntilUnlock = true
                    )
                }
            }

            return SequenceExecutionResult(
                wifiResult = wifiRes,
                tetheringResult = tetherRes,
                usedBackend = usedBackend,
                deferredUntilUnlock = false
            )
        }

        override fun logInfo(tag: String, message: String) = logs.info(tag, message)
        override fun logWarn(tag: String, message: String) = logs.warn(tag, message)
        override fun logError(tag: String, message: String) = logs.error(tag, message)
    }
}
