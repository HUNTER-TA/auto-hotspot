# AGENTS.md — AutoHotspot

このファイルは、LLM / コーディングエージェントが **AutoHotspot** リポジトリを理解・改修・テスト・リリースする際の指針と不変条件（Invariants）を定義します。

---

## 1. プロジェクト概要

- **アプリ名**: AutoHotspot (`com.autohotspot.app`)
- **目的**: 特定の Bluetooth デバイスへの接続をトリガーに、Wi-Fi の自動無効化および Wi-Fi テザリング（アクセスポイント）の自動開始・切断時の自動停止＆Wi-Fi 復元を行う Android ユーティリティ。
- **対応環境**: **Root 化済み端末**（Magisk / KernelSU / APatch）および **非 Root 端末**（Shizuku ハイブリッド / ユーザー補助単体完結）の両対応。
- **主検証ターゲット**: Google Pixel 9a / Android 15〜16 世代 (`minSdk=33`, `targetSdk=35`)
- **言語・フレームワーク**: Kotlin 2.0 / Jetpack Compose (Material 3) / Coroutines / Shizuku API 13.1.5 / Gradle Kotlin DSL

---

## 2. ディレクトリ構成とレイヤー責務

```text
auto-hotspot/
├── AGENTS.md                                 # 本ファイル（LLM向け開発指針）
├── README.md                                 # ユーザー向け導入・実機検証ガイド
├── Dockerfile.build                          # ローカル再現ビルド用（JDK 17 + Android SDK 35）
├── .github/workflows/
│   ├── ci.yml                                # PR/push時の自動テスト・Lint・Debug APK生成
│   └── release.yml                           # タグ(v*)または手動実行時のRelease自動公開
├── scripts/
│   ├── build-apk.sh                          # Docker経由のテスト・Lint・APKビルド
│   └── generate-keystore.sh                  # Release署名Keystore & GitHub Secrets用Base64生成
└── app/src/
    ├── main/
    │   ├── AndroidManifest.xml               # 権限・FGS(connectedDevice)・Accessibility・ShizukuProvider
    │   ├── aidl/com/autohotspot/app/shizuku/
    │   │   └── IShizukuTetherService.aidl    # Shizuku UserService用AIDL（全メソッドID明示必須）
    │   └── java/com/autohotspot/app/
    │       ├── AutoHotspotApp.kt            # DIコンテナ・環境能力検出・接続/切断シーケンス実行
    │       ├── MainActivity.kt               # ランタイム権限・Shizukuリスナー・Composeホスト
    │       ├── data/
    │       │   ├── AppSettings.kt            # 設定モデル & Wi-Fiスナップショットモデル
    │       │   ├── SettingsRepository.kt     # SharedPreferences + StateFlow永続化
    │       │   └── LogRepository.kt          # リングバッファ実行ログ
    │       ├── domain/
    │       │   ├── ControlMode.kt            # 実行モード設定・解決バックエンド種別・A11y操作方式
    │       │   ├── ControlBackend.kt         # バックエンドIF・自動判別/フォールバックルーター
    │       │   ├── DeviceStateInspector.kt   # Wi-Fi/テザリング/ロック/BT接続状態の検知
    │       │   └── TetherStateMachine.kt     # 決定論的ステートマシン（デバウンス/猶予/ロック待ち/復元）
    │       ├── root/
    │       │   ├── RootShell.kt              # su -c タイムアウト付き実行ラッパー
    │       │   ├── RootTetherHelper.kt       # app_process起動用特権ヘルパー (ITetheringConnector)
    │       │   └── RootControlBackend.kt     # Rootバックエンド実装
    │       ├── shizuku/
    │       │   ├── ShizukuTetherService.kt   # Shizuku UserService (UID 2000) 実装
    │       │   └── ShizukuControlBackend.kt  # Shizukuバインド管理 & バックエンド実装
    │       ├── accessibility/
    │       │   ├── AccessibilityNodeMatcher.kt # フレームワーク非依存のUIノード探索・状態判定ロジック
    │       │   ├── TetherAccessibilityService.kt # 非Rootユーザー補助サービス本体
    │       │   └── AccessibilityControlBackend.kt # 非Rootユーザー補助バックエンド実装
    │       ├── service/
    │       │   ├── TetherMonitorService.kt   # 常駐Foreground Service（BT動的監視・USER_PRESENT監視）
    │       │   ├── BootReceiver.kt           # BOOT_COMPLETED / MY_PACKAGE_REPLACED自動起動
    │       │   ├── NotificationHelper.kt     # 常駐通知・フォールバック操作通知
    │       │   └── NotificationControlBackend.kt # 権限未設定時の通知フォールバック
    │       └── ui/                           # Jetpack Compose UI（Material 3 / Dynamic Color / 4タブ）
    └── test/java/com/autohotspot/app/
        ├── domain/TetherStateMachineTest.kt
        ├── domain/ControlBackendRouterTest.kt
        └── accessibility/AccessibilityNodeMatcherTest.kt
```

---

## 3. 設計上の不変条件（絶対に破らないこと）

1. **コアロジックの決定論的テスト容易性を維持する**
   - `TetherStateMachine` は `StateMachineHost` 経由で外部 I/O・時刻・端末状態取得を抽象化し、`kotlinx-coroutines-test` による JVM ユニットテストで検証できる構造を維持する。
   - `AccessibilityNodeMatcher` は `AccessibilityNodeInfo` に直接依存せず、純粋データクラス `UiNodeSnapshot` のみを扱うこと。
