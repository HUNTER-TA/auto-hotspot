package com.btautotether.app.root

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

data class ShellResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val timedOut: Boolean = false
) {
    val isSuccess: Boolean get() = !timedOut && exitCode == 0
    val combinedOutput: String
        get() = listOf(stdout.trim(), stderr.trim()).filter { it.isNotEmpty() }.joinToString(" | ")
}

class RootShell {

    suspend fun isRootAvailable(timeoutSec: Long = 5L): Boolean {
        val result = exec("id", timeoutSec)
        return result.isSuccess && result.stdout.contains("uid=0")
    }

    suspend fun exec(command: String, timeoutSec: Long = 10L): ShellResult =
        withContext(Dispatchers.IO) {
            var process: Process? = null
            try {
                process = ProcessBuilder("su", "-c", command).start()
                val stdoutBuilder = StringBuilder()
                val stderrBuilder = StringBuilder()

                val outThread = Thread {
                    runCatching {
                        BufferedReader(InputStreamReader(process.inputStream)).use { br ->
                            var line: String?
                            while (br.readLine().also { line = it } != null) {
                                stdoutBuilder.appendLine(line)
                            }
                        }
                    }
                }
                val errThread = Thread {
                    runCatching {
                        BufferedReader(InputStreamReader(process.errorStream)).use { br ->
                            var line: String?
                            while (br.readLine().also { line = it } != null) {
                                stderrBuilder.appendLine(line)
                            }
                        }
                    }
                }
                outThread.start()
                errThread.start()

                val finished = process.waitFor(timeoutSec, TimeUnit.SECONDS)
                if (!finished) {
                    process.destroyForcibly()
                    outThread.join(500)
                    errThread.join(500)
                    return@withContext ShellResult(
                        exitCode = -1,
                        stdout = stdoutBuilder.toString(),
                        stderr = "Timed out after ${timeoutSec}s: ${stderrBuilder}",
                        timedOut = true
                    )
                }

                outThread.join(1000)
                errThread.join(1000)
                ShellResult(
                    exitCode = process.exitValue(),
                    stdout = stdoutBuilder.toString(),
                    stderr = stderrBuilder.toString()
                )
            } catch (e: Exception) {
                ShellResult(
                    exitCode = -1,
                    stdout = "",
                    stderr = e.message ?: e.javaClass.simpleName
                )
            } finally {
                runCatching { process?.destroy() }
            }
        }
}
