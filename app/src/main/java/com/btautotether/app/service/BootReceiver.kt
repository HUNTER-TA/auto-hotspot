package com.btautotether.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.btautotether.app.BTAutoTetherApp

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }
        val app = context.applicationContext as? BTAutoTetherApp ?: return
        if (!app.settingsRepository.current().monitoringEnabled) {
            app.logs.info("BootReceiver", "自動監視OFFのため起動スキップ ($action)")
            return
        }
        if (!app.inspector.hasBluetoothConnectPermission()) {
            app.logs.warn("BootReceiver", "BLUETOOTH_CONNECT 未許可のため起動スキップ ($action)")
            return
        }
        app.logs.info("BootReceiver", "端末起動/更新により常駐監視サービスを開始します ($action)")
        TetherMonitorService.start(context)
    }
}
