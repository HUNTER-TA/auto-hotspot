package com.btautotether.app.shizuku

import android.content.ComponentName
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import com.btautotether.app.BuildConfig
import com.btautotether.app.data.LogRepository
import com.btautotether.app.domain.ActionResult
import com.btautotether.app.domain.ControlBackend
import com.btautotether.app.domain.ResolvedBackendType
import com.btautotether.app.domain.TetheringType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku

class ShizukuControlBackend(
    private val logs: LogRepository
) : ControlBackend {

    override val backendType: ResolvedBackendType = ResolvedBackendType.SHIZUKU_HYBRID

    private val bindMutex = Mutex()
    @Volatile
    private var boundService: IShizukuTetherService? = null
    private var activeConnection: ServiceConnection? = null

    fun isShizukuRunning(): Boolean {
        return runCatching { Shizuku.pingBinder() }.getOrDefault(false)
    }

    fun hasShizukuPermission(): Boolean {
        if (!isShizukuRunning()) return false
        return runCatching {
            !Shizuku.isPreV11() &&
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
    }

    fun requestPermission(requestCode: Int = REQUEST_CODE_SHIZUKU) {
        if (!isShizukuRunning()) return
        runCatching {
            if (!Shizuku.isPreV11() &&
                Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED
            ) {
                Shizuku.requestPermission(requestCode)
            }
        }
    }

    override fun requiresUnlockedScreenForWifi(): Boolean = false

    // Android 15/16 の非Root Shizuku (UID 2000) ではテザリング権限が拒否されて
    // ユーザー補助へフォールバックする可能性があるため、テザリング側はロック解除が必要なケースあり
    override fun requiresUnlockedScreenForTethering(): Boolean = false

    override suspend fun setWifiEnabled(enabled: Boolean): ActionResult = withContext(Dispatchers.IO) {
        val service = getOrBindService()
            ?: return@withContext ActionResult.Failed("Shizuku UserService に接続できませんでした")

        return@withContext runCatching {
            val code = service.setWifiEnabled(enabled)
            if (code == 0) {
                logs.info(TAG, "Shizuku Wi-Fi ${if (enabled) "有効化" else "無効化"} 成功 (uid=${service.uid})")
                ActionResult.Success("Shizuku cmd wifi (uid=${service.uid})")
            } else {
                logs.warn(TAG, "Shizuku Wi-Fi 制御失敗 (code=$code)")
                ActionResult.Failed("Shizuku Wi-Fi error code=$code")
            }
        }.getOrElse { e ->
            resetConnection()
            logs.error(TAG, "Shizuku Wi-Fi 制御例外: ${e.message}")
            ActionResult.Failed(e.message ?: "Shizuku IPC error")
        }
    }

    override suspend fun setTetheringEnabled(type: TetheringType, enabled: Boolean): ActionResult = withContext(Dispatchers.IO) {
        val service = getOrBindService()
            ?: return@withContext ActionResult.Failed("Shizuku UserService に接続できませんでした")

        return@withContext runCatching {
            val code = service.setTetheringEnabled(type.tetheringManagerCode, enabled)
            if (code == 0) {
                logs.info(TAG, "Shizuku ${type.shortLabel}${if (enabled) "開始" else "停止"} 成功 (uid=${service.uid})")
                ActionResult.Success("Shizuku tethering (uid=${service.uid})")
            } else {
                logs.warn(TAG, "Shizuku ${type.shortLabel}制御がOS権限により拒否されました (code=$code, uid=${service.uid})")
                ActionResult.Failed(
                    reason = "Shizuku tethering denied (code=$code)",
                    permissionDenied = true
                )
            }
        }.getOrElse { e ->
            resetConnection()
            logs.warn(TAG, "Shizuku ${type.shortLabel}制御例外: ${e.message}")
            ActionResult.Failed(e.message ?: "Shizuku IPC error", permissionDenied = true)
        }
    }

    private suspend fun getOrBindService(): IShizukuTetherService? = bindMutex.withLock {
        val existing = boundService
        if (existing != null && runCatching { existing.asBinder().isBinderAlive }.getOrDefault(false)) {
            return existing
        }
        if (!hasShizukuPermission()) return null

        val deferred = CompletableDeferred<IShizukuTetherService?>()
        val args = Shizuku.UserServiceArgs(
            ComponentName(BuildConfig.APPLICATION_ID, ShizukuTetherService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("shizuku_tether")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)

        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                val iface = service?.let { IShizukuTetherService.Stub.asInterface(it) }
                boundService = iface
                if (!deferred.isCompleted) deferred.complete(iface)
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                boundService = null
            }
        }
        activeConnection = conn

        try {
            Shizuku.bindUserService(args, conn)
        } catch (e: Exception) {
            logs.error(TAG, "Shizuku.bindUserService 失敗: ${e.message}")
            if (!deferred.isCompleted) deferred.complete(null)
        }

        withTimeoutOrNull(5000L) { deferred.await() }
    }

    fun unbind() {
        val conn = activeConnection ?: return
        activeConnection = null
        boundService = null
        runCatching {
            val args = Shizuku.UserServiceArgs(
                ComponentName(BuildConfig.APPLICATION_ID, ShizukuTetherService::class.java.name)
            )
                .daemon(false)
                .processNameSuffix("shizuku_tether")
                .debuggable(BuildConfig.DEBUG)
                .version(BuildConfig.VERSION_CODE)
            Shizuku.unbindUserService(args, conn, true)
        }
    }

    private fun resetConnection() {
        boundService = null
    }

    companion object {
        private const val TAG = "ShizukuBackend"
        const val REQUEST_CODE_SHIZUKU = 2001
    }
}
