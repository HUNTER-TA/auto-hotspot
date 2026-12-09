package com.btautotether.app.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.PowerManager
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.btautotether.app.BTAutoTetherApp
import com.btautotether.app.domain.AccessibilityOperationStyle
import com.btautotether.app.domain.ActionResult
import com.btautotether.app.domain.TetheringType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

sealed class QuickSettingsBatchStep {
    abstract val desiredEnabled: Boolean
    abstract val verifyState: () -> Boolean

    data class ToggleWifi(
        override val desiredEnabled: Boolean,
        override val verifyState: () -> Boolean
    ) : QuickSettingsBatchStep()

    data class ToggleHotspot(
        override val desiredEnabled: Boolean,
        override val verifyState: () -> Boolean
    ) : QuickSettingsBatchStep()
}

class TetherAccessibilityService : AccessibilityService() {

    private val actionMutex = Mutex()
    private val sessionActive = AtomicBoolean(false)

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _serviceConnected.value = true
        (application as? BTAutoTetherApp)?.logs?.info(TAG, "ユーザー補助サービスが接続されました")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // 自動化セッション実行中以外はイベント処理を完全にスキップ（省電力・プライバシー保護）
        if (!sessionActive.get()) return
    }

    override fun onInterrupt() {
        sessionActive.set(false)
    }

    override fun onDestroy() {
        sessionActive.set(false)
        if (instance === this) {
            instance = null
        }
        _serviceConnected.value = false
        super.onDestroy()
    }

    /**
     * クイック設定パネルを「1回だけ」開いて、Wi-Fi 切替とアクセスポイント切替を
     * 連続実行し、最後に1回だけパネルを閉じるバッチ実行メソッド。
     */
    suspend fun performQuickSettingsBatch(
        steps: List<QuickSettingsBatchStep>,
        delayBetweenStepsMs: Long,
        customWifiKeywords: List<String>,
        customHotspotKeywords: List<String>,
        isLockScreen: Boolean,
        returnHomeAfter: Boolean
    ): List<ActionResult> = actionMutex.withLock {
        if (steps.isEmpty()) return emptyList()
        // Android 16 の独立 Wi-Fi タイルは UI 上 OFF でも WifiManager.isWifiEnabled が true を返すことがあるため、
        // Wi-Fi 切替ステップが含まれる場合はパネル上でタイル自身の ON/OFF 表示を確認する
        val hasWifiStep = steps.any { it is QuickSettingsBatchStep.ToggleWifi }
        if (!hasWifiStep && steps.all { it.verifyState() == it.desiredEnabled }) {
            return steps.map { ActionResult.Success("既に目標状態") }
        }

        val wifiDialogKeywords = AccessibilityNodeMatcher.buildKeywords(
            customWifiKeywords,
            AccessibilityNodeMatcher.DEFAULT_WIFI_DIALOG_KEYWORDS
        )
        val qsWifiOrInternetKeywords = AccessibilityNodeMatcher.buildKeywords(
            customWifiKeywords,
            listOf("Wi-Fi", "インターネット", "Internet")
        )
        val hotspotKeywords = AccessibilityNodeMatcher.buildKeywords(
            customHotspotKeywords,
            AccessibilityNodeMatcher.DEFAULT_HOTSPOT_KEYWORDS
        )

        sessionActive.set(true)
        val wakeLock = acquireTempWakeLock()
        waitUntilScreenInteractive()

        val results = MutableList<ActionResult>(steps.size) { ActionResult.Success("未実行") }
        var panelOpened = false
        var currentPageOffset = 0

        try {
            for ((index, step) in steps.withIndex()) {
                // テザリング側は実状態が目標と一致していればスキップ可。
                // Wi-Fi 側は Android 16 でタイル OFF でも isWifiEnabled=true のケースがあるため、
                // desiredEnabled=true のときは必ずタイル自身の ON/OFF 表示も確認する
                val canPreSkip = when (step) {
                    is QuickSettingsBatchStep.ToggleHotspot -> step.verifyState() == step.desiredEnabled
                    is QuickSettingsBatchStep.ToggleWifi -> !step.desiredEnabled && !step.verifyState()
                }
                if (canPreSkip) {
                    results[index] = ActionResult.Success("既に目標状態")
                    continue
                }

                if (!panelOpened) {
                    openQuickSettingsPanel(isLockScreen)
                    panelOpened = true
                    currentPageOffset = 0
                } else if (delayBetweenStepsMs > 0L) {
                    delay(delayBetweenStepsMs)
                }

                when (step) {
                    is QuickSettingsBatchStep.ToggleWifi -> {
                        // 前のステップで2ページ目以降へ移動していた場合、1ページ目へ戻してから探す
                        if (currentPageOffset > 0) {
                            repeat(currentPageOffset) {
                                performSwipe(0.15f, 0.32f, 0.85f, 0.32f, 240L)
                                delay(450L)
                            }
                            currentPageOffset = 0
                        }

                        val (wifiRes, swipedPages) = toggleWifiFromOpenQuickSettings(
                            desiredEnabled = step.desiredEnabled,
                            qsKeywords = qsWifiOrInternetKeywords,
                            wifiDialogKeywords = wifiDialogKeywords,
                            isLockScreen = isLockScreen,
                            verifyState = step.verifyState
                        )
                        currentPageOffset += swipedPages
                        results[index] = wifiRes
                    }

                    is QuickSettingsBatchStep.ToggleHotspot -> {
                        val (res, swipedPages) = executeQuickSettingsToggleLoopWithOffset(
                            desiredEnabled = step.desiredEnabled,
                            keywords = hotspotKeywords,
                            excludedKeywords = AccessibilityNodeMatcher.WIFI_HOTSPOT_EXCLUDED_KEYWORDS,
                            isLockScreen = isLockScreen,
                            strictStateVerification = isLockScreen,
                            verifyState = step.verifyState
                        )
                        currentPageOffset += swipedPages
                        results[index] = res
                    }
                }
            }

            if (panelOpened) {
                delay(250L)
                performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
            }
            if (!isLockScreen && returnHomeAfter && results.any { it is ActionResult.Success }) {
                delay(300L)
                performGlobalAction(GLOBAL_ACTION_HOME)
            }
        } catch (e: Exception) {
            logWarn("QSバッチ操作例外: ${e.message}")
            for (i in results.indices) {
                if (results[i] is ActionResult.Success && (results[i] as ActionResult.Success).detail == "未実行") {
                    results[i] = ActionResult.Failed("ユーザー補助バッチ例外: ${e.message}")
                }
            }
        } finally {
            runCatching {
                if (wakeLock?.isHeld == true) wakeLock.release()
            }
            sessionActive.set(false)
        }
        return results
    }

    suspend fun performWifiToggle(
        desiredEnabled: Boolean,
        style: AccessibilityOperationStyle,
        customKeywords: List<String>,
        isLockScreen: Boolean,
        returnHomeAfter: Boolean,
        verifyState: () -> Boolean
    ): ActionResult = actionMutex.withLock {
        val keywords = AccessibilityNodeMatcher.buildKeywords(
            customKeywords,
            AccessibilityNodeMatcher.DEFAULT_WIFI_KEYWORDS
        )
        return runWithSessionLock(
            isLockScreen = isLockScreen,
            isQuickSettings = style == AccessibilityOperationStyle.QUICK_SETTINGS,
            returnHomeAfter = returnHomeAfter
        ) {
            if (style != AccessibilityOperationStyle.QUICK_SETTINGS && verifyState() == desiredEnabled) {
                return@runWithSessionLock ActionResult.Success("既に目標状態 (Wi-Fi=${desiredEnabled})")
            }

            when (style) {
                AccessibilityOperationStyle.SETTINGS_SCREEN -> {
                    openWifiSettingsScreen()
                    executeSettingsToggleLoop(
                        desiredEnabled = desiredEnabled,
                        keywords = keywords,
                        allowGenericSingleSwitch = true,
                        maxNavSteps = 2,
                        strictStateVerification = isLockScreen,
                        verifyState = verifyState,
                        targetName = "Wi-Fi"
                    )
                }

                AccessibilityOperationStyle.QUICK_SETTINGS -> {
                    openQuickSettingsPanel(isLockScreen)
                    val qsKeywords = AccessibilityNodeMatcher.buildKeywords(
                        customKeywords,
                        listOf("Wi-Fi", "インターネット", "Internet")
                    )
                    val wifiDialogKeywords = AccessibilityNodeMatcher.buildKeywords(
                        customKeywords,
                        AccessibilityNodeMatcher.DEFAULT_WIFI_DIALOG_KEYWORDS
                    )
                    toggleWifiFromOpenQuickSettings(
                        desiredEnabled = desiredEnabled,
                        qsKeywords = qsKeywords,
                        wifiDialogKeywords = wifiDialogKeywords,
                        isLockScreen = isLockScreen,
                        verifyState = verifyState
                    ).first
                }
            }
        }
    }

    suspend fun performTetheringToggle(
        tetheringType: TetheringType,
        desiredEnabled: Boolean,
        style: AccessibilityOperationStyle,
        customKeywords: List<String>,
        isLockScreen: Boolean,
        returnHomeAfter: Boolean,
        verifyState: () -> Boolean
    ): ActionResult = actionMutex.withLock {
        val (keywords, excludedKeywords) = when (tetheringType) {
            TetheringType.WIFI_HOTSPOT -> AccessibilityNodeMatcher.buildKeywords(
                customKeywords,
                AccessibilityNodeMatcher.DEFAULT_HOTSPOT_KEYWORDS
            ) to AccessibilityNodeMatcher.WIFI_HOTSPOT_EXCLUDED_KEYWORDS

            TetheringType.BLUETOOTH -> AccessibilityNodeMatcher.buildKeywords(
                customKeywords,
                AccessibilityNodeMatcher.DEFAULT_BT_TETHER_KEYWORDS
            ) to AccessibilityNodeMatcher.BT_TETHER_EXCLUDED_KEYWORDS
        }

        // クイック設定には通常 Bluetooth テザリングタイルが無いため、BTテザリングは設定画面を使用
        val effectiveStyle = if (tetheringType == TetheringType.BLUETOOTH) {
            AccessibilityOperationStyle.SETTINGS_SCREEN
        } else {
            style
        }

        return runWithSessionLock(
            isLockScreen = isLockScreen,
            isQuickSettings = effectiveStyle == AccessibilityOperationStyle.QUICK_SETTINGS,
            returnHomeAfter = returnHomeAfter
        ) {
            if (verifyState() == desiredEnabled) {
                return@runWithSessionLock ActionResult.Success("既に目標状態 (${tetheringType.shortLabel}=${desiredEnabled})")
            }

            when (effectiveStyle) {
                AccessibilityOperationStyle.SETTINGS_SCREEN -> {
                    openTetherSettingsScreen()
                    executeSettingsToggleLoop(
                        desiredEnabled = desiredEnabled,
                        keywords = keywords,
                        excludedKeywords = excludedKeywords,
                        allowGenericSingleSwitch = false,
                        maxNavSteps = if (tetheringType == TetheringType.WIFI_HOTSPOT) 3 else 1,
                        strictStateVerification = isLockScreen,
                        verifyState = verifyState,
                        targetName = tetheringType.displayName
                    )
                }

                AccessibilityOperationStyle.QUICK_SETTINGS -> {
                    openQuickSettingsPanel(isLockScreen)
                    executeQuickSettingsToggleLoop(
                        desiredEnabled = desiredEnabled,
                        keywords = keywords,
                        excludedKeywords = excludedKeywords,
                        isLockScreen = isLockScreen,
                        strictStateVerification = isLockScreen,
                        verifyState = verifyState
                    )
                }
            }
        }
    }

    private suspend fun runWithSessionLock(
        isLockScreen: Boolean,
        isQuickSettings: Boolean,
        returnHomeAfter: Boolean,
        block: suspend () -> ActionResult
    ): ActionResult {
        sessionActive.set(true)
        val wakeLock = acquireTempWakeLock()
        waitUntilScreenInteractive()
        return try {
            val result = block()
            if (isQuickSettings) {
                delay(250L)
                performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
            }
            if (!isLockScreen && returnHomeAfter && result is ActionResult.Success) {
                delay(300L)
                performGlobalAction(GLOBAL_ACTION_HOME)
            }
            result
        } catch (e: Exception) {
            ActionResult.Failed("ユーザー補助操作例外: ${e.message}")
        } finally {
            runCatching {
                if (wakeLock?.isHeld == true) wakeLock.release()
            }
            sessionActive.set(false)
        }
    }

    private suspend fun waitUntilScreenInteractive() {
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        repeat(6) {
            if (pm.isInteractive) return
            delay(100L)
        }
    }

    private suspend fun executeSettingsToggleLoop(
        desiredEnabled: Boolean,
        keywords: List<String>,
        excludedKeywords: List<String> = emptyList(),
        allowGenericSingleSwitch: Boolean,
        maxNavSteps: Int,
        strictStateVerification: Boolean,
        verifyState: () -> Boolean,
        targetName: String
    ): ActionResult {
        var navCount = 0
        val deadlineMs = System.currentTimeMillis() + 8500L

        while (System.currentTimeMillis() < deadlineMs) {
            delay(350L)
            if (verifyState() == desiredEnabled) {
                return ActionResult.Success("$targetName 切替完了")
            }

            val roots = collectCandidateRoots()
            for (rootInfo in roots) {
                val nodeMap = HashMap<Int, AccessibilityNodeInfo>()
                val snapshot = captureSnapshot(rootInfo, AtomicInteger(1), nodeMap)

                val decision = AccessibilityNodeMatcher.matchSettingsToggle(
                    root = snapshot,
                    desiredEnabled = desiredEnabled,
                    keywords = keywords,
                    excludedKeywords = excludedKeywords,
                    allowGenericSingleSwitch = allowGenericSingleSwitch
                )

                when (decision) {
                    is MatchDecision.AlreadyInTargetState -> {
                        if (verifyState() == desiredEnabled) {
                            return ActionResult.Success("$targetName 既に目標状態 (${decision.label})")
                        }
                        // 実状態 (WifiManager 等) がまだ目標と異なる場合は UI ノードの checked 誤読を防ぎ強制タップ
                        val targetNode = decision.targetNodeId?.let { nodeMap[it] }
                        if (targetNode != null) {
                            logInfo("$targetName: UI状態と実状態が不一致のため強制タップ (${decision.label})")
                            if (clickNodeOrParent(targetNode)) {
                                repeat(7) {
                                    delay(500L)
                                    if (verifyState() == desiredEnabled) {
                                        return ActionResult.Success("$targetName 切替成功 (${decision.label})")
                                    }
                                }
                                val diag = logQuickSettingsDiagnostics("$targetName 強制タップ後も未変化")
                                return ActionResult.Failed("$targetName 切替を確認できませんでした ($diag)")
                            }
                        }
                    }

                    is MatchDecision.ClickToggle -> {
                        val targetNode = nodeMap[decision.targetNodeId]
                        if (targetNode?.let { clickNodeOrParent(it) } == true) {
                            repeat(7) {
                                delay(500L)
                                if (verifyState() == desiredEnabled) {
                                    return ActionResult.Success("$targetName 切替成功 (${decision.label})")
                                }
                            }
                            val diag = logQuickSettingsDiagnostics("$targetName タップ後も未変化")
                            return if (strictStateVerification) {
                                ActionResult.Failed("$targetName 操作後に状態変化を確認できませんでした（ロック解除が必要な可能性があります / $diag）")
                            } else {
                                ActionResult.Failed("$targetName 操作後に状態変化を確認できませんでした ($diag)")
                            }
                        }
                    }

                    is MatchDecision.NavigateIntoSubscreen -> {
                        if (navCount < maxNavSteps) {
                            val targetNode = nodeMap[decision.targetNodeId]
                            if (targetNode?.let { clickNodeOrParent(it) } == true) {
                                navCount++
                                delay(450L)
                                break
                            }
                        }
                    }

                    MatchDecision.NotFound -> Unit
                }
            }
        }

        return if (verifyState() == desiredEnabled) {
            ActionResult.Success("$targetName 切替確認完了")
        } else {
            val diag = logQuickSettingsDiagnostics("$targetName トグル未検出")
            ActionResult.Failed("$targetName のトグル要素を画面内で検出できませんでした ($diag)")
        }
    }

    private suspend fun openQuickSettingsPanel(isLockScreen: Boolean) {
        val ok = performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
        logInfo("QS展開: GLOBAL_ACTION_QUICK_SETTINGS=$ok (lockScreen=$isLockScreen)")
        delay(750L)
        if (!ok || collectCandidateRoots().isEmpty()) {
            // ロック画面等で GLOBAL_ACTION が効かなかった場合、画面上部からの下スワイプで展開を試行
            logInfo("QS展開フォールバック: 上部から下スワイプを実行")
            performSwipe(0.5f, 0.02f, 0.5f, 0.65f, 260L)
            delay(500L)
            performSwipe(0.5f, 0.15f, 0.5f, 0.70f, 260L)
            delay(600L)
        }
    }

    private suspend fun executeQuickSettingsToggleLoop(
        desiredEnabled: Boolean,
        keywords: List<String>,
        excludedKeywords: List<String> = emptyList(),
        isLockScreen: Boolean,
        strictStateVerification: Boolean,
        verifyState: () -> Boolean
    ): ActionResult {
        return executeQuickSettingsToggleLoopWithOffset(
            desiredEnabled = desiredEnabled,
            keywords = keywords,
            excludedKeywords = excludedKeywords,
            isLockScreen = isLockScreen,
            strictStateVerification = strictStateVerification,
            verifyState = verifyState
        ).first
    }

    private suspend fun executeQuickSettingsToggleLoopWithOffset(
        desiredEnabled: Boolean,
        keywords: List<String>,
        excludedKeywords: List<String> = emptyList(),
        isLockScreen: Boolean,
        strictStateVerification: Boolean,
        verifyState: () -> Boolean
    ): Pair<ActionResult, Int> {
        var step = 0
        var swipedPages = 0
        // ステップ: 0=現ページ, 1=再展開確認, 2=左スワイプ(次ページ), 3=左スワイプ(さらに次ページ)
        while (step <= 3) {
            if (verifyState() == desiredEnabled) {
                return ActionResult.Success("クイック設定: テザリング切替確認完了") to swipedPages
            }

            repeat(3) {
                val roots = collectCandidateRoots()
                for (rootInfo in roots) {
                    val nodeMap = HashMap<Int, AccessibilityNodeInfo>()
                    val snapshot = captureSnapshot(rootInfo, AtomicInteger(1), nodeMap)
                    when (
                        val decision = AccessibilityNodeMatcher.matchQuickSettingsTile(
                            root = snapshot,
                            desiredEnabled = desiredEnabled,
                            keywords = keywords,
                            excludedKeywords = excludedKeywords
                        )
                    ) {
                        is MatchDecision.AlreadyInTargetState -> {
                            if (verifyState() == desiredEnabled) {
                                return ActionResult.Success("クイック設定: 既に目標状態 (${decision.label})") to swipedPages
                            }
                            val node = decision.targetNodeId?.let { nodeMap[it] }
                            if (node?.let { clickNodeOrParent(it) } == true) {
                                repeat(6) {
                                    delay(500L)
                                    if (verifyState() == desiredEnabled) {
                                        return ActionResult.Success("クイック設定タイル切替成功 (${decision.label})") to swipedPages
                                    }
                                }
                                return ActionResult.Failed("クイック設定タップ後にテザリング状態が変化しませんでした（ロック解除が必要な可能性があります）") to swipedPages
                            }
                        }

                        is MatchDecision.ClickToggle -> {
                            val target = nodeMap[decision.targetNodeId]
                            if (target?.let { clickNodeOrParent(it) } == true) {
                                repeat(6) {
                                    delay(500L)
                                    if (verifyState() == desiredEnabled) {
                                        return ActionResult.Success("クイック設定タイル切替成功 (${decision.label})") to swipedPages
                                    }
                                }
                                val res = if (strictStateVerification) {
                                    ActionResult.Failed("クイック設定タップ後にテザリング状態が変化しませんでした（ロック解除が必要な可能性があります）")
                                } else {
                                    ActionResult.Success("クイック設定タイル操作実行 (${decision.label})")
                                }
                                return res to swipedPages
                            }
                        }

                        else -> Unit
                    }
                }
                delay(280L)
            }

            when (step) {
                0 -> {
                    performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
                    delay(500L)
                }

                1, 2 -> {
                    logInfo("QS ページ${step + 1}へ左スワイプしてアクセスポイントタイルを探索します")
                    performSwipe(0.85f, 0.32f, 0.15f, 0.32f, 260L)
                    swipedPages++
                    delay(500L)
                }
            }
            step++
        }

        return if (verifyState() == desiredEnabled) {
            ActionResult.Success("クイック設定: テザリング切替確認完了") to swipedPages
        } else {
            val diag = logQuickSettingsDiagnostics("アクセスポイント探索失敗 (lockScreen=$isLockScreen)")
            ActionResult.Failed("クイック設定にアクセスポイントタイルが見つかりませんでした ($diag)") to swipedPages
        }
    }

    /**
     * 既に開いているクイック設定パネルから Wi-Fi を切り替える。
     * - Android 16 の独立 2x1 デュアルターゲット Wi-Fi タイル:
     *   ① タイル内のトグル子要素（ON/OFF/isCheckable）をクリック
     *   ② 未変化ならタイル左端アイコン領域を物理ジェスチャータップ（ワンタップ直接トグル）
     * - 従来の「インターネット」タイルやダイアログが開いた場合:
     *   ③ インターネットダイアログ内の Wi-Fi スイッチを切替 → ダイアログのみ閉じる
     */
    private suspend fun toggleWifiFromOpenQuickSettings(
        desiredEnabled: Boolean,
        qsKeywords: List<String>,
        wifiDialogKeywords: List<String>,
        isLockScreen: Boolean,
        verifyState: () -> Boolean
    ): Pair<ActionResult, Int> {
        val (foundNode, label, swipedPages) = findQuickSettingsNodeWithOffset(
            keywords = qsKeywords,
            excludedKeywords = AccessibilityNodeMatcher.QS_INTERNET_EXCLUDED_KEYWORDS,
            isLockScreen = isLockScreen
        )
        if (foundNode == null) {
            val diag = logQuickSettingsDiagnostics("Wi-Fi/インターネットタイル探索失敗")
            return ActionResult.Failed("クイック設定にWi-Fi/インターネットタイルが見つかりません ($diag)") to swipedPages
        }

        val bounds = Rect().also { foundNode.getBoundsInScreen(it) }
        val isDedicatedWifiTile = AccessibilityNodeMatcher.normalizeForMatch(label).contains("wi-fi") &&
            !AccessibilityNodeMatcher.normalizeForMatch(label).contains("インターネット") &&
            !AccessibilityNodeMatcher.normalizeForMatch(label).contains("internet")

        logInfo("QS Wi-Fiタイル検出: [$label] bounds=$bounds dedicated=$isDedicatedWifiTile")

        if (isDedicatedWifiTile) {
            val initialTileState = queryDedicatedWifiTileState(qsKeywords)
            logInfo("QS独立Wi-Fiタイル現在表示: ${initialTileState?.let { if (it) "ON" else "OFF" } ?: "不明"} -> 目標=${if (desiredEnabled) "ON" else "OFF"}")

            if (initialTileState == desiredEnabled) {
                return ActionResult.Success("クイック設定Wi-Fiタイル既に目標状態 ($label)") to swipedPages
            }

            // Android 16 の独立 Wi-Fi タイル（1x1 / 2x1 デュアルターゲット）は
            // 左端アイコン領域の 1 回物理タップで即座に ON/OFF 切替できる
            if (!bounds.isEmpty) {
                val tapX = minOf(bounds.left + bounds.height() * 0.5f, bounds.exactCenterX())
                val tapY = bounds.exactCenterY()
                logInfo("QS独立Wi-Fiアイコン領域を物理タップ: x=${tapX.toInt()}, y=${tapY.toInt()}")
                performTap(tapX, tapY)
                if (waitForDedicatedWifiState(qsKeywords, verifyState, desiredEnabled, attempts = 8, intervalMs = 350L)) {
                    return ActionResult.Success("クイック設定Wi-Fiタイル切替成功 ($label)") to swipedPages
                }
            }

            // 物理タップで切り替わらなかった場合のみ子トグル要素クリックを1回フォールバック試行
            val toggleChild = findDirectToggleChild(foundNode)
            if (toggleChild != null && toggleChild.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                if (waitForDedicatedWifiState(qsKeywords, verifyState, desiredEnabled, attempts = 6, intervalMs = 350L)) {
                    return ActionResult.Success("クイック設定Wi-Fi子要素切替成功 ($label)") to swipedPages
                }
            }

            val diag = logQuickSettingsDiagnostics("QS独立Wi-Fi切替未確認")
            return ActionResult.Failed("クイック設定Wi-Fiタイルの切替を確認できませんでした ($diag)") to swipedPages
        } else {
            // 従来の統合「インターネット」タイル: タップしてダイアログを開く
            logInfo("QSインターネットタイルタップ: [$label]")
            clickNodeOrParent(foundNode)
            delay(750L)
            if (verifyState() == desiredEnabled) {
                return ActionResult.Success("クイック設定でWi-Fi切替完了") to swipedPages
            }
        }

        // 統合インターネットタイル経由でダイアログが開いている場合はダイアログ内の Wi-Fi スイッチを切替
        val dialogRes = executeSettingsToggleLoop(
            desiredEnabled = desiredEnabled,
            keywords = wifiDialogKeywords,
            excludedKeywords = AccessibilityNodeMatcher.WIFI_DIALOG_EXCLUDED_KEYWORDS,
            allowGenericSingleSwitch = true,
            maxNavSteps = 1,
            strictStateVerification = isLockScreen,
            verifyState = verifyState,
            targetName = "Wi-Fi"
        )
        if (clickDoneButtonIfPresent()) {
            delay(350L)
        } else if (dialogRes is ActionResult.Success) {
            performGlobalAction(GLOBAL_ACTION_BACK)
            delay(350L)
        }
        return dialogRes to swipedPages
    }

    private fun queryDedicatedWifiTileState(qsKeywords: List<String>): Boolean? {
        for (rootInfo in collectCandidateRoots()) {
            val nodeMap = HashMap<Int, AccessibilityNodeInfo>()
            val snapshot = captureSnapshot(rootInfo, AtomicInteger(1), nodeMap)
            val found = AccessibilityNodeMatcher.findQuickSettingsTileNode(
                root = snapshot,
                keywords = qsKeywords,
                excludedKeywords = AccessibilityNodeMatcher.QS_INTERNET_EXCLUDED_KEYWORDS
            ) ?: continue
            val matchedSnapshot = findSnapshotById(snapshot, found.first) ?: continue
            return AccessibilityNodeMatcher.inferTileStateDeep(matchedSnapshot)
        }
        return null
    }

    private fun findSnapshotById(root: UiNodeSnapshot, id: Int): UiNodeSnapshot? {
        if (root.nodeId == id) return root
        for (child in root.children) {
            findSnapshotById(child, id)?.let { return it }
        }
        return null
    }

    private suspend fun waitForDedicatedWifiState(
        qsKeywords: List<String>,
        verifyState: () -> Boolean,
        desiredEnabled: Boolean,
        attempts: Int,
        intervalMs: Long
    ): Boolean {
        repeat(attempts) {
            delay(intervalMs)
            val tileState = queryDedicatedWifiTileState(qsKeywords)
            if (tileState == desiredEnabled) {
                return true
            }
            if (tileState == null && verifyState() == desiredEnabled) {
                return true
            }
        }
        return false
    }

    private fun findDirectToggleChild(tileNode: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val candidates = mutableListOf<AccessibilityNodeInfo>()
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (depth > 4) return
            if (depth > 0) {
                val desc = n.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
                val text = n.text?.toString()?.trim()?.lowercase().orEmpty()
                val isStateLabel = desc == "on" || desc == "off" || desc == "オン" || desc == "オフ" ||
                    text == "on" || text == "off" || text == "オン" || text == "オフ"
                if (n.isClickable && (n.isCheckable || isStateLabel)) {
                    candidates += n
                }
            }
            for (i in 0 until n.childCount) {
                n.getChild(i)?.let { walk(it, depth + 1) }
            }
        }
        walk(tileNode, 0)
        // 複数ある場合は最も左側にある子要素（デュアルターゲットのアイコン側）を優先
        return candidates.minByOrNull { child ->
            val r = Rect()
            child.getBoundsInScreen(r)
            r.left
        }
    }

    private suspend fun findQuickSettingsNodeWithOffset(
        keywords: List<String>,
        excludedKeywords: List<String> = emptyList(),
        isLockScreen: Boolean
    ): Triple<AccessibilityNodeInfo?, String, Int> {
        var step = 0
        var swipedPages = 0
        while (step <= 2) {
            repeat(3) {
                val roots = collectCandidateRoots()
                for (rootInfo in roots) {
                    val nodeMap = HashMap<Int, AccessibilityNodeInfo>()
                    val snapshot = captureSnapshot(rootInfo, AtomicInteger(1), nodeMap)
                    val found = AccessibilityNodeMatcher.findQuickSettingsTileNode(
                        root = snapshot,
                        keywords = keywords,
                        excludedKeywords = excludedKeywords
                    )
                    if (found != null) {
                        val (targetId, label) = found
                        val node = nodeMap[targetId]
                        if (node != null) {
                            return Triple(node, label, swipedPages)
                        }
                    }
                }
                delay(260L)
            }

            when (step) {
                0 -> {
                    performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
                    delay(500L)
                }

                1 -> {
                    logInfo("QS 次ページへ左スワイプしてWi-Fi/インターネットタイルを探索 (lockScreen=$isLockScreen)")
                    performSwipe(0.85f, 0.32f, 0.15f, 0.32f, 260L)
                    swipedPages++
                    delay(500L)
                }
            }
            step++
        }
        return Triple(null, "", swipedPages)
    }

    private suspend fun performTap(x: Float, y: Float, durationMs: Long = 60L): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val deferred = CompletableDeferred<Boolean>()
        val dispatched = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (!deferred.isCompleted) deferred.complete(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (!deferred.isCompleted) deferred.complete(false)
                }
            },
            null
        )
        if (!dispatched) return false
        return withTimeoutOrNull(durationMs + 1500L) { deferred.await() } ?: false
    }

    private fun logQuickSettingsDiagnostics(reason: String): String {
        val roots = collectCandidateRoots()
        if (roots.isEmpty()) {
            val msg = "ウィンドウ取得0件（ロック画面のOS制限で読み取り不可の可能性）"
            logWarn("$reason: $msg")
            return msg
        }
        val labels = LinkedHashSet<String>()
        for (rootInfo in roots) {
            val snapshot = captureSnapshot(rootInfo, AtomicInteger(1), HashMap())
            labels += AccessibilityNodeMatcher.extractVisibleLabels(snapshot, limit = 30)
        }
        val preview = labels.take(25).joinToString(", ")
        val summary = "win=${roots.size}, 検出=[${preview.ifEmpty { "なし" }}]"
        logWarn("$reason: $summary")
        return summary
    }

    private suspend fun performSwipe(
        startXRatio: Float,
        startYRatio: Float,
        endXRatio: Float,
        endYRatio: Float,
        durationMs: Long
    ): Boolean {
        val metrics = resources.displayMetrics
        val w = metrics.widthPixels.toFloat().coerceAtLeast(100f)
        val h = metrics.heightPixels.toFloat().coerceAtLeast(100f)

        val path = Path().apply {
            moveTo(w * startXRatio, h * startYRatio)
            lineTo(w * endXRatio, h * endYRatio)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val deferred = CompletableDeferred<Boolean>()
        val dispatched = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (!deferred.isCompleted) deferred.complete(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (!deferred.isCompleted) deferred.complete(false)
                }
            },
            null
        )
        if (!dispatched) return false
        return withTimeoutOrNull(durationMs + 1500L) { deferred.await() } ?: false
    }

    private fun logInfo(msg: String) {
        (application as? BTAutoTetherApp)?.logs?.info(TAG, msg)
    }

    private fun logWarn(msg: String) {
        (application as? BTAutoTetherApp)?.logs?.warn(TAG, msg)
    }

    private fun clickDoneButtonIfPresent(): Boolean {
        val doneKeywords = listOf("完了", "Done", "閉じる", "Close")
        for (rootInfo in collectCandidateRoots()) {
            val nodeMap = HashMap<Int, AccessibilityNodeInfo>()
            val snapshot = captureSnapshot(rootInfo, AtomicInteger(1), nodeMap)
            val decision = AccessibilityNodeMatcher.matchQuickSettingsTile(
                root = snapshot,
                desiredEnabled = true,
                keywords = doneKeywords
            )
            val id = (decision as? MatchDecision.ClickToggle)?.targetNodeId
            val node = id?.let { nodeMap[it] }
            if (node != null && clickNodeOrParent(node)) {
                return true
            }
        }
        return false
    }

    /**
     * アクティブウィンドウに加え、ロック画面のクイック設定シェードや
     * SystemUI インターネットダイアログを含む全インタラクティブウィンドウのルートを取得する。
     */
    private fun collectCandidateRoots(): List<AccessibilityNodeInfo> {
        val list = ArrayList<AccessibilityNodeInfo>()
        rootInActiveWindow?.let { list += it }
        runCatching {
            windows?.forEach { window ->
                val r = window.root
                if (r != null && list.none { it == r }) {
                    list += r
                }
            }
        }
        return list
    }

    private fun openWifiSettingsScreen() {
        val intents = listOf(
            Intent(Settings.Panel.ACTION_WIFI),
            Intent(Settings.ACTION_WIFI_SETTINGS)
        )
        launchFirstResolvable(intents)
    }

    private fun openTetherSettingsScreen() {
        val intents = listOf(
            Intent("android.settings.TETHER_SETTINGS"),
            Intent().setClassName("com.android.settings", "com.android.settings.TetherSettings"),
            Intent(Settings.ACTION_WIRELESS_SETTINGS)
        )
        launchFirstResolvable(intents)
    }

    private fun launchFirstResolvable(intents: List<Intent>) {
        for (intent in intents) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            val started = runCatching {
                startActivity(intent)
                true
            }.getOrDefault(false)
            if (started) return
        }
    }

    private fun captureSnapshot(
        node: AccessibilityNodeInfo,
        idCounter: AtomicInteger,
        nodeMap: MutableMap<Int, AccessibilityNodeInfo>
    ): UiNodeSnapshot {
        val id = idCounter.getAndIncrement()
        nodeMap[id] = node

        val children = ArrayList<UiNodeSnapshot>(node.childCount)
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            children += captureSnapshot(child, idCounter, nodeMap)
        }

        return UiNodeSnapshot(
            nodeId = id,
            text = node.text?.toString(),
            contentDescription = node.contentDescription?.toString(),
            stateDescription = node.stateDescription?.toString(),
            className = node.className?.toString(),
            isCheckable = node.isCheckable,
            isChecked = node.isChecked,
            isSelected = node.isSelected,
            isClickable = node.isClickable,
            isEnabled = node.isEnabled,
            children = children
        )
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth < 5) {
            if (current.isClickable && current.isEnabled) {
                if (current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return true
                }
            }
            current = current.parent
            depth++
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    @Suppress("DEPRECATION")
    private fun acquireTempWakeLock(): PowerManager.WakeLock? {
        return runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return null
            val wl = pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "BTAutoTether:A11yWakeLock"
            )
            wl.acquire(18_000L)
            wl
        }.getOrNull()
    }

    companion object {
        private const val TAG = "A11yService"

        @Volatile
        var instance: TetherAccessibilityService? = null
            private set

        private val _serviceConnected = MutableStateFlow(false)
        val serviceConnected: StateFlow<Boolean> = _serviceConnected.asStateFlow()
    }
}
