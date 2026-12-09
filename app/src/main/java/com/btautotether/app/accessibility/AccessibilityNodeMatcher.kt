package com.btautotether.app.accessibility

/**
 * AccessibilityNodeInfo から抽出したフレームワーク非依存のUIノードスナップショット。
 * ユニットテストで Pixel 9a (Android 15/16) の日本語・英語UI階層を直接検証可能にする。
 */
data class UiNodeSnapshot(
    val nodeId: Int,
    val text: String? = null,
    val contentDescription: String? = null,
    val stateDescription: String? = null,
    val className: String? = null,
    val isCheckable: Boolean = false,
    val isChecked: Boolean = false,
    val isSelected: Boolean = false,
    val isClickable: Boolean = false,
    val isEnabled: Boolean = true,
    val children: List<UiNodeSnapshot> = emptyList()
) {
    fun combinedLabels(): List<String> =
        listOfNotNull(text, contentDescription, stateDescription)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
}

sealed class MatchDecision {
    /** 既に目標状態になっているためクリック不要 */
    data class AlreadyInTargetState(val label: String) : MatchDecision()

    /** 目標状態へ切り替えるため、対象ノードをクリックすべき */
    data class ClickToggle(val targetNodeId: Int, val label: String) : MatchDecision()

    /** トグルがサブ画面内にあるため、まず遷移行をクリックして次画面を開くべき */
    data class NavigateIntoSubscreen(val targetNodeId: Int, val label: String) : MatchDecision()

    /** 画面内に該当要素が見つからなかった */
    data object NotFound : MatchDecision()
}

object AccessibilityNodeMatcher {

    val DEFAULT_HOTSPOT_KEYWORDS = listOf(
        "Wi-Fi アクセスポイントを使用",
        "Use Wi-Fi hotspot",
        "Wi-Fi アクセスポイント",
        "Wi-Fiアクセスポイント",
        "Wi-Fi hotspot",
        "アクセスポイント",
        "Hotspot",
        "テザリング"
    )

    val DEFAULT_WIFI_KEYWORDS = listOf(
        "Wi-Fi を使用",
        "Wi-Fiを使用",
        "Use Wi-Fi",
        "Wi-Fi",
        "インターネット",
        "Internet"
    )

    private val ON_STATE_TOKENS = listOf("オン", "on", "有効", "接続済み", "active", "enabled", "connected")
    private val OFF_STATE_TOKENS = listOf("オフ", "off", "無効", "未接続", "inactive", "disabled", "disconnected")

    fun buildKeywords(customKeywords: List<String>, defaults: List<String>): List<String> {
        return (customKeywords.map { it.trim() }.filter { it.isNotEmpty() } + defaults).distinct()
    }

    /**
     * 設定画面（TetherSettings / WifiTetherSettings / Wi-Fi設定パネル）向けの探索ロジック。
     * 1. 優先キーワードに一致するノード、またはそのコンテナ内の Switch / Checkable ノードを探索。
     * 2. トグル（Switch）が見つかれば現在状態を確認し、目標状態と同じなら AlreadyInTargetState を返す。
     * 3. トグルが無いナビゲーション行（例: Pixelの「アクセスポイントとテザリング」内の「Wi-Fi アクセスポイント」行）なら
     *    NavigateIntoSubscreen を返す。
     */
    fun matchSettingsToggle(
        root: UiNodeSnapshot,
        desiredEnabled: Boolean,
        keywords: List<String>,
        allowGenericSingleSwitch: Boolean = false
    ): MatchDecision {
        // 優先キーワード順に、該当する最小の行・要素を厳密に特定する（別行の Switch と誤結合させない）
        for (keyword in keywords) {
            val decision = matchSingleKeywordInSettings(root, desiredEnabled, keyword)
            if (decision != null) return decision
        }

        // パス最終: 設定パネルや専用画面で Switch が 1 つだけ存在する場合はそれを採用（例: Settings.Panel.ACTION_WIFI）
        if (allowGenericSingleSwitch) {
            val switches = collectCheckableSwitches(root)
            if (switches.size == 1) {
                val sw = switches.first()
                return if (sw.isChecked == desiredEnabled) {
                    MatchDecision.AlreadyInTargetState(sw.combinedLabels().firstOrNull() ?: "Switch")
                } else {
                    MatchDecision.ClickToggle(sw.nodeId, sw.combinedLabels().firstOrNull() ?: "Switch")
                }
            }
        }

        return MatchDecision.NotFound
    }

