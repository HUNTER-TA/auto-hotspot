package com.btautotether.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.core.app.NotificationCompat
import com.btautotether.app.MainActivity
import com.btautotether.app.R
import com.btautotether.app.domain.TetherPhase
import com.btautotether.app.domain.TetherRuntimeState

class NotificationHelper(private val context: Context) {

    private val appContext = context.applicationContext
    private val manager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    fun ensureChannels() {
        val monitorChannel = NotificationChannel(
            CHANNEL_MONITOR,
            "Bluetooth 監視ステータス",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Bluetooth 接続監視およびテザリング自動制御の常駐ステータス"
            setShowBadge(false)
        }

        val actionChannel = NotificationChannel(
            CHANNEL_ACTION,
            "手動操作ショートカット（フォールバック）",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "自動操作権限が未設定の場合に Wi-Fi / テザリング設定をワンタップで開く通知"
        }

        manager.createNotificationChannel(monitorChannel)
        manager.createNotificationChannel(actionChannel)
    }

    fun buildMonitorNotification(state: TetherRuntimeState, paused: Boolean): Notification {
        val openAppIntent = PendingIntent.getActivity(
            appContext,
            100,
            Intent(appContext, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val togglePauseIntent = PendingIntent.getService(
            appContext,
            101,
            Intent(appContext, TetherMonitorService::class.java).apply {
                action = if (paused) TetherMonitorService.ACTION_RESUME else TetherMonitorService.ACTION_PAUSE
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val title = buildString {
            append("BTAutoTether: ")
            append(state.phase.label)
            if (state.remainingCountdownSec > 0) {
                append(" (${state.remainingCountdownSec}秒)")
            }
        }

        val btSummary = if (state.connectedTargetDevices.isEmpty()) {
            "対象BT未接続"
        } else {
            "接続中: ${state.connectedTargetDevices.values.joinToString(", ")}"
        }
        val text = "[${state.resolvedBackend.shortLabel}] $btSummary | ${state.lastActionSummary}"

        return NotificationCompat.Builder(appContext, CHANNEL_MONITOR)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppIntent)
            .addAction(
                0,
                if (paused) "監視を再開" else "一時停止",
                togglePauseIntent
            )
            .setPriority(
                if (state.phase == TetherPhase.WAITING_UNLOCK) NotificationCompat.PRIORITY_DEFAULT
                else NotificationCompat.PRIORITY_LOW
            )
            .build()
    }

    fun updateMonitorNotification(state: TetherRuntimeState, paused: Boolean) {
        runCatching {
            manager.notify(NOTIFICATION_ID_MONITOR, buildMonitorNotification(state, paused))
        }
    }

    fun showManualFallbackNotification(title: String, message: String, openTetherSettings: Boolean) {
        val targetIntent = if (openTetherSettings) {
            Intent("android.settings.TETHER_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } else {
            Intent(Settings.Panel.ACTION_WIFI).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val pending = PendingIntent.getActivity(
            appContext,
            if (openTetherSettings) 201 else 202,
            targetIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notif = NotificationCompat.Builder(appContext, CHANNEL_ACTION)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setAutoCancel(true)
            .setContentIntent(pending)
            .addAction(
                0,
                if (openTetherSettings) "テザリング設定を開く" else "Wi-Fi設定を開く",
                pending
            )
            .build()

        runCatching {
            manager.notify(
                if (openTetherSettings) NOTIFICATION_ID_FALLBACK_TETHER else NOTIFICATION_ID_FALLBACK_WIFI,
                notif
            )
        }
    }

    companion object {
        const val CHANNEL_MONITOR = "bt_tether_monitor"
        const val CHANNEL_ACTION = "bt_tether_fallback_action"
        const val NOTIFICATION_ID_MONITOR = 1001
        const val NOTIFICATION_ID_FALLBACK_WIFI = 1002
        const val NOTIFICATION_ID_FALLBACK_TETHER = 1003
    }
}
