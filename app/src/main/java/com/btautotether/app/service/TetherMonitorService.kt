package com.btautotether.app.service

import android.annotation.SuppressLint
import android.app.Service
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import com.btautotether.app.BTAutoTetherApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class TetherMonitorService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var app: BTAutoTetherApp
    private var receiverRegistered = false

    private val eventReceiver = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            when (action) {
                BluetoothDevice.ACTION_ACL_CONNECTED -> {
                    val device = extractBluetoothDevice(intent) ?: return
                    val name = runCatching { device.name }.getOrNull()
                    app.stateMachine.onBluetoothConnected(device.address, name)
                }

                BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                    val device = extractBluetoothDevice(intent) ?: return
                    val name = runCatching { device.name }.getOrNull()
                    app.stateMachine.onBluetoothDisconnected(device.address, name)
                }

                BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED,
                BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED -> {
                    val device = extractBluetoothDevice(intent) ?: return
                    val state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, BluetoothProfile.STATE_DISCONNECTED)
                    val name = runCatching { device.name }.getOrNull()
                    when (state) {
                        BluetoothProfile.STATE_CONNECTED ->
                            app.stateMachine.onBluetoothConnected(device.address, name)

                        BluetoothProfile.STATE_DISCONNECTED -> {
                            // 別プロファイルがまだ接続中なら切断扱いにしない
                            if (!app.inspector.isBluetoothDeviceConnected(device)) {
                                app.stateMachine.onBluetoothDisconnected(device.address, name)
                            }
                        }
                    }
                }

                Intent.ACTION_USER_PRESENT -> {
                    app.stateMachine.onUserPresent()
                }

                WifiManager.WIFI_STATE_CHANGED_ACTION,
                ACTION_WIFI_AP_STATE_CHANGED -> {
                    _liveNetworkTick.value = System.currentTimeMillis()
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        app = application as BTAutoTetherApp
        app.notificationHelper.ensureChannels()

        if (!startAsForeground()) {
            app.logs.error(TAG, "ForegroundService 起動に必要な権限が不足しているため停止します")
            stopSelf()
            return
        }

        _isRunning.value = true
        registerEventReceiver()

        serviceScope.launch {
            app.stateMachine.state.collect { state ->
                val paused = app.settingsRepository.current().paused
                app.notificationHelper.updateMonitorNotification(state, paused)
            }
        }

        serviceScope.launch(Dispatchers.IO) {
            app.refreshCapabilities(checkRoot = true)
            syncAlreadyConnectedTargets()
        }

        app.logs.info(TAG, "Bluetooth 常駐監視サービスを開始しました")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE -> {
                app.settingsRepository.update { it.copy(paused = true) }
                app.stateMachine.setPaused(true)
            }

            ACTION_RESUME -> {
                app.settingsRepository.update { it.copy(paused = false) }
                app.stateMachine.setPaused(false)
            }

            ACTION_STOP -> {
                app.logs.info(TAG, "監視サービスの停止リクエストを受信しました")
                stopSelf()
                return START_NOT_STICKY
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        if (receiverRegistered) {
            runCatching { unregisterReceiver(eventReceiver) }
            receiverRegistered = false
        }
        serviceScope.cancel()
        _isRunning.value = false
        app.logs.info(TAG, "Bluetooth 常駐監視サービスを終了しました")
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startAsForeground(): Boolean {
        val notif = app.notificationHelper.buildMonitorNotification(
            state = app.stateMachine.state.value,
            paused = app.settingsRepository.current().paused
        )
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NotificationHelper.NOTIFICATION_ID_MONITOR,
                    notif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                )
            } else {
                startForeground(NotificationHelper.NOTIFICATION_ID_MONITOR, notif)
            }
            true
        } catch (e: SecurityException) {
            app.logs.error(TAG, "startForeground SecurityException: ${e.message}")
            false
        } catch (e: Exception) {
            app.logs.error(TAG, "startForeground 例外: ${e.message}")
            false
        }
    }

    private fun registerEventReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(WifiManager.WIFI_STATE_CHANGED_ACTION)
            addAction(ACTION_WIFI_AP_STATE_CHANGED)
        }
        ContextCompat.registerReceiver(
            this,
            eventReceiver,
            filter,
            ContextCompat.RECEIVER_EXPORTED
        )
        receiverRegistered = true
    }

    private fun syncAlreadyConnectedTargets() {
        val targets = app.settingsRepository.current().normalizedTargets()
        if (targets.isEmpty()) return
        val bonded = app.inspector.getBondedBluetoothDevices()
        val connectedMap = bonded
            .filter { it.connected && it.address in targets }
            .associate { it.address to it.name }
        if (connectedMap.isNotEmpty()) {
            app.stateMachine.syncInitiallyConnectedDevices(connectedMap)
        }
    }

    @Suppress("DEPRECATION")
    private fun extractBluetoothDevice(intent: Intent): BluetoothDevice? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }
    }

    companion object {
        private const val TAG = "MonitorService"
        private const val ACTION_WIFI_AP_STATE_CHANGED = "android.net.wifi.WIFI_AP_STATE_CHANGED"

        const val ACTION_START = "com.btautotether.app.action.START"
        const val ACTION_STOP = "com.btautotether.app.action.STOP"
        const val ACTION_PAUSE = "com.btautotether.app.action.PAUSE"
        const val ACTION_RESUME = "com.btautotether.app.action.RESUME"

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        private val _liveNetworkTick = MutableStateFlow(0L)
        val liveNetworkTick: StateFlow<Long> = _liveNetworkTick.asStateFlow()

        fun start(context: Context) {
            val intent = Intent(context, TetherMonitorService::class.java).apply {
                action = ACTION_START
            }
            runCatching {
                ContextCompat.startForegroundService(context, intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, TetherMonitorService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.startService(intent) }
        }
    }
}
