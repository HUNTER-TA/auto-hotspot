package com.btautotether.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BluetoothConnected
import androidx.compose.material.icons.filled.PauseCircle
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material.icons.filled.WifiTetheringOff
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.btautotether.app.data.AppSettings
import com.btautotether.app.domain.EnvironmentCapabilities
import com.btautotether.app.domain.ResolvedBackendType
import com.btautotether.app.domain.TetherPhase
import com.btautotether.app.domain.TetherRuntimeState

@Composable
fun HomeTab(
    settings: AppSettings,
    runtimeState: TetherRuntimeState,
    capabilities: EnvironmentCapabilities,
    serviceRunning: Boolean,
    wifiEnabled: Boolean,
    tetheringEnabled: Boolean,
    hasBluetoothPermission: Boolean,
    onToggleMonitoring: (Boolean) -> Unit,
    onTogglePause: (Boolean) -> Unit,
    onManualConnectTest: () -> Unit,
    onManualDisconnectTest: () -> Unit,
    onOpenBluetoothTab: () -> Unit,
    onOpenDiagnosticsTab: () -> Unit
) {
    val scrollState = rememberScrollState()
    val targetCount = settings.normalizedTargets().size

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // セットアップ不足の警告カード
        if (!hasBluetoothPermission || targetCount == 0 || runtimeState.resolvedBackend == ResolvedBackendType.NOTIFICATION_ONLY) {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onErrorContainer
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "初期セットアップが必要です",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                    if (!hasBluetoothPermission) {
                        Text(
                            "• Bluetooth 接続権限が未許可です（「診断・ログ」タブから許可してください）",
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    if (targetCount == 0) {
                        Text(
                            "• トリガー対象の Bluetooth デバイスが未選択です（「Bluetooth」タブで選択してください）",
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    if (runtimeState.resolvedBackend == ResolvedBackendType.NOTIFICATION_ONLY) {
                        Text(
                            "• 自動操作バックエンドが未設定です（Root許可・Shizuku許可・またはユーザー補助サービスを有効にしてください）",
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (targetCount == 0) {
                            FilledTonalButton(onClick = onOpenBluetoothTab) {
                                Text("Bluetooth選択へ")
                            }
                        }
                        if (!hasBluetoothPermission || runtimeState.resolvedBackend == ResolvedBackendType.NOTIFICATION_ONLY) {
                            FilledTonalButton(onClick = onOpenDiagnosticsTab) {
                                Text("権限セットアップへ")
                            }
                        }
                    }
                }
            }
        }

        // 現在の動作ステータスカード
        Card(
            colors = CardDefaults.cardColors(
                containerColor = when (runtimeState.phase) {
                    TetherPhase.ACTIVE -> MaterialTheme.colorScheme.primaryContainer
                    TetherPhase.PAUSED -> MaterialTheme.colorScheme.surfaceVariant
                    TetherPhase.WAITING_UNLOCK -> MaterialTheme.colorScheme.tertiaryContainer
                    else -> MaterialTheme.colorScheme.surfaceContainerHigh
                }
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "現在のステータス",
                            style = MaterialTheme.typography.labelMedium
                        )
                        Text(
                            text = buildString {
                                append(runtimeState.phase.label)
                                if (runtimeState.remainingCountdownSec > 0) {
                                    append(" (${runtimeState.remainingCountdownSec}秒)")
                                }
                            },
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    AssistChip(
                        onClick = onOpenDiagnosticsTab,
                        label = { Text(runtimeState.resolvedBackend.shortLabel) }
                    )
                }

                Text(
                    text = "実行エンジン: ${runtimeState.resolvedBackend.displayName}",
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    text = "最終結果: ${runtimeState.lastActionSummary}",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }

        // 監視・一時停止コントロールカード
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Bluetooth 常駐監視",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = if (serviceRunning) "サービス稼働中（登録対象: ${targetCount}台）" else "サービス停止中",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = settings.monitoringEnabled && serviceRunning,
                        onCheckedChange = onToggleMonitoring
                    )
                }

                HorizontalDivider()

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "自動切替を一時停止（ポーズ）",
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            text = "ON の間は BT 接続・切断が起きても切替を実行しません",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    FilledTonalButton(
                        onClick = { onTogglePause(!settings.paused) },
                        colors = if (settings.paused) {
                            ButtonDefaults.filledTonalButtonColors(
                                containerColor = MaterialTheme.colorScheme.tertiaryContainer
                            )
                        } else {
                            ButtonDefaults.filledTonalButtonColors()
                        }
                    ) {
                        Icon(
                            imageVector = if (settings.paused) Icons.Default.PlayArrow else Icons.Default.PauseCircle,
                            contentDescription = null
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(if (settings.paused) "再開" else "一時停止")
                    }
                }
            }
        }

        // デバイス状態カード（Wi-Fi / テザリング / 接続中BT）
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "端末リアルタイム状態",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    StatusBadgeTile(
                        modifier = Modifier.weight(1f),
                        icon = if (wifiEnabled) Icons.Default.Wifi else Icons.Default.WifiOff,
                        title = "Wi-Fi",
                        value = if (wifiEnabled) "ON" else "OFF",
                        highlighted = wifiEnabled
                    )
                    StatusBadgeTile(
                        modifier = Modifier.weight(1f),
                        icon = if (tetheringEnabled) Icons.Default.WifiTethering else Icons.Default.WifiTetheringOff,
                        title = settings.tetheringType.shortLabel,
                        value = if (tetheringEnabled) "稼働中" else "停止中",
                        highlighted = tetheringEnabled
                    )
                }

                HorizontalDivider()

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.BluetoothConnected,
                        contentDescription = null,
                        tint = if (runtimeState.connectedTargetDevices.isNotEmpty())
                            MaterialTheme.colorScheme.primary
                        else
                            MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (runtimeState.connectedTargetDevices.isEmpty()) {
                            "接続中の監視対象 Bluetooth: なし"
                        } else {
                            "接続中の対象 BT: ${runtimeState.connectedTargetDevices.values.joinToString(", ")}"
                        },
                        style = MaterialTheme.typography.bodyMedium
                    )
                }

                Text(
                    text = "環境検出: Root=${if (capabilities.rootAvailable) "利用可" else "未検出"} / " +
                        "Shizuku=${if (capabilities.shizukuReady) "許可済" else if (capabilities.shizukuRunning) "未許可" else "停止"} / " +
                        "ユーザー補助=${if (capabilities.accessibilityServiceEnabled) "有効" else "無効"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // 手動動作確認テストカード
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "手動テスト実行",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "Bluetooth 接続を待たずに、現在のバックエンド（${runtimeState.resolvedBackend.shortLabel}）で切替動作を確認できます。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onManualConnectTest,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.WifiTethering, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("開始テスト")
                    }
                    OutlinedButton(
                        onClick = onManualDisconnectTest,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.StopCircle, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("停止・復元")
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun StatusBadgeTile(
    modifier: Modifier = Modifier,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    value: String,
    highlighted: Boolean
) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(
            containerColor = if (highlighted)
                MaterialTheme.colorScheme.secondaryContainer
            else
                MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(imageVector = icon, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Column {
                Text(text = title, style = MaterialTheme.typography.labelSmall)
                Text(
                    text = value,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}
