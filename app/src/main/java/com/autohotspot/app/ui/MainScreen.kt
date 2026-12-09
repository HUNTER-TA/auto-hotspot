package com.autohotspot.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.autohotspot.app.BuildConfig
import com.autohotspot.app.data.AppSettings
import com.autohotspot.app.data.LogEntry
import com.autohotspot.app.domain.BondedBluetoothDeviceInfo
import com.autohotspot.app.domain.EnvironmentCapabilities
import com.autohotspot.app.domain.TetherRuntimeState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    settings: AppSettings,
    runtimeState: TetherRuntimeState,
    capabilities: EnvironmentCapabilities,
    serviceRunning: Boolean,
    wifiEnabled: Boolean,
    tetheringEnabled: Boolean,
    hasBluetoothPermission: Boolean,
    hasNotificationPermission: Boolean,
    isIgnoringBatteryOptimizations: Boolean,
    bondedDevices: List<BondedBluetoothDeviceInfo>,
    logs: List<LogEntry>,
    onToggleMonitoring: (Boolean) -> Unit,
    onTogglePause: (Boolean) -> Unit,
    onManualConnectTest: () -> Unit,
    onManualDisconnectTest: () -> Unit,
    onToggleTargetDevice: (String) -> Unit,
    onRefreshDevices: () -> Unit,
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit,
    onRequestBluetoothPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onRequestBatteryOptimizationExemption: () -> Unit,
    onRecheckRoot: () -> Unit,
    onRequestShizukuPermission: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenSecuritySettings: () -> Unit,
    onCopyLogs: () -> Unit,
    onClearLogs: () -> Unit
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }

    val tabs = listOf(
        Triple("ホーム", Icons.Default.Home, 0),
        Triple("Bluetooth", Icons.Default.Bluetooth, 1),
        Triple("設定", Icons.Default.Tune, 2),
        Triple("診断・ログ", Icons.Default.Build, 3)
    )

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text("AutoHotspot")
                },
                actions = {
                    AssistChip(
                        onClick = { selectedTab = 3 },
                        label = { Text("v${BuildConfig.VERSION_NAME}") },
                        modifier = Modifier.padding(end = 12.dp)
                    )
                }
            )
        },
        bottomBar = {
            NavigationBar {
                tabs.forEach { (label, icon, index) ->
                    NavigationBarItem(
                        selected = selectedTab == index,
                        onClick = { selectedTab = index },
                        icon = { Icon(icon, contentDescription = label) },
                        label = { Text(label) }
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(modifier = Modifier.padding(innerPadding)) {
            when (selectedTab) {
                0 -> HomeTab(
                    settings = settings,
                    runtimeState = runtimeState,
                    capabilities = capabilities,
                    serviceRunning = serviceRunning,
                    wifiEnabled = wifiEnabled,
                    tetheringEnabled = tetheringEnabled,
                    hasBluetoothPermission = hasBluetoothPermission,
                    onToggleMonitoring = onToggleMonitoring,
                    onTogglePause = onTogglePause,
                    onManualConnectTest = onManualConnectTest,
                    onManualDisconnectTest = onManualDisconnectTest,
                    onOpenBluetoothTab = { selectedTab = 1 },
                    onOpenDiagnosticsTab = { selectedTab = 3 }
                )

                1 -> BluetoothTab(
                    hasPermission = hasBluetoothPermission,
                    bondedDevices = bondedDevices,
                    selectedAddresses = settings.normalizedTargets(),
                    onRequestBluetoothPermission = onRequestBluetoothPermission,
                    onRefreshDevices = onRefreshDevices,
                    onToggleDevice = onToggleTargetDevice
                )

                2 -> SettingsTab(
                    settings = settings,
                    onUpdateSettings = onUpdateSettings
                )

                3 -> DiagnosticsTab(
                    hasBluetoothPermission = hasBluetoothPermission,
                    hasNotificationPermission = hasNotificationPermission,
                    isIgnoringBatteryOptimizations = isIgnoringBatteryOptimizations,
                    capabilities = capabilities,
                    logs = logs,
                    onRequestBluetoothPermission = onRequestBluetoothPermission,
                    onRequestNotificationPermission = onRequestNotificationPermission,
                    onRequestBatteryOptimizationExemption = onRequestBatteryOptimizationExemption,
                    onRecheckRoot = onRecheckRoot,
                    onRequestShizukuPermission = onRequestShizukuPermission,
                    onOpenAccessibilitySettings = onOpenAccessibilitySettings,
                    onOpenSecuritySettings = onOpenSecuritySettings,
                    onCopyLogs = onCopyLogs,
                    onClearLogs = onClearLogs
                )
            }
        }
    }
}
