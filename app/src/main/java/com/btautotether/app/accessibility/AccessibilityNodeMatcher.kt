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
    /** 既に目標状態になっているためクリック不要（実状態と矛盾する場合は targetNodeId を強制クリック可能） */
    data class AlreadyInTargetState(
        val label: String,
        val targetNodeId: Int? = null
    ) : MatchDecision()

    /** 目標状態へ切り替えるため、対象ノードをクリックすべき */
    data class ClickToggle(val targetNodeId: Int, val label: String) : MatchDecision()

    /** トグルがサブ画面内にあるため、まず遷移行をクリックして次画面を開くべき */
    data class NavigateIntoSubscreen(val targetNodeId: Int, val label: String) : MatchDecision()

    /** 画面内に該当要素が見つからなかった */
    data object NotFound : MatchDecision()
}

object AccessibilityNodeMatcher {

    // Wi-Fi アクセスポイント専用（「テザリング」単体は Bluetooth/USB テザリングへ誤爆するため含めない）
    val DEFAULT_HOTSPOT_KEYWORDS = listOf(
        "Wi-Fi アクセスポイントを使用",
        "Use Wi-Fi hotspot",
        "Wi-Fi アクセスポイント",
        "Wi-Fi hotspot",
        "アクセスポイントを使用",
        "アクセスポイント",
        "ホットスポット",
        "Hotspot"
    )

    // Wi-Fi アクセスポイント探索時に絶対に除外する他種別語句
    val WIFI_HOTSPOT_EXCLUDED_KEYWORDS = listOf(
        "Bluetooth",
        "USB",
        "イーサネット",
        "Ethernet"
    )

    // Bluetooth テザリング専用
    val DEFAULT_BT_TETHER_KEYWORDS = listOf(
        "Bluetooth テザリング",
        "Bluetooth tethering"
    )

    // Bluetooth テザリング探索時に絶対に除外する他種別語句
    val BT_TETHER_EXCLUDED_KEYWORDS = listOf(
        "Wi-Fi",
        "WiFi",
        "USB",
        "イーサネット",
        "Ethernet"
    )

    // ステータスバーや通知領域の誤爆を確実に防ぐ除外語句（「Wi-Fiの電波はフルです。」等）
    val STATUS_BAR_EXCLUDED_KEYWORDS = listOf(
        "電波",
        "signal",
        "フル",
        "通知",
        "notification",
        "バッテリー",
        "battery",
        "残量",
        "明るさ"
    )

    // クイック設定の「インターネット」タイル探索時の除外語句
    val QS_INTERNET_EXCLUDED_KEYWORDS = STATUS_BAR_EXCLUDED_KEYWORDS + listOf(
        "アクセスポイント",
        "Hotspot",
        "Bluetooth",
        "USB"
    )

    val DEFAULT_WIFI_KEYWORDS = listOf(
        "Wi-Fi を使用",
        "Use Wi-Fi",
        "Wi-Fi",
        "インターネット",
        "Internet"
    )

    // インターネットダイアログ（QSの「インターネット」タップ後）内の Wi-Fi スイッチ専用
    val DEFAULT_WIFI_DIALOG_KEYWORDS = listOf(
        "Wi-Fi を使用",
        "Use Wi-Fi",
        "Wi-Fi"
    )

    val WIFI_DIALOG_EXCLUDED_KEYWORDS = listOf(
        "モバイル",
        "Mobile",
        "SIM",
        "アクセスポイント",
        "Hotspot",
        "テザリング"
    ) + STATUS_BAR_EXCLUDED_KEYWORDS

    private val ON_STATE_TOKENS = listOf("オン", "on", "有効", "接続済み", "active", "enabled", "connected")
    private val OFF_STATE_TOKENS = listOf("オフ", "off", "無効", "未接続", "inactive", "disabled", "disconnected")

    private val HYPHEN_REGEX = Regex("[\u2010\u2011\u2012\u2013\u2014\u2015\u2212\uFF0D]")
    private val WHITESPACE_REGEX = Regex("[\\s\\u00A0\\u3000]+")

    /**
     * Pixel 日本語 UI のノーブレークハイフン (U+2011: Wi‑Fi) や
     * 全角/半角スペース有無の揺れを吸収するための正規化関数。
     */
    fun normalizeForMatch(raw: String): String {
        return raw
            .replace(HYPHEN_REGEX, "-")
            .replace(WHITESPACE_REGEX, "")
            .lowercase()
    }

    fun buildKeywords(customKeywords: List<String>, defaults: List<String>): List<String> {
        return (customKeywords.map { it.trim() }.filter { it.isNotEmpty() } + defaults).distinct()
    }