2. **Root `app_process` と Shizuku UserService の R8 / ProGuard 保持規則**
   - `RootTetherHelper` は `su -c "CLASSPATH=<apk> app_process /system/bin ..."` として外部プロセスから直接起動される。`app/proguard-rules.pro` にある `RootTetherHelper`・`ShizukuTetherService`・`IShizukuTetherService` の `-keep` ルールを絶対に削除しないこと。
   - `IShizukuTetherService.aidl` は Shizuku の `destroy() = 16777114;` を含むため、**全メソッドに明示的トランザクション ID を付与する**こと（一部のみに ID を付けると `compileDebugAidl` が失敗する）。
3. **Pixel 9a の STA + AP 同時動作に対する接続シーケンス順守**
   - Pixel 9a は Wi-Fi (STA) とホットスポット (AP) を同時稼働できるため、テザリング開始時に自宅等の弱い Wi-Fi を掴んだままになる問題がある。
   - `executeConnectSequence` の **① Wi-Fi 無効化 → ② 安定化待機 (`wifiToTetherDelayMs`) → ③ テザリング開始 → ④ 起動後 Wi-Fi 残留チェック＆再無効化** の順序を崩さないこと。
4. **Wi-Fi Snapshot & Restore の安全性**
   - 接続トリガー前に Wi-Fi がもともと OFF だった場合、切断時の復元処理で勝手に Wi-Fi を ON にしてはならない。
   - スナップショットは `active == false` の初回トリガー時のみ保存し、切断復元完了または自動停止 OFF での切断時のみクリアする。
5. **非 Root ユーザー補助（AccessibilityService）の誤トグル防止と最小権限**
   - 座標ハードコードは禁止。必ず `AccessibilityNodeMatcher` で現在状態（`isChecked` / `stateDescription`）を確認し、**目標状態と異なるときのみクリック**する。
   - 設定画面探索では「キーワードを含む最小のクリック可能行」を優先判定し、サブ画面への遷移行（例: 「Wi-Fi アクセスポイント」行）を別行（例: 「USB テザリング」）の `Switch` と親コンテナ経由で絶対に誤結合させないこと。
   - `TetherAccessibilityService` は自動化セッション実行中 (`sessionActive == true`) 以外は `onAccessibilityEvent` を即リターンし、通常時の画面内容を一切読み取らないこと。
   - 画面ロック中 (`KeyguardManager.isKeyguardLocked == true`) の非 Root 操作は、`allowQuickSettingsOnLockScreen == true` 時はクイック設定パネル経由で自動実行を試行し、実状態検証で未変化（OS によるロック解除要求等）だった場合のみ `ActionResult.DeferredUntilUnlock` → `TetherPhase.WAITING_UNLOCK` へフォールバックし、`Intent.ACTION_USER_PRESENT` 受信時に即座に再実行すること。
6. **Shizuku ハイブリッドの自動フォールバック契約**
   - 非 Root の Shizuku (`UID 2000`) は Android 15/16 で Wi-Fi 制御は成功しても `TETHER_PRIVILEGED` 権限によりテザリング制御が拒否される場合がある。
   - `ControlBackendRouter` の「Shizuku 失敗時にユーザー補助へ自動フォールバックする」経路を維持すること。
7. **Foreground Service 起動の権限ガード**
   - Android 14+ では `BLUETOOTH_CONNECT` 未許可の状態で `foregroundServiceType="connectedDevice"` の `startForeground()` を呼ぶと `SecurityException` でクラッシュするため、権限確認および `SecurityException` ガードを必ず維持すること。

---

## 4. ビルド・テスト・Lint コマンド

### ローカル（Docker 経由・推奨）
```bash
# 統一 CLI（推奨）
android-dev build debug
android-dev build release

# スタンドアロン（android-dev 未導入環境でも共通 GHCR イメージで実行可）
./scripts/build-apk.sh debug
```

### ローカル（JDK 17 + Android SDK 35 が導入済みの環境）
```bash
./gradlew --no-daemon testDebugUnitTest
./gradlew --no-daemon lintDebug
./gradlew --no-daemon assembleDebug
./gradlew --no-daemon assembleRelease
```

### 変更時の必須チェック
- `domain/` または `accessibility/AccessibilityNodeMatcher.kt` を変更したら、必ず対応するユニットテストを追加・更新し `testDebugUnitTest` が全件通過することを確認する。
- `AndroidManifest.xml`・AIDL・`RootTetherHelper`・`ShizukuTetherService` を変更したら、`lintDebug` に加えて `assembleRelease`（R8 難読化・`lintVitalRelease`）まで通過することを確認する。

---

## 5. GitHub Actions CI / Release 運用規則

- **CI (`.github/workflows/ci.yml`)**: `HUNTER-TA/android-devkit` の Reusable Workflow (`reusable-android-ci.yml@v1`) を呼び出し、`main` への push / PR で自動実行。
- **Release (`.github/workflows/release.yml`)**: `HUNTER-TA/android-devkit` の Reusable Workflow (`reusable-android-release.yml@v1`) を呼び出し、`vX.Y.Z` タグ push または `workflow_dispatch` で GitHub Releases へ自動公開。
- **アプリ内アップデート**: 共通ライブラリ `io.github.hunter-ta:android-updater` により、ユーザーが「診断・ログ」タブから手動確認した時のみ GitHub Releases API へ通信し、`SHA256SUMS.txt` で整合性検証のうえ OS 標準インストーラへ渡す（常時ポーリング禁止）。
- **禁止事項**: `.jks` / `.keystore` ファイルやパスワードを絶対にリポジトリへコミットしないこと。共通規約は [`/home/hunter/git/android_apps/AGENTS.md`](/home/hunter/git/android_apps/AGENTS.md) を参照。
