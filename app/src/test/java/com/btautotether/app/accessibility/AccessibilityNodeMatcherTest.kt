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
}