    /**
     * 設定画面（TetherSettings / WifiTetherSettings / Wi-Fi設定パネル）向けの探索ロジック。
     */
    fun matchSettingsToggle(
        root: UiNodeSnapshot,
        desiredEnabled: Boolean,
        keywords: List<String>,
        excludedKeywords: List<String> = emptyList(),
        allowGenericSingleSwitch: Boolean = false
    ): MatchDecision {
        for (keyword in keywords) {
            val decision = matchSingleKeywordInSettings(root, desiredEnabled, keyword, excludedKeywords)
            if (decision != null) return decision
        }

        if (allowGenericSingleSwitch) {
            val switches = collectCheckableSwitches(root)
            if (switches.size == 1) {
                val sw = switches.first()
                return if (sw.isChecked == desiredEnabled) {
                    MatchDecision.AlreadyInTargetState(sw.combinedLabels().firstOrNull() ?: "Switch", sw.nodeId)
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
        keyword: String,
        excludedKeywords: List<String>
    ): MatchDecision? {
        // 1. ノード自身がラベル一致かつ checkable（MainSwitchBar / Switch 単体）
        val selfCheckable = dfsFind(root) { n ->
            n.isCheckable &&
                n.isEnabled &&
                nodeMatchesKeyword(n, keyword) &&
                !nodeMatchesAnyKeyword(n, excludedKeywords)
        }
        if (selfCheckable != null) {
            return if (selfCheckable.isChecked == desiredEnabled) {
                MatchDecision.AlreadyInTargetState(keyword, selfCheckable.nodeId)
            } else {
                MatchDecision.ClickToggle(selfCheckable.nodeId, keyword)
            }
        }

        // 2. キーワードを含み「Switch をちょうど1つ内包する」最も深いクリック可能な行を最優先で探索
        //    （InternetDialog 内に Switch 無しの「Wi-Fi設定」等があってもトグル行を確実に優先する）
        val rowWithSwitch = findDeepestClickableWithSingleSwitch(root, keyword, excludedKeywords)
        if (rowWithSwitch != null) {
            val (row, sw) = rowWithSwitch
            val clickTarget = if (sw.isClickable && sw.isEnabled) sw.nodeId else row.nodeId
            return if (sw.isChecked == desiredEnabled) {
                MatchDecision.AlreadyInTargetState(keyword, clickTarget)
            } else {
                MatchDecision.ClickToggle(clickTarget, keyword)
            }
        }

        // 3. クリック可能でない行コンテナ（LinearLayout内にTextView + Switch等）の最小一致を探索
        val containerMatch = searchNonRowContainerWithSwitch(root, keyword, excludedKeywords)
        if (containerMatch != null) {
            val (clickId, sw) = containerMatch
            return if (sw.isChecked == desiredEnabled) {
                MatchDecision.AlreadyInTargetState(keyword, clickId)
            } else {
                MatchDecision.ClickToggle(clickId, keyword)
            }
        }

        // 4. Switch を持たないクリック可能行 → サブ画面へのナビゲーション行（例: Pixelの「Wi-Fi アクセスポイント」行）
        val deepestClickableRow = findDeepestClickableContainingKeyword(root, keyword, excludedKeywords)
        if (deepestClickableRow != null && collectCheckableSwitches(deepestClickableRow).isEmpty()) {
            return MatchDecision.NavigateIntoSubscreen(deepestClickableRow.nodeId, keyword)
        }

        return null
    }

    /**
     * クイック設定パネル（Quick Settings）のタイル探索ロジック。
     * Pixel (Android 14〜16) の QSTileViewImpl は「親コンテナが clickable で、子 TextView にラベルがある」
     * 構造のため、親タイルコンテナ単位で最深一致を優先して状態判定・クリック対象を特定する。
     */
    fun matchQuickSettingsTile(
        root: UiNodeSnapshot,
        desiredEnabled: Boolean,
        keywords: List<String>,
        excludedKeywords: List<String> = emptyList()
    ): MatchDecision {
        // 1. 優先キーワード順に「キーワードをサブツリーに含む最も深いクリック可能タイルコンテナ」を探す
        for (keyword in keywords) {
            val tileContainer = findDeepestClickableContainingKeyword(root, keyword, excludedKeywords)
            if (tileContainer != null) {
                val currentState = inferTileStateDeep(tileContainer)
                if (currentState != null && currentState == desiredEnabled) {
                    return MatchDecision.AlreadyInTargetState(keyword, tileContainer.nodeId)
                }
                return MatchDecision.ClickToggle(tileContainer.nodeId, keyword)
            }
        }

        // 2. フォールバック: クリック属性を持たないテキストノード（clickNodeOrParentで親をタップ）
        val candidates = mutableListOf<Pair<UiNodeSnapshot, String>>()
        collectMatchingNodes(root, keywords, excludedKeywords, candidates)
        val best = candidates.firstOrNull { (node, _) -> node.isEnabled }
            ?: return MatchDecision.NotFound

        val (node, label) = best
        val currentState = inferTileStateDeep(node)
        if (currentState != null && currentState == desiredEnabled) {
            return MatchDecision.AlreadyInTargetState(label, node.nodeId)
        }
        return MatchDecision.ClickToggle(node.nodeId, label)
    }

    /**
     * クイック設定の「インターネット」タイルなど、現在状態に関わらず開くためにタップするタイル (ID, 検出ラベル) を取得する。
     */
    fun findQuickSettingsTileNode(
        root: UiNodeSnapshot,
        keywords: List<String>,
        excludedKeywords: List<String> = emptyList()
    ): Pair<Int, String>? {
        for (keyword in keywords) {
            val tileContainer = findDeepestClickableContainingKeyword(root, keyword, excludedKeywords)
            if (tileContainer != null) {
                val label = extractVisibleLabels(tileContainer, limit = 3).joinToString(" / ")
                    .ifEmpty { keyword }
                return tileContainer.nodeId to label
            }
        }
        val candidates = mutableListOf<Pair<UiNodeSnapshot, String>>()
        collectMatchingNodes(root, keywords, excludedKeywords, candidates)
        val best = candidates.firstOrNull { (node, _) -> node.isEnabled } ?: return null
        val label = best.first.combinedLabels().firstOrNull() ?: best.second
        return best.first.nodeId to label
    }

    /**
     * デバッグ・診断ログ用: クリック可能なタイル・スイッチのラベルを優先して重複除去抽出する。
     */
    fun extractVisibleLabels(root: UiNodeSnapshot, limit: Int = 30): List<String> {
        val clickableLabels = LinkedHashSet<String>()
        val otherLabels = LinkedHashSet<String>()

        fun walk(node: UiNodeSnapshot, insideClickable: Boolean) {
            val isClick = insideClickable || node.isClickable || node.isCheckable
            node.combinedLabels().forEach { label ->
                val clean = label.replace("\n", " ").trim()
                if (clean.isNotEmpty() && clean.length <= 40) {
                    val isStatusNoise = clean.endsWith("の通知:") || clean.contains("の通知:")
                    if (!isStatusNoise) {
                        if (isClick) {
                            if (clickableLabels.size < limit) clickableLabels += clean
                        } else {
                            if (otherLabels.size < limit) otherLabels += clean
                        }
                    }
                }
            }
            node.children.forEach { walk(it, isClick) }
        }
        walk(root, false)

        val merged = LinkedHashSet<String>()
        merged += clickableLabels
        for (item in otherLabels) {
            if (merged.size >= limit) break
            merged += item
        }
        return merged.take(limit)
    }

    fun inferTileStateDeep(node: UiNodeSnapshot): Boolean? {
        inferTileState(node)?.let { return it }
        // 子ノード（Pixel QSタイルのサブテキスト「オン」「オフ」等）から状態を推定
        val childLabels = mutableListOf<String>()
        fun walk(n: UiNodeSnapshot) {
            n.combinedLabels().forEach { childLabels += it }
            n.children.forEach(::walk)
        }
        walk(node)
        val joined = childLabels.joinToString(" ").lowercase()
        val hasOff = OFF_STATE_TOKENS.any { token ->
            Regex("(^|\\s|,|、|\\.|。)${Regex.escape(token)}($|\\s|,|、|\\.|。)").containsMatchIn(joined) ||
                joined == token
        }
        val hasOn = ON_STATE_TOKENS.any { token ->
            Regex("(^|\\s|,|、|\\.|。)${Regex.escape(token)}($|\\s|,|、|\\.|。)").containsMatchIn(joined) ||
                joined == token
        }
        if (hasOff && !hasOn) return false
        if (hasOn && !hasOff) return true
        return null
    }

    fun inferTileState(node: UiNodeSnapshot): Boolean? {
        if (node.isCheckable) return node.isChecked

        val stateText = listOfNotNull(node.stateDescription, node.contentDescription)
            .joinToString(" ")
            .lowercase()

        if (stateText.isNotBlank()) {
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

        val childSwitch = collectCheckableSwitches(node).firstOrNull()
        if (childSwitch != null) return childSwitch.isChecked

        if (node.isSelected) return true
        return null
    }

    private fun findDeepestClickableWithSingleSwitch(
        node: UiNodeSnapshot,
        keyword: String,
        excludedKeywords: List<String>
    ): Pair<UiNodeSnapshot, UiNodeSnapshot>? {
        for (child in node.children) {
            val deeper = findDeepestClickableWithSingleSwitch(child, keyword, excludedKeywords)
            if (deeper != null) return deeper
        }
        val clickableChildRows = node.children.count { it.isClickable && !it.isCheckable }
        if (clickableChildRows >= 2) return null

        if (node.isClickable &&
            node.isEnabled &&
            subtreeMatchesKeyword(node, keyword) &&
            !subtreeMatchesAnyKeyword(node, excludedKeywords)
        ) {
            val switches = collectCheckableSwitches(node)
            if (switches.size == 1) {
                return node to switches.first()
            }
        }
        return null
    }

    private fun findDeepestClickableContainingKeyword(
        node: UiNodeSnapshot,
        keyword: String,
        excludedKeywords: List<String>
    ): UiNodeSnapshot? {
        for (child in node.children) {
            val deeper = findDeepestClickableContainingKeyword(child, keyword, excludedKeywords)
            if (deeper != null) return deeper
        }
        if (node.isClickable &&
            node.isEnabled &&
            subtreeMatchesKeyword(node, keyword) &&
            !subtreeMatchesAnyKeyword(node, excludedKeywords)
        ) {
            return node
        }
        return null
    }

    private fun searchNonRowContainerWithSwitch(
        node: UiNodeSnapshot,
        keyword: String,
        excludedKeywords: List<String>
    ): Pair<Int, UiNodeSnapshot>? {
        for (child in node.children) {
            val deeper = searchNonRowContainerWithSwitch(child, keyword, excludedKeywords)
            if (deeper != null) return deeper
        }
        val clickableChildRows = node.children.count { it.isClickable && !it.isCheckable }
        if (clickableChildRows >= 2) return null

        val switches = collectCheckableSwitches(node)
        if (switches.size == 1 &&
            subtreeMatchesKeyword(node, keyword) &&
            !subtreeMatchesAnyKeyword(node, excludedKeywords)
        ) {
            val sw = switches.first()
            val clickTarget = if (sw.isClickable && sw.isEnabled) sw.nodeId else node.nodeId
            return clickTarget to sw
        }
        return null
    }

    private fun collectMatchingNodes(
        root: UiNodeSnapshot,
        keywords: List<String>,
        excludedKeywords: List<String>,
        out: MutableList<Pair<UiNodeSnapshot, String>>
    ) {
        for (keyword in keywords) {
            collectForSingleKeyword(root, keyword, excludedKeywords, out)
        }
    }

    private fun collectForSingleKeyword(
        node: UiNodeSnapshot,
        keyword: String,
        excludedKeywords: List<String>,
        out: MutableList<Pair<UiNodeSnapshot, String>>
    ) {
        if (nodeMatchesKeyword(node, keyword) && !subtreeMatchesAnyKeyword(node, excludedKeywords)) {
            out += node to keyword
        }
        for (child in node.children) {
            collectForSingleKeyword(child, keyword, excludedKeywords, out)
        }
    }

    private fun collectCheckableSwitches(node: UiNodeSnapshot): List<UiNodeSnapshot> {
        val checkableNodes = mutableListOf<UiNodeSnapshot>()
        val classMatchedNodes = mutableListOf<UiNodeSnapshot>()
        fun walk(n: UiNodeSnapshot) {
            if (n.isCheckable) {
                checkableNodes += n
            } else {
                val isSwitchClass = n.className?.contains("Switch", ignoreCase = true) == true ||
                    n.className?.contains("CheckBox", ignoreCase = true) == true ||
                    n.className?.contains("ToggleButton", ignoreCase = true) == true
                if (isSwitchClass) {
                    classMatchedNodes += n
                }
            }
            n.children.forEach(::walk)
        }
        walk(node)
        // 実際に isCheckable=true な Switch を最優先し、見つからないときのみクラス名一致を使う
        return if (checkableNodes.isNotEmpty()) checkableNodes else classMatchedNodes
    }

    private fun subtreeMatchesKeyword(node: UiNodeSnapshot, keyword: String): Boolean {
        if (nodeMatchesKeyword(node, keyword)) return true
        return node.children.any { subtreeMatchesKeyword(it, keyword) }
    }

    private fun subtreeMatchesAnyKeyword(node: UiNodeSnapshot, keywords: List<String>): Boolean {
        if (keywords.isEmpty()) return false
        if (nodeMatchesAnyKeyword(node, keywords)) return true
        return node.children.any { subtreeMatchesAnyKeyword(it, keywords) }
    }

    private fun nodeMatchesAnyKeyword(node: UiNodeSnapshot, keywords: List<String>): Boolean {
        if (keywords.isEmpty()) return false
        return keywords.any { nodeMatchesKeyword(node, it) }
    }

    private fun nodeMatchesKeyword(node: UiNodeSnapshot, keyword: String): Boolean {
        val normalizedKey = normalizeForMatch(keyword)
        if (normalizedKey.isEmpty()) return false
        return node.combinedLabels().any { label ->
            normalizeForMatch(label).contains(normalizedKey)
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
