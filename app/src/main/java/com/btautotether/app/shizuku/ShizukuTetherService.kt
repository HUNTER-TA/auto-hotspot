package com.btautotether.app.shizuku

import android.os.Process
import com.btautotether.app.root.RootTetherHelper
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Shizuku UserService (通常 UID 2000 / shell 権限、または root Shizuku 時は UID 0) として実行されるサービス。
 */
class ShizukuTetherService : IShizukuTetherService.Stub() {

    override fun destroy() {
        exitProcess(0)
    }

    override fun getUid(): Int = Process.myUid()

    override fun execShellCommand(command: String): String {
        return try {
            val process = ProcessBuilder("sh", "-c", command)
                .redirectErrorStream(true)
                .start()
            val output = StringBuilder()
            BufferedReader(InputStreamReader(process.inputStream)).use { br ->
                var line: String?
                while (br.readLine().also { line = it } != null) {
                    output.appendLine(line)
                }
            }
            val done = process.waitFor(10, TimeUnit.SECONDS)
            if (!done) {
                process.destroyForcibly()
                "ERR:TIMEOUT"
            } else {
                val code = process.exitValue()
                if (code == 0) "OK:${output.toString().trim()}"
                else "ERR:$code:${output.toString().trim()}"
            }
        } catch (e: Exception) {
            "ERR:-1:${e.message}"
        }
    }

    override fun setWifiEnabled(enabled: Boolean): Int {
        val stateArg = if (enabled) "enabled" else "disabled"
        val res1 = execShellCommand("cmd wifi set-wifi-enabled $stateArg")
        if (res1.startsWith("OK:")) return 0

        val svcArg = if (enabled) "enable" else "disable"
        val res2 = execShellCommand("svc wifi $svcArg")
        return if (res2.startsWith("OK:")) 0 else -1
    }

    override fun setTetheringEnabled(tetheringType: Int, enabled: Boolean): Int {
        val outcome = RootTetherHelper.invokeTethering(
            tetheringType = tetheringType,
            enable = enabled,
            callerPkg = "com.android.shell"
        )
        if (outcome.first == 0) return 0

        val subCmd = if (enabled) "start-tethering $tetheringType" else "stop-tethering $tetheringType"
        val res1 = execShellCommand("cmd connectivity tethering $subCmd")
        if (res1.startsWith("OK:")) return 0

        val res2 = execShellCommand("cmd tethering $subCmd")
        if (res2.startsWith("OK:")) return 0

        return outcome.first
    }
}
