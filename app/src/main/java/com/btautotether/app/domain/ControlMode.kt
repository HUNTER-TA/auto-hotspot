package com.btautotether.app.domain

/**
 * ユーザーが設定画面で選択する制御モード優先設定
 */
enum class ControlModePreference(val displayName: String, val description: String) {
    AUTO(
        displayName = "自動判別（推奨）",
        description = "Root → Shizuku+ユーザー補助 → ユーザー補助 → 通知の順で最適な方式を自動選択"
    ),
    ROOT(
        displayName = "Root 強制",
        description = "Magisk / KernelSU 等の su 権限でバックグラウンド完全自動実行"
    ),
    SHIZUKU_HYBRID(
        displayName = "Shizuku + ユーザー補助",
        description = "非Root向け：Wi-Fi制御はShizukuで高速実行し、必要時のみユーザー補助へ連携"
    ),
    ACCESSIBILITY(
        displayName = "ユーザー補助のみ（単体完結）",
        description = "非Root向け：PC・Shizuku不要で画面トグルを安全に自動操作"
    )
}

/**
 * 現在の端末環境と設定から解決された実際の実行バックエンド種別
 */
enum class ResolvedBackendType(val displayName: String, val shortLabel: String) {
    ROOT("Root モード（完全バックグラウンド）", "Root"),
    SHIZUKU_HYBRID("非Root：Shizuku + ユーザー補助", "Shizuku+補助"),
    ACCESSIBILITY("非Root：ユーザー補助（単体完結）", "ユーザー補助"),
    NOTIFICATION_ONLY("フォールバック通知のみ（権限未設定）", "通知のみ")
}

/**
 * 非Root ユーザー補助サービスによる操作方式
 */
enum class AccessibilityOperationStyle(val displayName: String, val description: String) {
    SETTINGS_SCREEN(
        displayName = "設定画面を直接操作（推奨・安定）",
        description = "Wi-Fi設定・テザリング設定画面を開き、トグル状態を確認して安全に切替"
    ),
    QUICK_SETTINGS(
        displayName = "クイック設定パネル操作（高速）",
        description = "ステータスバーを展開し「インターネット」「アクセスポイント」タイルを操作"
    )
}

/**
 * 自動有効化・停止するテザリングの種別
 */
enum class TetheringType(
    val tetheringManagerCode: Int,
    val displayName: String,
    val shortLabel: String,
    val description: String
) {
    WIFI_HOTSPOT(
        tetheringManagerCode = 0, // TetheringManager.TETHERING_WIFI
        displayName = "Wi-Fi アクセスポイント（ホットスポット）",
        shortLabel = "Wi-Fi AP",
        description = "OS に設定済みの Wi-Fi アクセスポイント（SSID/パスワード）を有効化します（推奨）"
    ),
    BLUETOOTH(
        tetheringManagerCode = 2, // TetheringManager.TETHERING_BLUETOOTH
        displayName = "Bluetooth テザリング",
        shortLabel = "BTテザリング",
        description = "Bluetooth PAN 経由でインターネット接続を共有します"
    )
}
