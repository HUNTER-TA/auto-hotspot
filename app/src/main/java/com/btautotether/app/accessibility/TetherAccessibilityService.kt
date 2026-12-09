package com.btautotether.app.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Path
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
            if (verifyState() == desiredEnabled) {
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

                    // Pixel 9a のクイック設定では「インターネット」タイルをタップすると Wi-Fi トグル付きダイアログが開く
                    val qsKeywords = AccessibilityNodeMatcher.buildKeywords(
                        customKeywords,
                        listOf("インターネット", "Internet", "Wi-Fi")
                    )
                    val tapTile = clickQuickSettingsNode(qsKeywords, isLockScreen = isLockScreen)
                    if (!tapTile) {
                        val diag = logQuickSettingsDiagnostics("Wi-Fi/インターネット探索失敗")
                        return@runWithSessionLock ActionResult.Failed(
                            "クイック設定にインターネット/Wi-Fiタイルが見つかりません ($diag)"
                        )
                    }
                    delay(750L)

                    // もし単独の Wi-Fi タイルで直接切り替わった場合はここで完了
                    if (verifyState() == desiredEnabled) {
                        return@runWithSessionLock ActionResult.Success("クイック設定でWi-Fi切替完了")
                    }

                    val res = executeSettingsToggleLoop(
                        desiredEnabled = desiredEnabled,
                        keywords = keywords,
                        allowGenericSingleSwitch = true,
                        maxNavSteps = 1,
                        strictStateVerification = isLockScreen,
                        verifyState = verifyState,
                        targetName = "Wi-Fi"
                    )
                    // インターネットダイアログを閉じる（「完了 / Done」または BACK）
                    if (!clickDoneButtonIfPresent()) {
                        performGlobalAction(GLOBAL_ACTION_BACK)
                    }
                    delay(250L)
                    res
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
                        if (!strictStateVerification || verifyState() == desiredEnabled) {
                            return ActionResult.Success("$targetName 既に目標状態 (${decision.label})")
                        }
                    }

                    is MatchDecision.ClickToggle -> {
                        val targetNode = nodeMap[decision.targetNodeId]
                        if (targetNode?.let { clickNodeOrParent(it) } == true) {
                            repeat(6) {
                                delay(450L)
                                if (verifyState() == desiredEnabled) {
                                    return ActionResult.Success("$targetName 切替成功 (${decision.label})")
                                }
                            }
                            return if (strictStateVerification) {
                                ActionResult.Failed("$targetName 操作後に状態変化を確認できませんでした（ロック解除が必要な可能性があります）")
                            } else {
                                ActionResult.Success("$targetName トグル操作実行 (${decision.label})")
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
            ActionResult.Failed("$targetName のトグル要素を画面内で検出できませんでした")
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
        var step = 0
        // ステップ: 0=1ページ目, 1=再展開確認, 2=左スワイプ(2ページ目), 3=左スワイプ(3ページ目)
        while (step <= 3) {
            if (verifyState() == desiredEnabled) {
                return ActionResult.Success("クイック設定: テザリング切替確認完了")
            }

            // 各ページで最大 3 回ポーリング（描画反映待ち）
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
                            if (!strictStateVerification || verifyState() == desiredEnabled) {
                                return ActionResult.Success("クイック設定: 既に目標状態 (${decision.label})")
                            }
                            val forceClick = AccessibilityNodeMatcher.matchQuickSettingsTile(
                                root = snapshot,
                                desiredEnabled = !desiredEnabled,
                                keywords = keywords,
                                excludedKeywords = excludedKeywords
                            )
                            val node = (forceClick as? MatchDecision.ClickToggle)?.let { nodeMap[it.targetNodeId] }
                            if (node?.let { clickNodeOrParent(it) } == true) {
                                repeat(6) {
                                    delay(500L)
                                    if (verifyState() == desiredEnabled) {
                                        return ActionResult.Success("クイック設定タイル切替成功 (${decision.label})")
                                    }
                                }
                                return ActionResult.Failed("クイック設定タップ後にテザリング状態が変化しませんでした（ロック解除が必要な可能性があります）")
                            }
                        }

                        is MatchDecision.ClickToggle -> {
                            val target = nodeMap[decision.targetNodeId]
                            if (target?.let { clickNodeOrParent(it) } == true) {
                                repeat(6) {
                                    delay(500L)
                                    if (verifyState() == desiredEnabled) {
                                        return ActionResult.Success("クイック設定タイル切替成功 (${decision.label})")
                                    }
                                }
                                return if (strictStateVerification) {
                                    ActionResult.Failed("クイック設定タップ後にテザリング状態が変化しませんでした（ロック解除が必要な可能性があります）")
                                } else {
                                    ActionResult.Success("クイック設定タイル操作実行 (${decision.label})")
                                }
                            }
                        }

                        else -> Unit
                    }
                }
                delay(300L)
            }

            when (step) {
                0 -> {
                    // 1段目しか開いていない場合に備えて2段目を展開
                    performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
                    delay(550L)
                }

                1, 2 -> {
                    // クイック設定の次ページへ左スワイプして探索
                    logInfo("QS ページ${step + 1}へ左スワイプしてアクセスポイントタイルを探索します")
                    performSwipe(0.85f, 0.32f, 0.15f, 0.32f, 260L)
                    delay(550L)
                }
            }
            step++
        }

        return if (verifyState() == desiredEnabled) {
            ActionResult.Success("クイック設定: テザリング切替確認完了")
        } else {
            val diag = logQuickSettingsDiagnostics("アクセスポイント探索失敗 (lockScreen=$isLockScreen)")
            ActionResult.Failed("クイック設定にアクセスポイントタイルが見つかりませんでした ($diag)")
        }
    }

    private suspend fun clickQuickSettingsNode(
        keywords: List<String>,
        isLockScreen: Boolean
    ): Boolean {
        var step = 0
        while (step <= 2) {
            repeat(3) {
                val roots = collectCandidateRoots()
                for (rootInfo in roots) {
                    val nodeMap = HashMap<Int, AccessibilityNodeInfo>()
                    val snapshot = captureSnapshot(rootInfo, AtomicInteger(1), nodeMap)
                    val decision = AccessibilityNodeMatcher.matchQuickSettingsTile(
                        root = snapshot,
                        desiredEnabled = true,
                        keywords = keywords
                    )
                    val targetId = when (decision) {
                        is MatchDecision.ClickToggle -> decision.targetNodeId
                        is MatchDecision.AlreadyInTargetState -> {
                            val alt = AccessibilityNodeMatcher.matchQuickSettingsTile(
                                root = snapshot,
                                desiredEnabled = false,
                                keywords = keywords
                            )
                            (alt as? MatchDecision.ClickToggle)?.targetNodeId
                        }
                        else -> null
                    }
                    if (targetId != null) {
                        val node = nodeMap[targetId]
                        if (node != null && clickNodeOrParent(node)) {
                            return true
                        }
                    }
                }
                delay(280L)
            }

            when (step) {
                0 -> {
                    performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
                    delay(550L)
                }

                1 -> {
                    logInfo("QS 次ページへ左スワイプしてインターネットタイルを探索 (lockScreen=$isLockScreen)")
                    performSwipe(0.85f, 0.32f, 0.15f, 0.32f, 260L)
                    delay(550L)
                }
            }
            step++
        }
        return false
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
            labels += AccessibilityNodeMatcher.extractVisibleLabels(snapshot, limit = 20)
        }
        val preview = labels.take(15).joinToString(", ")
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
