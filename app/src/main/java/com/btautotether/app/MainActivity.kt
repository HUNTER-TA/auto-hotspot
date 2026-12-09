package com.btautotether.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.btautotether.app.accessibility.TetherAccessibilityService
import com.btautotether.app.domain.BondedBluetoothDeviceInfo
import com.btautotether.app.service.TetherMonitorService
import com.btautotether.app.shizuku.ShizukuControlBackend
import com.btautotether.app.ui.MainScreen
import com.btautotether.app.ui.theme.BTAutoTetherTheme
import kotlinx.coroutines.launch
import rikka.shizuku.Shizuku

class MainActivity : ComponentActivity() {

    private lateinit var app: BTAutoTetherApp

    private var refreshTick by mutableLongStateOf(0L)
    private var bondedDevices by mutableStateOf<List<BondedBluetoothDeviceInfo>>(emptyList())

    private val bluetoothPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            app.logs.info("UI", "BLUETOOTH_CONNECT 権限が許可されました")
            if (app.settingsRepository.current().monitoringEnabled) {
                TetherMonitorService.start(this)
            }
        } else {
            app.logs.warn("UI", "BLUETOOTH_CONNECT 権限が拒否されました")
        }
        refreshUiState(checkRoot = false)
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        app.logs.info("UI", "POST_NOTIFICATIONS 権限: ${if (granted) "許可" else "拒否"}")
        refreshUiState(checkRoot = false)
    }

    private val shizukuPermissionListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == ShizukuControlBackend.REQUEST_CODE_SHIZUKU) {
                val granted = grantResult == PackageManager.PERMISSION_GRANTED
                app.logs.info("UI", "Shizuku 権限結果: ${if (granted) "許可" else "拒否"}")
                refreshUiState(checkRoot = false)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = application as BTAutoTetherApp

        runCatching { Shizuku.addRequestPermissionResultListener(shizukuPermissionListener) }

        setContent {
            BTAutoTetherTheme {
                val settings by app.settingsRepository.settings.collectAsState()
                val runtimeState by app.stateMachine.state.collectAsState()
                val capabilities by app.capabilities.collectAsState()
                val serviceRunning by TetherMonitorService.isRunning.collectAsState()
                val networkTick by TetherMonitorService.liveNetworkTick.collectAsState()
                val a11yConnected by TetherAccessibilityService.serviceConnected.collectAsState()
                val logs by app.logs.entries.collectAsState()

                LaunchedEffect(a11yConnected) {
                    app.refreshCapabilities(checkRoot = false)
                }

                // networkTick / refreshTick を参照して最新状態を再取得
                val ignoredTick = networkTick + refreshTick
                val wifiEnabled = ignoredTick.let { app.inspector.isWifiEnabled() }
                val tetheringEnabled = ignoredTick.let { app.inspector.isTetheringEnabled(settings.tetheringType) }
                val hasBtPermission = ignoredTick.let { app.inspector.hasBluetoothConnectPermission() }
                val hasNotifPermission = ignoredTick.let { hasNotificationPermission() }
                val ignoringBattery = ignoredTick.let { isIgnoringBatteryOptimizations() }

                MainScreen(
                    settings = settings,
                    runtimeState = runtimeState,
                    capabilities = capabilities,
                    serviceRunning = serviceRunning,
                    wifiEnabled = wifiEnabled,
                    tetheringEnabled = tetheringEnabled,
                    hasBluetoothPermission = hasBtPermission,
                    hasNotificationPermission = hasNotifPermission,
                    isIgnoringBatteryOptimizations = ignoringBattery,
                    bondedDevices = bondedDevices,
                    logs = logs,
                    onToggleMonitoring = { enable ->
                        app.settingsRepository.update { it.copy(monitoringEnabled = enable) }
                        if (enable) {
                            if (app.inspector.hasBluetoothConnectPermission()) {
                                TetherMonitorService.start(this)
                            } else {
                                bluetoothPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                            }
                        } else {
                            TetherMonitorService.stop(this)
                        }
                        refreshUiState(checkRoot = false)
                    },
                    onTogglePause = { pause ->
                        app.settingsRepository.update { it.copy(paused = pause) }
                        app.stateMachine.setPaused(pause)
                    },
                    onManualConnectTest = {
                        app.stateMachine.triggerManualConnect()
                    },
                    onManualDisconnectTest = {
                        app.stateMachine.triggerManualDisconnect()
                    },
                    onToggleTargetDevice = { addr ->
                        app.settingsRepository.toggleTargetDevice(addr)
                    },
                    onRefreshDevices = {
                        refreshUiState(checkRoot = false)
                    },
                    onUpdateSettings = { transform ->
                        app.settingsRepository.update(transform)
                        app.stateMachine.refreshEnvironmentState()
                    },
                    onRequestBluetoothPermission = {
                        bluetoothPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                    },
                    onRequestNotificationPermission = {
                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    },
                    onRequestBatteryOptimizationExemption = {
                        requestBatteryOptimizationExemption()
                    },
                    onRecheckRoot = {
                        refreshUiState(checkRoot = true)
                    },
                    onRequestShizukuPermission = {
                        app.shizukuBackend.requestPermission()
                    },
                    onOpenAccessibilitySettings = {
                        openSettingsActivity(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                    },
                    onOpenSecuritySettings = {
                        openSettingsActivity(Settings.ACTION_SECURITY_SETTINGS)
                    },
                    onCopyLogs = {
                        copyLogsToClipboard()
                    },
                    onClearLogs = {
                        app.logs.clear()
                    }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshUiState(checkRoot = false)
        if (app.settingsRepository.current().monitoringEnabled &&
            app.inspector.hasBluetoothConnectPermission() &&
            !TetherMonitorService.isRunning.value
        ) {
            TetherMonitorService.start(this)
        }
    }

    override fun onDestroy() {
        runCatching { Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener) }
        super.onDestroy()
    }

    private fun refreshUiState(checkRoot: Boolean) {
        lifecycleScope.launch {
            app.refreshCapabilities(checkRoot = checkRoot)
            val connectedFromSm = app.stateMachine.state.value.connectedTargetDevices.keys
            bondedDevices = app.inspector.getBondedBluetoothDevices(connectedFromSm)
            refreshTick = System.currentTimeMillis()
        }
    }

    private fun hasNotificationPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun isIgnoringBatteryOptimizations(): Boolean {
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    @SuppressLint("BatteryLife")
    private fun requestBatteryOptimizationExemption() {
        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:$packageName")
        }
        runCatching { startActivity(intent) }.onFailure {
            openSettingsActivity(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        }
    }

    private fun openSettingsActivity(action: String) {
        runCatching {
            startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure {
            Toast.makeText(this, "設定画面を開けませんでした", Toast.LENGTH_SHORT).show()
        }
    }

    private fun copyLogsToClipboard() {
        val text = app.logs.exportAsText()
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText("BTAutoTether Logs", text))
        Toast.makeText(this, "ログをクリップボードにコピーしました", Toast.LENGTH_SHORT).show()
    }
}
