package com.btautotether.app.domain

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlBackendRouterTest {

    private class StubBackend(
        override val backendType: ResolvedBackendType,
        var wifiResult: ActionResult = ActionResult.Success(),
        var tetherResult: ActionResult = ActionResult.Success()
    ) : ControlBackend {
        var wifiCallCount = 0
        var tetherCallCount = 0

        override fun requiresUnlockedScreenForWifi(): Boolean = backendType == ResolvedBackendType.ACCESSIBILITY
        override fun requiresUnlockedScreenForTethering(): Boolean = backendType == ResolvedBackendType.ACCESSIBILITY

        override suspend fun setWifiEnabled(enabled: Boolean): ActionResult {
            wifiCallCount++
            return wifiResult
        }

        override suspend fun setTetheringEnabled(type: TetheringType, enabled: Boolean): ActionResult {
            tetherCallCount++
            return tetherResult
        }
    }

    @Test
    fun autoModeResolvesInPriorityOrder() {
        val router = ControlBackendRouter(
            StubBackend(ResolvedBackendType.ROOT),
            StubBackend(ResolvedBackendType.SHIZUKU_HYBRID),
            StubBackend(ResolvedBackendType.ACCESSIBILITY),
            StubBackend(ResolvedBackendType.NOTIFICATION_ONLY)
        )

        assertEquals(
            ResolvedBackendType.ROOT,
            router.resolveBackendType(
                ControlModePreference.AUTO,
                EnvironmentCapabilities(
                    rootAvailable = true,
                    shizukuRunning = true,
                    shizukuPermissionGranted = true,
                    accessibilityServiceEnabled = true
                )
            )
        )

        assertEquals(
            ResolvedBackendType.SHIZUKU_HYBRID,
            router.resolveBackendType(
                ControlModePreference.AUTO,
                EnvironmentCapabilities(
                    rootAvailable = false,
                    shizukuRunning = true,
                    shizukuPermissionGranted = true,
                    accessibilityServiceEnabled = true
                )
            )
        )

        assertEquals(
            ResolvedBackendType.ACCESSIBILITY,
            router.resolveBackendType(
                ControlModePreference.AUTO,
                EnvironmentCapabilities(
                    rootAvailable = false,
                    shizukuRunning = true,
                    shizukuPermissionGranted = false,
                    accessibilityServiceEnabled = true
                )
            )
        )

        assertEquals(
            ResolvedBackendType.NOTIFICATION_ONLY,
            router.resolveBackendType(
                ControlModePreference.AUTO,
                EnvironmentCapabilities()
            )
        )
    }

    @Test
    fun shizukuHybridFallsBackToAccessibilityWhenTetheringDenied() = runTest {
        val root = StubBackend(ResolvedBackendType.ROOT)
        val shizuku = StubBackend(
            ResolvedBackendType.SHIZUKU_HYBRID,
            wifiResult = ActionResult.Success("shizuku wifi ok"),
            tetherResult = ActionResult.Failed("TETHER_PRIVILEGED denied", permissionDenied = true)
        )
        val a11y = StubBackend(
            ResolvedBackendType.ACCESSIBILITY,
            tetherResult = ActionResult.Success("a11y tether ok")
        )
        val notif = StubBackend(ResolvedBackendType.NOTIFICATION_ONLY)
        val router = ControlBackendRouter(root, shizuku, a11y, notif)

        val caps = EnvironmentCapabilities(
            rootAvailable = false,
            shizukuRunning = true,
            shizukuPermissionGranted = true,
            accessibilityServiceEnabled = true
        )

        // Wi-Fi は Shizuku で画面操作なしに成功
        val (wifiBackend, wifiRes) = router.setWifiEnabled(false, ControlModePreference.AUTO, caps)
        assertEquals(ResolvedBackendType.SHIZUKU_HYBRID, wifiBackend)
        assertTrue(wifiRes is ActionResult.Success)
        assertEquals(1, shizuku.wifiCallCount)
        assertEquals(0, a11y.wifiCallCount)

        // テザリングは Shizuku 拒否後に Accessibility へ自動フォールバックして成功
        val (tetherBackend, tetherRes) = router.setTetheringEnabled(
            TetheringType.WIFI_HOTSPOT,
            true,
            ControlModePreference.AUTO,
            caps
        )
        assertEquals(ResolvedBackendType.ACCESSIBILITY, tetherBackend)
        assertTrue(tetherRes is ActionResult.Success)
        assertEquals(1, shizuku.tetherCallCount)
        assertEquals(1, a11y.tetherCallCount)
        assertEquals(0, notif.tetherCallCount)
    }
}