    private fun matchSingleKeywordInSettings(
        root: UiNodeSnapshot,
        desiredEnabled: Boolean,
        keyword: String
    ): MatchDecision? {
        // 1. ノード自身がラベル一致かつ checkable（MainSwitchBar 等）
        val selfCheckable = dfsFind(root) { n ->
            n.isCheckable && n.isEnabled && nodeMatchesKeyword(n, keyword)
        }
        if (selfCheckable != null) {
            return if (selfCheckable.isChecked == desiredEnabled) {
                MatchDecision.AlreadyInTargetState(keyword)
            } else {
                MatchDecision.ClickToggle(selfCheckable.nodeId, keyword)
            }
        }

        // 2. キーワードを含む「最も深いクリック可能な行」を探索
        val deepestClickableRow = findDeepestClickableContainingKeyword(root, keyword)
        if (deepestClickableRow != null) {
            val switchesInRow = collectCheckableSwitches(deepestClickableRow)
            if (switchesInRow.size == 1) {
                val sw = switchesInRow.first()
                return if (sw.isChecked == desiredEnabled) {
                    MatchDecision.AlreadyInTargetState(keyword)
                } else {
                    val clickTarget = if (sw.isClickable && sw.isEnabled) sw.nodeId else deepestClickableRow.nodeId
                    MatchDecision.ClickToggle(clickTarget, keyword)
                }
            }
            if (switchesInRow.isEmpty()) {
                // この行自体にスイッチが無いため、サブ画面へのナビゲーション行と判定（他行のスイッチとは絶対に結合しない）
                return MatchDecision.NavigateIntoSubscreen(deepestClickableRow.nodeId, keyword)
            }
        }

        // 3. クリック可能でない行コンテナ（テキストとSwitchが兄弟配置されている等）の最小一致を探索
        val containerMatch = searchNonRowContainerWithSwitch(root, keyword)
        if (containerMatch != null) {
            val (clickId, sw) = containerMatch
            return if (sw.isChecked == desiredEnabled) {
                MatchDecision.AlreadyInTargetState(keyword)
            } else {
                MatchDecision.ClickToggle(clickId, keyword)
            }
        }

        return null
    }

    /**
     * クイック設定パネル（Quick Settings）のタイル探索ロジック。
     */
    fun matchQuickSettingsTile(
        root: UiNodeSnapshot,
        desiredEnabled: Boolean,
        keywords: List<String>
    ): MatchDecision {
        val candidates = mutableListOf<Pair<UiNodeSnapshot, String>>()
        collectMatchingNodes(root, keywords, candidates)

        // より具体的な（キーワード優先度の高い）クリック可能ノードを選択
        val best = candidates.firstOrNull { (node, _) -> node.isClickable && node.isEnabled }
            ?: candidates.firstOrNull { (node, _) -> node.isEnabled }
            ?: return MatchDecision.NotFound

        val (node, label) = best
        val currentState = inferTileState(node)
        if (currentState != null && currentState == desiredEnabled) {
            return MatchDecision.AlreadyInTargetState(label)
        }
        return MatchDecision.ClickToggle(node.nodeId, label)
    }

