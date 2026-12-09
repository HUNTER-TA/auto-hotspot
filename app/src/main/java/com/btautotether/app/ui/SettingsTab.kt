package com.btautotether.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.btautotether.app.data.AppSettings
import com.btautotether.app.domain.AccessibilityOperationStyle
import com.btautotether.app.domain.ControlModePreference
import com.btautotether.app.domain.TetheringType
import kotlin.math.roundToInt

@Composable
fun SettingsTab(
    settings: AppSettings,
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit
) {
    val scrollState = rememberScrollState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. 実行モード選択（Root / 非Root 対応）
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "制御モード（Root / 非Root 切替）",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                ControlModePreference.entries.forEach { mode ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onUpdateSettings { it.copy(modePreference = mode) } }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = settings.modePreference == mode,
                            onClick = { onUpdateSettings { it.copy(modePreference = mode) } }
                        )
                        Column(modifier = Modifier.padding(start = 8.dp)) {
                            Text(
                                text = mode.displayName,
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = mode.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        // 1.5 テザリング方式選択（Wi-Fi アクセスポイント / Bluetooth テザリング）
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "テザリング方式",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                TetheringType.entries.forEach { type ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onUpdateSettings { it.copy(tetheringType = type) } }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = settings.tetheringType == type,
                            onClick = { onUpdateSettings { it.copy(tetheringType = type) } }
                        )
                        Column(modifier = Modifier.padding(start = 8.dp)) {
                            Text(
                                text = type.displayName,
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = type.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        // 2. Bluetooth 接続時のアクション
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Bluetooth 接続時のアクション",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                SettingSwitchRow(
                    title = "Wi-Fi を自動無効化する",
                    subtitle = "Pixel 9a の STA+AP 同時動作で弱い Wi-Fi を掴み続けるのを防ぎます",
                    checked = settings.disableWifiOnConnect,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(disableWifiOnConnect = v) } }
                )
                SettingSwitchRow(
                    title = "${settings.tetheringType.shortLabel} を自動開始する",
                    subtitle = "接続検知後に選択中のテザリング方式（${settings.tetheringType.displayName}）を自動で有効化します",
                    checked = settings.enableTetheringOnConnect,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(enableTetheringOnConnect = v) } }
                )

                HorizontalDivider()

                Text(
                    text = "接続デバウンス時間: ${settings.connectDebounceSec} 秒",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                Slider(
                    value = settings.connectDebounceSec.toFloat(),
                    onValueChange = { v -> onUpdateSettings { it.copy(connectDebounceSec = v.roundToInt()) } },
                    valueRange = 0f..15f,
                    steps = 14
                )

                Text(
                    text = "Wi-Fi 無効化 → テザリング開始の待機: ${settings.wifiToTetherDelayMs} ms",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                Slider(
                    value = settings.wifiToTetherDelayMs.toFloat(),
                    onValueChange = { v ->
                        val snapped = (v / 200f).roundToInt() * 200L
                        onUpdateSettings { it.copy(wifiToTetherDelayMs = snapped) }
                    },
                    valueRange = 0f..3000f,
                    steps = 14
                )
            }
        }

        // 3. Bluetooth 切断時のアクション
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Bluetooth 切断時のアクション",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                SettingSwitchRow(
                    title = "テザリングを自動停止する",
                    subtitle = "対象 Bluetooth がすべて切断された後にホットスポットを OFF にします",
                    checked = settings.disableTetheringOnDisconnect,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(disableTetheringOnDisconnect = v) } }
                )
                SettingSwitchRow(
                    title = "Wi-Fi を元の状態へ復元する",
                    subtitle = "接続トリガー前に Wi-Fi が ON だった場合のみ自動で ON に戻します",
                    checked = settings.restoreWifiOnDisconnect,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(restoreWifiOnDisconnect = v) } }
                )

                HorizontalDivider()

                Text(
                    text = "切断猶予タイマー（再接続待ち）: ${settings.disconnectGraceSec} 秒",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = "エンジン再始動や一瞬の BT 切断で誤停止するのを防ぎます",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Slider(
                    value = settings.disconnectGraceSec.toFloat(),
                    onValueChange = { v ->
                        val snapped = (v / 5f).roundToInt() * 5
                        onUpdateSettings { it.copy(disconnectGraceSec = snapped) }
                    },
                    valueRange = 0f..120f,
                    steps = 23
                )
            }
        }

        // 4. 非Root（ユーザー補助）詳細設定
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "非Root（ユーザー補助）詳細設定",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )

                AccessibilityOperationStyle.entries.forEach { style ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onUpdateSettings { it.copy(accessibilityStyle = style) } }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = settings.accessibilityStyle == style,
                            onClick = { onUpdateSettings { it.copy(accessibilityStyle = style) } }
                        )
                        Column(modifier = Modifier.padding(start = 8.dp)) {
                            Text(
                                text = style.displayName,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = style.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                HorizontalDivider()

                SettingSwitchRow(
                    title = "ロック画面中はクイック設定で自動実行を試行（推奨）",
                    subtitle = "画面ロック中でもクイック設定パネルから直接切替を試みます（失敗時のみロック解除待ちへフォールバック）",
                    checked = settings.allowQuickSettingsOnLockScreen,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(allowQuickSettingsOnLockScreen = v) } }
                )

                SettingSwitchRow(
                    title = "操作完了後にホーム画面へ戻る",
                    subtitle = "設定画面を自動で閉じます",
                    checked = settings.returnHomeAfterAccessibility,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(returnHomeAfterAccessibility = v) } }
                )

                SettingSwitchRow(
                    title = "ロック解除が必要な場合は解除後に自動再実行",
                    subtitle = "ロック画面から操作できなかった場合、ロック解除した瞬間に保留中の切替を実行します",
                    checked = settings.deferWhileKeyguardLocked,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(deferWhileKeyguardLocked = v) } }
                )

                OutlinedTextField(
                    value = settings.customHotspotKeywords,
                    onValueChange = { v -> onUpdateSettings { it.copy(customHotspotKeywords = v) } },
                    label = { Text("テザリング検索カスタム語句（任意・カンマ区切り）") },
                    placeholder = { Text("例: アクセスポイント, Hotspot") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = settings.customWifiKeywords,
                    onValueChange = { v -> onUpdateSettings { it.copy(customWifiKeywords = v) } },
                    label = { Text("Wi-Fi検索カスタム語句（任意・カンマ区切り）") },
                    placeholder = { Text("例: Wi-Fi を使用, インターネット") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
