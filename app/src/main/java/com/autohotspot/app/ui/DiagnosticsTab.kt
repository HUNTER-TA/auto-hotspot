package com.autohotspot.app.ui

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
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.autohotspot.app.BuildConfig
import com.autohotspot.app.data.LogEntry
import com.autohotspot.app.domain.EnvironmentCapabilities
import io.github.hunterta.updater.UpdateConfig
import io.github.hunterta.updater.ui.UpdateSectionCard
import io.github.hunterta.updater.ui.rememberAppUpdateController

@Composable
fun DiagnosticsTab(
    hasBluetoothPermission: Boolean,
    hasNotificationPermission: Boolean,
    isIgnoringBatteryOptimizations: Boolean,
    capabilities: EnvironmentCapabilities,
    logs: List<LogEntry>,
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
    val scrollState = rememberScrollState()
    val updateController = rememberAppUpdateController(
        config = UpdateConfig(
            owner = "HUNTER-TA",
            repo = "auto-hotspot",
            currentVersionName = BuildConfig.VERSION_NAME,
            currentVersionCode = BuildConfig.VERSION_CODE,
            apkAssetPrefix = "auto-hotspot",
            isPrivateRepo = false
        )
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 必須・推奨権限チェックリスト
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "共通権限チェックリスト",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                CheckItemRow(
                    title = "Bluetooth 接続権限（必須）",
                    statusText = if (hasBluetoothPermission) "許可済み" else "未許可",
                    ok = hasBluetoothPermission,
                    actionLabel = if (hasBluetoothPermission) null else "許可する",
                    onAction = onRequestBluetoothPermission
                )
                CheckItemRow(
                    title = "通知権限（推奨）",
                    statusText = if (hasNotificationPermission) "許可済み" else "未許可",
                    ok = hasNotificationPermission,
                    actionLabel = if (hasNotificationPermission) null else "許可する",
                    onAction = onRequestNotificationPermission
                )
                CheckItemRow(
                    title = "バッテリー最適化の除外（推奨）",
                    statusText = if (isIgnoringBatteryOptimizations) "除外済み（Doze耐性あり）" else "最適化有効（遅延の原因）",
                    ok = isIgnoringBatteryOptimizations,
                    actionLabel = if (isIgnoringBatteryOptimizations) null else "除外設定",
                    onAction = onRequestBatteryOptimizationExemption
                )
            }
        }

        // Root / 非Root 制御バックエンド診断
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "制御バックエンド診断（Root / 非Root）",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                CheckItemRow(
                    title = "Root 権限（su / Magisk / KernelSU）",
                    statusText = if (capabilities.rootAvailable) "利用可能（画面消灯のまま完全自動）" else "未検出（非Root端末）",
                    ok = capabilities.rootAvailable,
                    actionLabel = "再検出",
                    onAction = onRecheckRoot
                )
                HorizontalDivider()
                CheckItemRow(
                    title = "Shizuku（非Root 高速ハイブリッド）",
                    statusText = when {
                        capabilities.shizukuReady -> "接続・許可済み（Wi-Fi制御を完全バックグラウンド化）"
                        capabilities.shizukuRunning -> "起動中（権限未許可）"
                        else -> "未起動 / 未インストール（任意）"
                    },
                    ok = capabilities.shizukuReady,
                    actionLabel = if (capabilities.shizukuRunning && !capabilities.shizukuPermissionGranted) "許可要求" else null,
                    onAction = onRequestShizukuPermission
                )
                HorizontalDivider()
                CheckItemRow(
                    title = "ユーザー補助サービス（非Root 単体完結）",
                    statusText = if (capabilities.accessibilityServiceEnabled) "有効（自動トグル待機中）" else "無効",
                    ok = capabilities.accessibilityServiceEnabled,
                    actionLabel = "設定を開く",
                    onAction = onOpenAccessibilitySettings
                )
            }
        }

        // Pixel 9a 非Root 向け Extend Unlock ガイド
        Card(
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f)
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Info, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "非Root Pixel 9a で画面ロック中も自動化する設定ポイント",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                }
                Text(
                    text = "1. 【おすすめ】クイック設定パネルの 1 ページ目に「インターネット」と「アクセスポイント」のタイルを配置してください。画面ロック中でも自動でクイック設定を展開して切替を試行し、完了後にパネルを閉じます。\n\n" +
                        "2. OS のセキュリティ設定でロック中の切替が制限された場合は自動で「ロック解除待ち」へフォールバックし、解除直後に再実行します。\n\n" +
                        "3. 併用ヒント: 「設定 → セキュリティとプライバシー → その他のセキュリティとプライバシー → ロック解除延長（旧 Smart Lock）→ 信頼できるデバイス」に対象 Bluetooth を登録しておくと、接続中のロック解除維持もより快適になります。",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedButton(onClick = onOpenSecuritySettings) {
                    Text("セキュリティ設定を開く")
                }
            }
        }

        // アプリ情報・アプリ内アップデートカード
        UpdateSectionCard(controller = updateController)

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "アプリ情報",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "バージョン: v${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE})",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = "パッケージ: ${BuildConfig.APPLICATION_ID} / ビルド: ${BuildConfig.BUILD_TYPE}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // 実行ログビューア
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "実行ログ（最新 ${logs.size} 件）",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = onCopyLogs) {
                            Icon(Icons.Default.ContentCopy, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text("コピー")
                        }
                        OutlinedButton(onClick = onClearLogs) {
                            Icon(Icons.Default.DeleteOutline, contentDescription = null)
                        }
                    }
                }

                if (logs.isEmpty()) {
                    Text(
                        text = "まだログはありません。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        logs.asReversed().take(80).forEach { entry ->
                            Text(
                                text = entry.formattedLine(),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                lineHeight = 14.sp
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun CheckItemRow(
    title: String,
    statusText: String,
    ok: Boolean,
    actionLabel: String?,
    onAction: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            modifier = Modifier.weight(1f).padding(end = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (ok) Icons.Default.CheckCircle else Icons.Default.ErrorOutline,
                contentDescription = null,
                tint = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
            )
            Spacer(Modifier.width(10.dp))
            Column {
                Text(text = title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (actionLabel != null) {
            FilledTonalButton(onClick = onAction) {
                if (actionLabel == "再検出") {
                    Icon(Icons.Default.Refresh, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                }
                Text(actionLabel)
            }
        }
    }
}