    fun inferTileState(node: UiNodeSnapshot): Boolean? {
        if (node.isCheckable) return node.isChecked

        val stateText = listOfNotNull(node.stateDescription, node.contentDescription)
            .joinToString(" ")
            .lowercase()

        if (stateText.isNotBlank()) {
            // 「オフ」は「オン」より先に完全語/部分チェックして誤判定を防止
            val hasOff = OFF_STATE_TOKENS.any { token ->
                Regex("(^|\\s|,|、|\\.|。)${Regex.escape(token)}($|\\s|,|、|\\.|。)").containsMatchIn(stateText) ||
                    stateText == token
            }
            val hasOn = ON_STATE_TOKENS.any { token ->
                Regex("(^|\\s|,|、|\\.|。)${Regex.escape(token)}($|\\s|,|、|\\.|。)").containsMatchIn(stateText) ||
                    stateText == token
            }
            if (hasOff && !hasOn) return false
            if (hasOn && !hasOff) return true
        }

        // クイック設定の Switch 子要素がある場合
        val childSwitch = collectCheckableSwitches(node).firstOrNull()
        if (childSwitch != null) return childSwitch.isChecked

        if (node.isSelected) return true
        return null
    }

    private fun findDeepestClickableContainingKeyword(
        node: UiNodeSnapshot,
        keyword: String
    ): UiNodeSnapshot? {
        for (child in node.children) {
            val deeper = findDeepestClickableContainingKeyword(child, keyword)
            if (deeper != null) return deeper
        }
        if (node.isClickable && node.isEnabled && subtreeMatchesKeyword(node, keyword)) {
            return node
        }
        return null
    }

    private fun searchNonRowContainerWithSwitch(
        node: UiNodeSnapshot,
        keyword: String
    ): Pair<Int, UiNodeSnapshot>? {
        for (child in node.children) {
            val deeper = searchNonRowContainerWithSwitch(child, keyword)
            if (deeper != null) return deeper
        }
        // 複数の独立クリック可能行を含むリスト全体コンテナにはマッチさせない
        val clickableChildRows = node.children.count { it.isClickable && !it.isCheckable }
        if (clickableChildRows >= 2) return null

        val switches = collectCheckableSwitches(node)
        if (switches.size == 1 && subtreeMatchesKeyword(node, keyword)) {
            val sw = switches.first()
            val clickTarget = if (sw.isClickable && sw.isEnabled) sw.nodeId else node.nodeId
            return clickTarget to sw
        }
        return null
    }

    private fun collectMatchingNodes(
        root: UiNodeSnapshot,
        keywords: List<String>,
        out: MutableList<Pair<UiNodeSnapshot, String>>
    ) {
        for (keyword in keywords) {
            collectForSingleKeyword(root, keyword, out)
        }
    }

    private fun collectForSingleKeyword(
        node: UiNodeSnapshot,
        keyword: String,
        out: MutableList<Pair<UiNodeSnapshot, String>>
    ) {
        if (nodeMatchesKeyword(node, keyword)) {
            out += node to keyword
        }
        for (child in node.children) {
            collectForSingleKeyword(child, keyword, out)
        }
    }

    private fun collectCheckableSwitches(node: UiNodeSnapshot): List<UiNodeSnapshot> {
        val result = mutableListOf<UiNodeSnapshot>()
        fun walk(n: UiNodeSnapshot) {
            val isSwitchClass = n.className?.contains("Switch", ignoreCase = true) == true ||
                n.className?.contains("CheckBox", ignoreCase = true) == true ||
                n.className?.contains("ToggleButton", ignoreCase = true) == true
            if (n.isCheckable || isSwitchClass) {
                result += n
            }
            n.children.forEach(::walk)
        }
        walk(node)
        return result
    }

    private fun subtreeMatchesKeyword(node: UiNodeSnapshot, keyword: String): Boolean {
        if (nodeMatchesKeyword(node, keyword)) return true
        return node.children.any { subtreeMatchesKeyword(it, keyword) }
    }

    private fun nodeMatchesKeyword(node: UiNodeSnapshot, keyword: String): Boolean {
        val normalizedKey = keyword.trim().lowercase()
        if (normalizedKey.isEmpty()) return false
        return node.combinedLabels().any { label ->
            label.lowercase().contains(normalizedKey)
        }
    }

    private fun dfsFind(
        node: UiNodeSnapshot,
        predicate: (UiNodeSnapshot) -> Boolean
    ): UiNodeSnapshot? {
        if (predicate(node)) return node
        for (child in node.children) {
            val found = dfsFind(child, predicate)
            if (found != null) return found
        }
        return null
    }
}
