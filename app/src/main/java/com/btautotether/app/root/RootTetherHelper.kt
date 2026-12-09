package com.btautotether.app.root

import android.os.Binder
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import java.lang.reflect.Method
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.exitProcess

/**
 * su 経由で app_process から起動される特権テザリング制御ヘルパー。
 * Android 13〜16 (Pixel 9a含む) の Tethering APEX (ITetheringConnector) を
 * UID 0 (または Shizuku UID 2000) コンテキストで直接呼び出し、
 * OS 設定済みの SSID / パスワード / NAT / モバイル回線共有で Wi-Fi テザリングを開始・停止する。
 *
 * 実行例:
 *   su -c "CLASSPATH=/data/app/.../base.apk app_process /system/bin com.btautotether.app.root.RootTetherHelper start-wifi"
 */
object RootTetherHelper {

    private const val TETHERING_WIFI = 0
    private const val TETHERING_BLUETOOTH = 2
    private const val CONNECTIVITY_SCOPE_GLOBAL = 1
    private const val LISTENER_DESCRIPTOR = "android.net.IIntResultListener"

    @JvmStatic
    fun main(args: Array<String>) {
        if (args.isEmpty()) {
            System.err.println("Usage: RootTetherHelper <start-wifi|stop-wifi|start-bt|stop-bt>")
            exitProcess(2)
        }
        val (tetheringType, enable) = when (args[0]) {
            "start-wifi" -> TETHERING_WIFI to true
            "stop-wifi" -> TETHERING_WIFI to false
            "start-bt" -> TETHERING_BLUETOOTH to true
            "stop-bt" -> TETHERING_BLUETOOTH to false
            else -> {
                System.err.println("Unknown command: ${args[0]}")
                exitProcess(2)
            }
        }

        runCatching {
            @Suppress("DEPRECATION")
            if (Looper.getMainLooper() == null) {
                Looper.prepareMainLooper()
            }
        }

        val outcome = invokeTethering(
            tetheringType = tetheringType,
            enable = enable,
            callerPkg = "com.android.shell"
        )
        if (outcome.first == 0) {
            println("OK:${outcome.second}")
            exitProcess(0)
        } else {
            System.err.println("ERR:${outcome.first}:${outcome.second}")
            exitProcess(1)
        }
    }

    /**
     * Root (app_process) および Shizuku UserService の双方から呼び出せる共通エントリポイント。
     * @param tetheringType 0 = TETHERING_WIFI, 2 = TETHERING_BLUETOOTH
     * @return Pair(resultCode: 0で成功, detailMessage)
     */
    fun invokeTethering(
        tetheringType: Int,
        enable: Boolean,
        callerPkg: String = "com.android.shell"
    ): Pair<Int, String> {
        exemptHiddenApis()
        return try {
            val serviceManagerClass = Class.forName("android.os.ServiceManager")
            val getService = serviceManagerClass.getMethod("getService", String::class.java)
            val rawBinder = getService.invoke(null, "tethering") as? IBinder
                ?: return -10 to "tethering service binder is null"

            val stubClass = Class.forName("android.net.ITetheringConnector\$Stub")
            val asInterface = stubClass.getMethod("asInterface", IBinder::class.java)
            val connector = asInterface.invoke(null, rawBinder)
                ?: return -11 to "ITetheringConnector.asInterface returned null"

            val latch = CountDownLatch(1)
            val resultCode = AtomicInteger(-99)
            val listenerBinder = object : Binder() {
                override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                    if (code == FIRST_CALL_TRANSACTION) {
                        data.enforceInterface(LISTENER_DESCRIPTOR)
                        resultCode.set(data.readInt())
                        latch.countDown()
                        return true
                    }
                    return super.onTransact(code, data, reply, flags)
                }
            }

            val listenerStubClass = Class.forName("android.net.IIntResultListener\$Stub")
            val listenerAsInterface = listenerStubClass.getMethod("asInterface", IBinder::class.java)
            val listenerObj = listenerAsInterface.invoke(null, listenerBinder)
                ?: return -12 to "IIntResultListener.asInterface returned null"

            if (enable) {
                invokeStartTethering(connector, tetheringType, callerPkg, listenerObj)
            } else {
                invokeStopTethering(connector, tetheringType, callerPkg, listenerObj)
            }

            val completed = latch.await(8, TimeUnit.SECONDS)
            if (!completed) {
                -13 to "ITetheringConnector callback timed out (8s)"
            } else {
                val code = resultCode.get()
                if (code == 0) {
                    0 to "TETHER_ERROR_NO_ERROR"
                } else {
                    code to "Tethering error code=$code"
                }
            }
        } catch (t: Throwable) {
            val cause = t.cause ?: t
            -20 to "${cause.javaClass.simpleName}: ${cause.message}"
        }
    }

    private fun invokeStartTethering(connector: Any, tetheringType: Int, callerPkg: String, listenerObj: Any) {
        val parcelClass = Class.forName("android.net.TetheringRequestParcel")
        val parcel = parcelClass.getDeclaredConstructor().newInstance()
        setFieldIfPresent(parcel, "tetheringType", tetheringType)
        setFieldIfPresent(parcel, "exemptFromEntitlementCheck", true)
        setFieldIfPresent(parcel, "showProvisioningUi", false)
        setFieldIfPresent(parcel, "connectivityScope", CONNECTIVITY_SCOPE_GLOBAL)

        val methods = connector.javaClass.methods.filter { it.name == "startTethering" }
        val fourArg = methods.firstOrNull { it.parameterTypes.size == 4 }
        val threeArg = methods.firstOrNull { it.parameterTypes.size == 3 }

        when {
            fourArg != null -> fourArg.invoke(connector, parcel, callerPkg, null, listenerObj)
            threeArg != null -> threeArg.invoke(connector, parcel, callerPkg, listenerObj)
            else -> throw NoSuchMethodException("No matching ITetheringConnector.startTethering signature")
        }
    }

    private fun invokeStopTethering(connector: Any, tetheringType: Int, callerPkg: String, listenerObj: Any) {
        val methods = connector.javaClass.methods.filter { it.name == "stopTethering" }
        val fourArg = methods.firstOrNull { it.parameterTypes.size == 4 }
        val threeArg = methods.firstOrNull { it.parameterTypes.size == 3 }

        when {
            fourArg != null -> fourArg.invoke(connector, tetheringType, callerPkg, null, listenerObj)
            threeArg != null -> threeArg.invoke(connector, tetheringType, callerPkg, listenerObj)
            else -> throw NoSuchMethodException("No matching ITetheringConnector.stopTethering signature")
        }
    }

    private fun setFieldIfPresent(target: Any, fieldName: String, value: Any?) {
        runCatching {
            val field = target.javaClass.getField(fieldName)
            field.isAccessible = true
            field.set(target, value)
        }
    }

    private fun exemptHiddenApis() {
        runCatching {
            val vmRuntimeClass = Class.forName("dalvik.system.VMRuntime")
            val getRuntime: Method = vmRuntimeClass.getDeclaredMethod("getRuntime")
            val runtime = getRuntime.invoke(null)
            val setHiddenApiExemptions = vmRuntimeClass.getDeclaredMethod(
                "setHiddenApiExemptions",
                Array<String>::class.java
            )
            setHiddenApiExemptions.invoke(runtime, arrayOf("L"))
        }
    }
}
