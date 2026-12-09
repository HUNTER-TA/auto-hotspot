package com.btautotether.app.accessibility

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessibilityNodeMatcherTest {

    @Test
    fun navigatesIntoWifiHotspotSubscreenOnPixelJapaneseTetherSettings() {
        val root = UiNodeSnapshot(
            nodeId = 1,
            className = "android.widget.FrameLayout",
            children = listOf(
                UiNodeSnapshot(
                    nodeId = 2,
                    className = "android.widget.LinearLayout",
                    isClickable = true,
                    children = listOf(
                        UiNodeSnapshot(nodeId = 3, text = "Wi-Fi アクセスポイント"),
                        UiNodeSnapshot(nodeId = 4, text = "OFF")
                    )
                ),
                UiNodeSnapshot(
                    nodeId = 5,
                    className = "android.widget.LinearLayout",
                    isClickable = true,
                    children = listOf(
                        UiNodeSnapshot(nodeId = 6, text = "USB テザリング"),
                        UiNodeSnapshot(nodeId = 7, className = "android.widget.Switch", isCheckable = true, isChecked = false)
                    )
                )
            )
        )

        val decision = AccessibilityNodeMatcher.matchSettingsToggle(
            root = root,
            desiredEnabled = true,
            keywords = AccessibilityNodeMatcher.DEFAULT_HOTSPOT_KEYWORDS
        )

        assertTrue(decision is MatchDecision.NavigateIntoSubscreen)
        assertEquals(2, (decision as MatchDecision.NavigateIntoSubscreen).targetNodeId)
    }

    @Test
    fun togglesHotspotMainSwitchOnlyWhenStateDiffers() {
        fun buildSubscreen(isChecked: Boolean) = UiNodeSnapshot(
            nodeId = 1,
            children = listOf(
                UiNodeSnapshot(
                    nodeId = 10,
                    className = "android.widget.LinearLayout",
                    isClickable = true,
                    children = listOf(
                        UiNodeSnapshot(nodeId = 11, text = "Wi-Fi アクセスポイントを使用"),
                        UiNodeSnapshot(
                            nodeId = 12,
                            className = "android.widget.Switch",
                            isCheckable = true,
                            isChecked = isChecked,
                            isClickable = true
                        )
                    )
                )
            )
        )

        // OFF → ON を要求: クリックする
        val turnOn = AccessibilityNodeMatcher.matchSettingsToggle(
            root = buildSubscreen(isChecked = false),
            desiredEnabled = true,
            keywords = AccessibilityNodeMatcher.DEFAULT_HOTSPOT_KEYWORDS
        )
        assertTrue(turnOn is MatchDecision.ClickToggle)
        assertEquals(12, (turnOn as MatchDecision.ClickToggle).targetNodeId)

        // 既に ON → ON を要求: 誤トグルせず AlreadyInTargetState
        val alreadyOn = AccessibilityNodeMatcher.matchSettingsToggle(
            root = buildSubscreen(isChecked = true),
            desiredEnabled = true,
            keywords = AccessibilityNodeMatcher.DEFAULT_HOTSPOT_KEYWORDS
        )
        assertTrue(alreadyOn is MatchDecision.AlreadyInTargetState)
    }

    @Test
    fun matchesEnglishUiAndCustomKeywords() {
        val root = UiNodeSnapshot(
            nodeId = 1,
            children = listOf(
                UiNodeSnapshot(
                    nodeId = 20,
                    isClickable = true,
                    children = listOf(
                        UiNodeSnapshot(nodeId = 21, text = "My Custom AP Label"),
                        UiNodeSnapshot(nodeId = 22, className = "android.widget.Switch", isCheckable = true, isChecked = false, isClickable = true)
                    )
                )
            )
        )

        val keywords = AccessibilityNodeMatcher.buildKeywords(
            customKeywords = listOf("My Custom AP Label"),
            defaults = AccessibilityNodeMatcher.DEFAULT_HOTSPOT_KEYWORDS
        )
        val decision = AccessibilityNodeMatcher.matchSettingsToggle(root, desiredEnabled = true, keywords = keywords)
        assertTrue(decision is MatchDecision.ClickToggle)
        assertEquals(22, (decision as MatchDecision.ClickToggle).targetNodeId)
    }

    @Test
    fun matchesQuickSettingsHotspotTileStateAccurately() {
        val qsRoot = UiNodeSnapshot(
            nodeId = 1,
            children = listOf(
                UiNodeSnapshot(
                    nodeId = 30,
                    contentDescription = "アクセスポイント",
                    stateDescription = "オフ",
                    isClickable = true,
                    isEnabled = true
                ),
                UiNodeSnapshot(
                    nodeId = 31,
                    contentDescription = "インターネット",
                    stateDescription = "オン",
                    isClickable = true,
                    isEnabled = true
                )
            )
        )

        val needOn = AccessibilityNodeMatcher.matchQuickSettingsTile(
            root = qsRoot,
            desiredEnabled = true,
            keywords = AccessibilityNodeMatcher.DEFAULT_HOTSPOT_KEYWORDS
        )
        assertTrue(needOn is MatchDecision.ClickToggle)
        assertEquals(30, (needOn as MatchDecision.ClickToggle).targetNodeId)

        val needOff = AccessibilityNodeMatcher.matchQuickSettingsTile(
            root = qsRoot,
            desiredEnabled = false,
            keywords = AccessibilityNodeMatcher.DEFAULT_HOTSPOT_KEYWORDS
        )
        assertTrue(needOff is MatchDecision.AlreadyInTargetState)
    }

    @Test
    fun matchesNonBreakingHyphenWifiHotspotAndNeverSelectsBluetoothTethering() {
        // Pixel 日本語実機の「アクセスポイントとテザリング」画面を再現:
        // Wi-Fi 部分に U+2011 (NON-BREAKING HYPHEN) を使用し、下に Bluetooth テザリングの Switch があるケース
        val root = UiNodeSnapshot(
            nodeId = 1,
            children = listOf(
                UiNodeSnapshot(
                    nodeId = 2,
                    isClickable = true,
                    children = listOf(
                        UiNodeSnapshot(nodeId = 3, text = "Wi\u2011Fi アクセスポイント"),
                        UiNodeSnapshot(nodeId = 4, text = "OFF")
                    )
                ),
                UiNodeSnapshot(
                    nodeId = 5,
                    isClickable = true,
                    children = listOf(
                        UiNodeSnapshot(nodeId = 6, text = "USB テザリング"),
                        UiNodeSnapshot(nodeId = 7, className = "android.widget.Switch", isCheckable = true, isChecked = false, isClickable = true)
                    )
                ),
                UiNodeSnapshot(
                    nodeId = 8,
                    isClickable = true,
                    children = listOf(
                        UiNodeSnapshot(nodeId = 9, text = "Bluetooth テザリング"),
                        UiNodeSnapshot(nodeId = 10, className = "android.widget.Switch", isCheckable = true, isChecked = false, isClickable = true)
                    )
                )
            )
        )

        // Wi-Fi アクセスポイント選択時: 絶対に Bluetooth テザリング (node 10) を押さず、Wi-Fi アクセスポイント (node 2) へ遷移
        val wifiDecision = AccessibilityNodeMatcher.matchSettingsToggle(
            root = root,
            desiredEnabled = true,
            keywords = AccessibilityNodeMatcher.DEFAULT_HOTSPOT_KEYWORDS,
            excludedKeywords = AccessibilityNodeMatcher.WIFI_HOTSPOT_EXCLUDED_KEYWORDS
        )
        assertTrue(wifiDecision is MatchDecision.NavigateIntoSubscreen)
        assertEquals(2, (wifiDecision as MatchDecision.NavigateIntoSubscreen).targetNodeId)

        // Bluetooth テザリング選択時: Bluetooth テザリングの Switch (node 10) を確実にクリック
        val btDecision = AccessibilityNodeMatcher.matchSettingsToggle(
            root = root,
            desiredEnabled = true,
            keywords = AccessibilityNodeMatcher.DEFAULT_BT_TETHER_KEYWORDS,
            excludedKeywords = AccessibilityNodeMatcher.BT_TETHER_EXCLUDED_KEYWORDS
        )
        assertTrue(btDecision is MatchDecision.ClickToggle)
        assertEquals(10, (btDecision as MatchDecision.ClickToggle).targetNodeId)
    }

    @Test
    fun matchesPixelQSTileContainerWithChildLabelAndStateText() {
        // Pixel Android 15/16 の QSTileViewImpl 構造を再現:
        // 親タイル (node 40) が clickable で、子 TextView にラベルと状態が分かれている
        val qsRoot = UiNodeSnapshot(
            nodeId = 1,
            children = listOf(
                UiNodeSnapshot(
                    nodeId = 40,
                    className = "android.widget.LinearLayout",
                    isClickable = true,
                    isEnabled = true,
                    children = listOf(
                        UiNodeSnapshot(nodeId = 41, text = "アクセス ポイント"),
                        UiNodeSnapshot(nodeId = 42, text = "オフ")
                    )
                ),
                UiNodeSnapshot(
                    nodeId = 50,
                    className = "android.widget.LinearLayout",
                    isClickable = true,
                    isEnabled = true,
                    children = listOf(
                        UiNodeSnapshot(nodeId = 51, text = "インターネット"),
                        UiNodeSnapshot(nodeId = 52, text = "MyHomeWiFi")
                    )
                )
            )
        )

        val turnOn = AccessibilityNodeMatcher.matchQuickSettingsTile(
            root = qsRoot,
            desiredEnabled = true,
            keywords = AccessibilityNodeMatcher.DEFAULT_HOTSPOT_KEYWORDS,
            excludedKeywords = AccessibilityNodeMatcher.WIFI_HOTSPOT_EXCLUDED_KEYWORDS
        )
        assertTrue(turnOn is MatchDecision.ClickToggle)
        assertEquals(40, (turnOn as MatchDecision.ClickToggle).targetNodeId)

        val alreadyOff = AccessibilityNodeMatcher.matchQuickSettingsTile(
            root = qsRoot,
            desiredEnabled = false,
            keywords = AccessibilityNodeMatcher.DEFAULT_HOTSPOT_KEYWORDS,
            excludedKeywords = AccessibilityNodeMatcher.WIFI_HOTSPOT_EXCLUDED_KEYWORDS
        )
        assertTrue(alreadyOff is MatchDecision.AlreadyInTargetState)
    }

    @Test
    fun enablesWifiInPixelInternetDialogWithoutTouchingMobileDataSwitch() {
        // Pixel のクイック設定「インターネット」タップ後に開く InternetDialog 構造を再現
        val internetDialog = UiNodeSnapshot(
            nodeId = 1,
            children = listOf(
                UiNodeSnapshot(nodeId = 2, text = "インターネット"),
                UiNodeSnapshot(
                    nodeId = 10,
                    isClickable = true,
                    children = listOf(
                        UiNodeSnapshot(nodeId = 11, text = "モバイルデータ"),
                        UiNodeSnapshot(
                            nodeId = 12,
                            className = "android.widget.Switch",
                            isCheckable = true,
                            isChecked = true,
                            isClickable = true
                        )
                    )
                ),
                UiNodeSnapshot(
                    nodeId = 20,
                    isClickable = true,
                    children = listOf(
                        UiNodeSnapshot(nodeId = 21, text = "Wi\u2011Fi"),
                        UiNodeSnapshot(
                            nodeId = 22,
                            className = "android.widget.Switch",
                            isCheckable = true,
                            isChecked = false,
                            isClickable = true
                        )
                    )
                )
            )
        )

        val turnWifiOn = AccessibilityNodeMatcher.matchSettingsToggle(
            root = internetDialog,
            desiredEnabled = true,
            keywords = AccessibilityNodeMatcher.DEFAULT_WIFI_DIALOG_KEYWORDS,
            excludedKeywords = AccessibilityNodeMatcher.WIFI_DIALOG_EXCLUDED_KEYWORDS,
            allowGenericSingleSwitch = true
        )
        assertTrue(turnWifiOn is MatchDecision.ClickToggle)
        assertEquals(22, (turnWifiOn as MatchDecision.ClickToggle).targetNodeId)
    }

    @Test
    fun prioritizesWifiSwitchRowOverNonSwitchWifiButtonAndPreservesNodeIdOnAlreadyInTargetState() {
        val internetDialog = UiNodeSnapshot(
            nodeId = 1,
            children = listOf(
                // Switch 無しのボタンが先に出てきても誤って NavigateIntoSubscreen にしない
                UiNodeSnapshot(
                    nodeId = 10,
                    isClickable = true,
                    children = listOf(
                        UiNodeSnapshot(nodeId = 11, text = "Wi-Fi を共有")
                    )
                ),
                // 本命の Wi-Fi トグル行
                UiNodeSnapshot(
                    nodeId = 20,
                    isClickable = true,
                    children = listOf(
                        UiNodeSnapshot(nodeId = 21, text = "Wi\u2011Fi"),
                        UiNodeSnapshot(
                            nodeId = 22,
                            className = "android.widget.Switch",
                            isCheckable = true,
                            isChecked = false,
                            isClickable = true
                        )
                    )
                )
            )
        )

        val decision = AccessibilityNodeMatcher.matchSettingsToggle(
            root = internetDialog,
            desiredEnabled = false,
            keywords = AccessibilityNodeMatcher.DEFAULT_WIFI_DIALOG_KEYWORDS,
            excludedKeywords = AccessibilityNodeMatcher.WIFI_DIALOG_EXCLUDED_KEYWORDS
        )
        assertTrue(decision is MatchDecision.AlreadyInTargetState)
        assertEquals(22, (decision as MatchDecision.AlreadyInTargetState).targetNodeId)
    }

    @Test
    fun ignoresStatusBarWifiSignalIconAndSelectsActualInternetTile() {
        // 実機ログ再現: ステータスバーに「Wi-Fiの電波はフルです。」があり、下に本物の「インターネット」タイルがあるケース
        val qsRoot = UiNodeSnapshot(
            nodeId = 1,
            children = listOf(
                UiNodeSnapshot(
                    nodeId = 10,
                    contentDescription = "Wi-Fiの電波はフルです。",
                    isClickable = true,
                    isEnabled = true
                ),
                UiNodeSnapshot(
                    nodeId = 20,
                    isClickable = true,
                    isEnabled = true,
                    children = listOf(
                        UiNodeSnapshot(nodeId = 21, text = "インターネット"),
                        UiNodeSnapshot(nodeId = 22, text = "MyHomeWiFi")
                    )
                )
            )
        )

        val tile = AccessibilityNodeMatcher.findQuickSettingsTileNode(
            root = qsRoot,
            keywords = listOf("インターネット", "Internet", "Wi-Fi"),
            excludedKeywords = AccessibilityNodeMatcher.QS_INTERNET_EXCLUDED_KEYWORDS
        )
        assertEquals(20, tile?.first)

        // 「インターネット」タイルがないページでもステータスバーの「Wi-Fiの電波はフルです。」には絶対に誤爆しない
        val statusBarOnly = UiNodeSnapshot(
            nodeId = 1,
            children = listOf(
                UiNodeSnapshot(
                    nodeId = 10,
                    contentDescription = "Wi-Fiの電波はフルです。",
                    isClickable = true,
                    isEnabled = true
                )
            )
        )
        val noMatch = AccessibilityNodeMatcher.findQuickSettingsTileNode(
            root = statusBarOnly,
            keywords = listOf("インターネット", "Internet", "Wi-Fi"),
            excludedKeywords = AccessibilityNodeMatcher.QS_INTERNET_EXCLUDED_KEYWORDS
        )
        assertEquals(null, noMatch)
    }

    @Test
    fun infersAndroid16SplitWifiTileOnAndOffStatesFromRealPixelLabels() {
        val tileOn = UiNodeSnapshot(
            nodeId = 10,
            isClickable = true,
            children = listOf(
                UiNodeSnapshot(nodeId = 11, text = "ON"),
                UiNodeSnapshot(nodeId = 12, contentDescription = "Wi-Fi,Air-HUNTER_Prv")
            )
        )
        val tileOff = UiNodeSnapshot(
            nodeId = 20,
            isClickable = true,
            children = listOf(
                UiNodeSnapshot(nodeId = 21, text = "OFF"),
                UiNodeSnapshot(nodeId = 22, contentDescription = "Wi-Fi,利用できるネットワークがあります")
            )
        )

        assertEquals(true, AccessibilityNodeMatcher.inferTileStateDeep(tileOn))
        assertEquals(false, AccessibilityNodeMatcher.inferTileStateDeep(tileOff))
    }
}
