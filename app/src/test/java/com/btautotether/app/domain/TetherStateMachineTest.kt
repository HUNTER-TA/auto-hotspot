package com.btautotether.app.domain

import com.btautotether.app.data.AppSettings
import com.btautotether.app.data.WifiSnapshot
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TetherStateMachineTest {

    private class FakeHost(
        var settings: AppSettings = AppSettings(
            targetDeviceAddresses = setOf("AA:BB:CC:DD:EE:01", "AA:BB:CC:DD:EE:02"),
            connectDebounceSec = 2,
            disconnectGraceSec = 10,
            wifiToTetherDelayMs = 800L
        ),
        var wifiOn: Boolean = true,
        var tetherOn: Boolean = false,
        var locked: Boolean = false,
        var backendType: ResolvedBackendType = ResolvedBackendType.ROOT,
        var needsUnlock: Boolean = false
    ) : StateMachineHost {

        var snapshot: WifiSnapshot = WifiSnapshot()
        var deferOnNextConnectExecute: Boolean = false
        val connectCalls = mutableListOf<Triple<Boolean, Boolean, Long>>()
        val disconnectCalls = mutableListOf<Pair<Boolean, Boolean>>()
        val logs = mutableListOf<String>()

        override fun currentSettings(): AppSettings = settings
        override fun loadSnapshot(): WifiSnapshot = snapshot
        override fun saveSnapshot(snapshot: WifiSnapshot) {
            this.snapshot = snapshot
        }

        override fun clearSnapshot() {
            snapshot = WifiSnapshot()
        }

        override fun isWifiEnabled(): Boolean = wifiOn
        override fun isTetheringEnabled(): Boolean = tetherOn
        override fun isKeyguardLocked(): Boolean = locked
        override fun resolveBackendType(): ResolvedBackendType = backendType
        override fun requiresUnlockedScreen(disableWifi: Boolean, toggleTethering: Boolean): Boolean = needsUnlock

        override suspend fun executeConnectSequence(
            disableWifi: Boolean,
            enableTethering: Boolean,
            wifiToTetherDelayMs: Long
        ): SequenceExecutionResult {
            connectCalls += Triple(disableWifi, enableTethering, wifiToTetherDelayMs)
            if (deferOnNextConnectExecute) {
                deferOnNextConnectExecute = false
                return SequenceExecutionResult(
                    wifiResult = ActionResult.DeferredUntilUnlock("lockscreen QS requires unlock"),
                    tetheringResult = null,
                    usedBackend = backendType,
                    deferredUntilUnlock = true
                )
            }
            if (disableWifi) wifiOn = false
            if (enableTethering) tetherOn = true
            return SequenceExecutionResult(
                wifiResult = if (disableWifi) ActionResult.Success() else null,
                tetheringResult = if (enableTethering) ActionResult.Success() else null,
                usedBackend = backendType
            )
        }

        override suspend fun executeDisconnectSequence(
            disableTethering: Boolean,
            restoreWifi: Boolean
        ): SequenceExecutionResult {
            disconnectCalls += (disableTethering to restoreWifi)
            if (disableTethering) tetherOn = false
            if (restoreWifi) wifiOn = true
            return SequenceExecutionResult(
                wifiResult = if (restoreWifi) ActionResult.Success() else null,
                tetheringResult = if (disableTethering) ActionResult.Success() else null,
                usedBackend = backendType
            )
        }

        override fun logInfo(tag: String, message: String) {
            logs += "I/$tag: $message"
        }

        override fun logWarn(tag: String, message: String) {
            logs += "W/$tag: $message"
        }

        override fun logError(tag: String, message: String) {
            logs += "E/$tag: $message"
        }
    }

    @Test
    fun ignoresUnregisteredBluetoothDevice() = runTest {
        val host = FakeHost()
        val sm = TetherStateMachine(this, host)

        sm.onBluetoothConnected("99:99:99:99:99:99", "Unknown Headset")
        advanceTimeBy(5_000L)
        runCurrent()

        assertTrue(host.connectCalls.isEmpty())
        assertEquals(TetherPhase.IDLE, sm.state.value.phase)
    }

    @Test
    fun connectsAfterDebounceSavesSnapshotAndRestoresWifiOnDisconnect() = runTest {
        val host = FakeHost(wifiOn = true, tetherOn = false)
        val sm = TetherStateMachine(this, host)

        sm.onBluetoothConnected("aa:bb:cc:dd:ee:01", "Car Audio")
        runCurrent()
        assertEquals(TetherPhase.CONNECT_DEBOUNCING, sm.state.value.phase)
        assertTrue(host.connectCalls.isEmpty())

        advanceTimeBy(2_000L)
        runCurrent()

        assertEquals(1, host.connectCalls.size)
        assertEquals(Triple(true, true, 800L), host.connectCalls.first())
        assertTrue(host.snapshot.active)
        assertTrue(host.snapshot.wifiWasEnabledBeforeTrigger)
        assertFalse(host.wifiOn)
        assertTrue(host.tetherOn)
        assertEquals(TetherPhase.ACTIVE, sm.state.value.phase)

        // 切断 → 10秒猶予後に停止 & Wi-Fi 復元
        sm.onBluetoothDisconnected("AA:BB:CC:DD:EE:01", "Car Audio")
        runCurrent()
        assertEquals(TetherPhase.DISCONNECT_GRACE, sm.state.value.phase)
        assertTrue(host.disconnectCalls.isEmpty())

        advanceTimeBy(10_000L)
        runCurrent()

        assertEquals(1, host.disconnectCalls.size)
        assertEquals(true to true, host.disconnectCalls.first())
        assertTrue(host.wifiOn)
        assertFalse(host.tetherOn)
        assertFalse(host.snapshot.active)
        assertEquals(TetherPhase.IDLE, sm.state.value.phase)
    }

    @Test
    fun doesNotEnableWifiOnDisconnectIfWifiWasOriginallyOff() = runTest {
        val host = FakeHost(wifiOn = false, tetherOn = false)
        val sm = TetherStateMachine(this, host)

        sm.onBluetoothConnected("AA:BB:CC:DD:EE:01", "Car Audio")
        advanceTimeBy(2_000L)
        runCurrent()
        assertFalse(host.snapshot.wifiWasEnabledBeforeTrigger)

        sm.onBluetoothDisconnected("AA:BB:CC:DD:EE:01", "Car Audio")
        advanceTimeBy(10_000L)
        runCurrent()

        assertEquals(1, host.disconnectCalls.size)
        // disableTethering=true, restoreWifi=false
        assertEquals(true to false, host.disconnectCalls.first())
        assertFalse(host.wifiOn)
        assertFalse(host.tetherOn)
    }

    @Test
    fun cancelsConnectTriggerWhenDisconnectedDuringDebounce() = runTest {
        val host = FakeHost()
        val sm = TetherStateMachine(this, host)

        sm.onBluetoothConnected("AA:BB:CC:DD:EE:01", "Car Audio")
        advanceTimeBy(1_000L)
        runCurrent()
        assertEquals(TetherPhase.CONNECT_DEBOUNCING, sm.state.value.phase)

        sm.onBluetoothDisconnected("AA:BB:CC:DD:EE:01", "Car Audio")
        advanceTimeBy(5_000L)
        runCurrent()

        assertTrue(host.connectCalls.isEmpty())
        assertEquals(TetherPhase.IDLE, sm.state.value.phase)
    }

    @Test
    fun cancelsDisconnectGraceWhenReconnectedInTime() = runTest {
        val host = FakeHost()
        val sm = TetherStateMachine(this, host)

        sm.onBluetoothConnected("AA:BB:CC:DD:EE:01", "Car Audio")
        advanceTimeBy(2_000L)
        runCurrent()
        assertEquals(TetherPhase.ACTIVE, sm.state.value.phase)

        sm.onBluetoothDisconnected("AA:BB:CC:DD:EE:01", "Car Audio")
        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(TetherPhase.DISCONNECT_GRACE, sm.state.value.phase)

        // 猶予中に再接続
        sm.onBluetoothConnected("AA:BB:CC:DD:EE:01", "Car Audio")
        advanceTimeBy(15_000L)
        runCurrent()

        assertTrue(host.disconnectCalls.isEmpty())
        assertEquals(TetherPhase.ACTIVE, sm.state.value.phase)
        assertTrue(host.tetherOn)
    }

    @Test
    fun keepsTetheringActiveWhileAnotherTargetDeviceRemainsConnected() = runTest {
        val host = FakeHost()
        val sm = TetherStateMachine(this, host)

        sm.onBluetoothConnected("AA:BB:CC:DD:EE:01", "Car 1")
        advanceTimeBy(2_000L)
        runCurrent()
        assertEquals(1, host.connectCalls.size)

        sm.onBluetoothConnected("AA:BB:CC:DD:EE:02", "Pixel 7a")
        runCurrent()
        assertEquals(1, host.connectCalls.size)

        // 1台目だけ切断 → 2台目が繋がっているので停止しない
        sm.onBluetoothDisconnected("AA:BB:CC:DD:EE:01", "Car 1")
        advanceTimeBy(15_000L)
        runCurrent()
        assertTrue(host.disconnectCalls.isEmpty())
        assertEquals(TetherPhase.ACTIVE, sm.state.value.phase)

        // 2台目も切断 → 停止
        sm.onBluetoothDisconnected("AA:BB:CC:DD:EE:02", "Pixel 7a")
        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(1, host.disconnectCalls.size)
        assertEquals(TetherPhase.IDLE, sm.state.value.phase)
    }

    @Test
    fun defersExecutionWhileKeyguardLockedOnNonRootAndRunsOnUnlock() = runTest {
        val host = FakeHost(
            locked = true,
            backendType = ResolvedBackendType.ACCESSIBILITY,
            needsUnlock = true
        )
        val sm = TetherStateMachine(this, host)

        sm.onBluetoothConnected("AA:BB:CC:DD:EE:01", "Car Audio")
        advanceTimeBy(2_000L)
        runCurrent()

        assertTrue(host.connectCalls.isEmpty())
        assertEquals(TetherPhase.WAITING_UNLOCK, sm.state.value.phase)
        assertEquals(PendingOperation.CONNECT_TRIGGER, sm.state.value.pendingOperation)

        // ユーザーが画面ロック解除
        host.locked = false
        sm.onUserPresent()
        runCurrent()

        assertEquals(1, host.connectCalls.size)
        assertEquals(TetherPhase.ACTIVE, sm.state.value.phase)
        assertTrue(host.tetherOn)
    }

    @Test
    fun suppressesActionsWhilePaused() = runTest {
        val host = FakeHost(
            settings = AppSettings(
                targetDeviceAddresses = setOf("AA:BB:CC:DD:EE:01"),
                paused = true,
                connectDebounceSec = 0
            )
        )
        val sm = TetherStateMachine(this, host)

        sm.onBluetoothConnected("AA:BB:CC:DD:EE:01", "Car Audio")
        runCurrent()

        assertTrue(host.connectCalls.isEmpty())
        assertEquals(TetherPhase.PAUSED, sm.state.value.phase)
    }

    @Test
    fun fallsBackToWaitingUnlockWhenLockScreenQuickSettingsReturnsDeferred() = runTest {
        val host = FakeHost(
            locked = true,
            backendType = ResolvedBackendType.ACCESSIBILITY,
            needsUnlock = false // ロック画面クイック設定試行モード
        ).apply {
            deferOnNextConnectExecute = true
        }
        val sm = TetherStateMachine(this, host)

        sm.onBluetoothConnected("AA:BB:CC:DD:EE:01", "Car Audio")
        advanceTimeBy(2_000L)
        runCurrent()

        // 1回目はクイック設定を試行し、OS側でブロックされてロック解除待ちへフォールバック
        assertEquals(1, host.connectCalls.size)
        assertEquals(TetherPhase.WAITING_UNLOCK, sm.state.value.phase)
        assertEquals(PendingOperation.CONNECT_TRIGGER, sm.state.value.pendingOperation)

        // ロック解除後に自動で再実行して成功
        host.locked = false
        sm.onUserPresent()
        runCurrent()

        assertEquals(2, host.connectCalls.size)
        assertEquals(TetherPhase.ACTIVE, sm.state.value.phase)
        assertTrue(host.tetherOn)
        assertFalse(host.wifiOn)
    }
}
