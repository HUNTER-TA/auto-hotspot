package com.btautotether.app.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.btautotether.app.BTAutoTetherApp
import com.btautotether.app.domain.AccessibilityOperationStyle
import com.btautotether.app.domain.ActionResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
        returnHomeAfter: Boolean,
        verifyState: () -> Boolean
    ): ActionResult = actionMutex.withLock {
        val keywords = AccessibilityNodeMatcher.buildKeywords(
            customKeywords,
            AccessibilityNodeMatcher.DEFAULT_WIFI_KEYWORDS
        )
        return runWithSessionLock(returnHomeAfter) {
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
                        verifyState = verifyState,
                        targetName = "Wi-Fi"
                    )
                }

                AccessibilityOperationStyle.QUICK_SETTINGS -> {
                    performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
                    delay(650L)
                    // Pixel 9a のクイック設定では「インターネット」タイルをタップすると Wi-Fi トグル付きシートが開く
                    val qsKeywords = AccessibilityNodeMatcher.buildKeywords(
                        customKeywords,
                        listOf("インターネット", "Internet", "Wi-Fi")
                    )
                    val tapTile = clickQuickSettingsNode(qsKeywords, desiredEnabled = null)
                    if (!tapTile) {
                        return@runWithSessionLock ActionResult.Failed("クイック設定にインターネット/Wi-Fiタイルが見つかりません")
                    }
                    delay(700L)
                    val res = executeSettingsToggleLoop(
                        desiredEnabled = desiredEnabled,
                        keywords = keywords,
                        allowGenericSingleSwitch = true,
                        maxNavSteps = 1,
                        verifyState = verifyState,
                        targetName = "Wi-Fi"
                    )
                    performGlobalAction(GLOBAL_ACTION_BACK)
                    delay(250L)
                    res
                }
            }
        }
    }

    suspend fun performHotspotToggle(
        desiredEnabled: Boolean,
        style: AccessibilityOperationStyle,
        customKeywords: List<String>,
        returnHomeAfter: Boolean,
        verifyState: () -> Boolean
    ): ActionResult = actionMutex.withLock {
        val keywords = AccessibilityNodeMatcher.buildKeywords(
            customKeywords,
            AccessibilityNodeMatcher.DEFAULT_HOTSPOT_KEYWORDS
        )
        return runWithSessionLock(returnHomeAfter) {
            if (verifyState() == desiredEnabled) {
                return@runWithSessionLock ActionResult.Success("既に目標状態 (テザリング=${desiredEnabled})")
            }

            when (style) {
                AccessibilityOperationStyle.SETTINGS_SCREEN -> {
                    openTetherSettingsScreen()
                    executeSettingsToggleLoop(
                        desiredEnabled = desiredEnabled,
                        keywords = keywords,
                        allowGenericSingleSwitch = false,
                        maxNavSteps = 3,
                        verifyState = verifyState,
                        targetName = "Wi-Fiテザリング"
                    )
                }

                AccessibilityOperationStyle.QUICK_SETTINGS -> {
                    performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
                    delay(650L)
                    val result = executeQuickSettingsToggleLoop(
                        desiredEnabled = desiredEnabled,
                        keywords = keywords,
                        verifyState = verifyState
                    )
                    // パネルを閉じる
                    performGlobalAction(GLOBAL_ACTION_BACK)
                    delay(250L)
                    result
                }
            }
        }
    }

    private suspend fun runWithSessionLock(
        returnHomeAfter: Boolean,
        block: suspend () -> ActionResult
    ): ActionResult {
        sessionActive.set(true)
        val wakeLock = acquireTempWakeLock()
        return try {
            val result = block()
            if (returnHomeAfter && result is ActionResult.Success) {
                delay(350L)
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

    private suspend fun executeSettingsToggleLoop(
        desiredEnabled: Boolean,
        keywords: List<String>,
        allowGenericSingleSwitch: Boolean,
        maxNavSteps: Int,
        verifyState: () -> Boolean,
        targetName: String
    ): ActionResult {
        var navCount = 0
        val deadlineMs = System.currentTimeMillis() + 9000L

        while (System.currentTimeMillis() < deadlineMs) {
            delay(350L)
            if (verifyState() == desiredEnabled) {
                return ActionResult.Success("$targetName 切替完了")
            }

            val rootInfo = rootInActiveWindow ?: continue
            val nodeMap = HashMap<Int, AccessibilityNodeInfo>()
            val idCounter = AtomicInteger(1)
            val snapshot = captureSnapshot(rootInfo, idCounter, nodeMap)

            val decision = AccessibilityNodeMatcher.matchSettingsToggle(
                root = snapshot,
                desiredEnabled = desiredEnabled,
                keywords = keywords,
                allowGenericSingleSwitch = allowGenericSingleSwitch
            )

            when (decision) {
                is MatchDecision.AlreadyInTargetState -> {
                    return ActionResult.Success("$targetName 既に目標状態 (${decision.label})")
                }

                is MatchDecision.ClickToggle -> {
                    val targetNode = nodeMap[decision.targetNodeId]
                    val clicked = targetNode?.let { clickNodeOrParent(it) } == true
                    if (clicked) {
                        // トグル反映を最大 2.5 秒待機して状態確認
                        repeat(5) {
                            delay(500L)
                            if (verifyState() == desiredEnabled) {
                                return ActionResult.Success("$targetName 切替成功 (${decision.label})")
                            }
                        }
                        return ActionResult.Success("$targetName トグル操作実行 (${decision.label})")
                    }
                }

                is MatchDecision.NavigateIntoSubscreen -> {
                    if (navCount < maxNavSteps) {
                        val targetNode = nodeMap[decision.targetNodeId]
                        if (targetNode?.let { clickNodeOrParent(it) } == true) {
                            navCount++
                            delay(450L)
                        }
                    }
                }

                MatchDecision.NotFound -> {
                    // 画面ロード途中の可能性があるためリトライ
                }
            }
        }

        return if (verifyState() == desiredEnabled) {
            ActionResult.Success("$targetName 切替確認完了")
        } else {
            ActionResult.Failed("$targetName のトグル要素を画面内で検出できませんでした")
        }
    }

    private suspend fun executeQuickSettingsToggleLoop(
        desiredEnabled: Boolean,
        keywords: List<String>,
        verifyState: () -> Boolean
    ): ActionResult {
        val deadlineMs = System.currentTimeMillis() + 6000L
        while (System.currentTimeMillis() < deadlineMs) {
            val rootInfo = rootInActiveWindow
            if (rootInfo != null) {
                val nodeMap = HashMap<Int, AccessibilityNodeInfo>()
                val snapshot = captureSnapshot(rootInfo, AtomicInteger(1), nodeMap)
                when (val decision = AccessibilityNodeMatcher.matchQuickSettingsTile(snapshot, desiredEnabled, keywords)) {
                    is MatchDecision.AlreadyInTargetState -> {
                        return ActionResult.Success("クイック設定: 既に目標状態 (${decision.label})")
                    }

                    is MatchDecision.ClickToggle -> {
                        val target = nodeMap[decision.targetNodeId]
                        if (target?.let { clickNodeOrParent(it) } == true) {
                            repeat(5) {
                                delay(450L)
                                if (verifyState() == desiredEnabled) {
                                    return ActionResult.Success("クイック設定タイル切替成功 (${decision.label})")
                                }
                            }
                            return ActionResult.Success("クイック設定タイル操作実行 (${decision.label})")
                        }
                    }

                    else -> Unit
                }
            }
            delay(350L)
        }
        return ActionResult.Failed("クイック設定に「アクセスポイント」タイルが見つかりませんでした（1ページ目に配置するか「設定画面直接操作」方式をご利用ください）")
    }

    private suspend fun clickQuickSettingsNode(
        keywords: List<String>,
        desiredEnabled: Boolean?
    ): Boolean {
        repeat(6) {
            val rootInfo = rootInActiveWindow
            if (rootInfo != null) {
                val nodeMap = HashMap<Int, AccessibilityNodeInfo>()
                val snapshot = captureSnapshot(rootInfo, AtomicInteger(1), nodeMap)
                val decision = AccessibilityNodeMatcher.matchQuickSettingsTile(
                    root = snapshot,
                    desiredEnabled = desiredEnabled ?: true,
                    keywords = keywords
                )
                val targetId = when (decision) {
                    is MatchDecision.ClickToggle -> decision.targetNodeId
                    is MatchDecision.AlreadyInTargetState -> {
                        // インターネットシートを開くため、状態に関わらずタイルをタップする
                        val fallbackDecision = AccessibilityNodeMatcher.matchQuickSettingsTile(
                            root = snapshot,
                            desiredEnabled = !(desiredEnabled ?: true),
                            keywords = keywords
                        )
                        (fallbackDecision as? MatchDecision.ClickToggle)?.targetNodeId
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
            delay(300L)
        }
        return false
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
            wl.acquire(15_000L)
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
