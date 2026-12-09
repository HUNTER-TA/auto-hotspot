package com.btautotether.app.domain

import android.Manifest
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import androidx.core.content.ContextCompat
import java.net.Inet4Address
import java.net.NetworkInterface

data class BondedBluetoothDeviceInfo(
    val name: String,
    val address: String,
    val connected: Boolean,
    val majorDeviceClass: Int
)

class DeviceStateInspector(private val context: Context) {

    private val appContext = context.applicationContext

    fun hasBluetoothConnectPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.BLUETOOTH_CONNECT
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun isWifiEnabled(): Boolean {
        val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            ?: return false
        return runCatching { wifiManager.isWifiEnabled }.getOrDefault(false)
    }

    fun isTetheringEnabled(type: TetheringType): Boolean = when (type) {
        TetheringType.WIFI_HOTSPOT -> isWifiTetheringEnabled()
        TetheringType.BLUETOOTH -> isBluetoothTetheringEnabled()
    }

    /**
     * 非Root端末でも動作する Wi-Fi ホットスポット稼働状態判定。
     * 1. WifiManager#getWifiApState() リフレクション（取得可能な場合）
     * 2. アクティブな AP 用ネットワークインターフェース (ap0 / wlan1 / wlan2 / swlan0) の IPv4 アドレス有無
     */
    fun isWifiTetheringEnabled(): Boolean {
        val apStateFromWifi = queryWifiApStateViaReflection()
        if (apStateFromWifi != null) {
            // WifiManager.WIFI_AP_STATE_ENABLING = 12, WIFI_AP_STATE_ENABLED = 13
            if (apStateFromWifi == 13 || apStateFromWifi == 12) return true
            if (apStateFromWifi == 11 || apStateFromWifi == 10) return false
        }
        return hasActiveNetworkInterface(listOf("ap", "swlan", "wlan1", "wlan2", "softap"))
    }

    /**
     * Bluetooth テザリング（PAN）の稼働状態判定。
     */
    fun isBluetoothTetheringEnabled(): Boolean {
        return hasActiveNetworkInterface(listOf("bt-pan", "bnep"))
    }

    private fun queryWifiApStateViaReflection(): Int? {
        return runCatching {
            val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                ?: return null
            val method = wifiManager.javaClass.getDeclaredMethod("getWifiApState")
            method.isAccessible = true
            method.invoke(wifiManager) as? Int
        }.getOrNull()
    }

    private fun hasActiveNetworkInterface(prefixes: List<String>): Boolean {
        return runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return false
            while (interfaces.hasMoreElements()) {
                val nif = interfaces.nextElement()
                val name = nif.name?.lowercase() ?: continue
                if (!nif.isUp || nif.isLoopback) continue
                if (prefixes.none { name.startsWith(it) }) continue
                val addrs = nif.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                        return true
                    }
                }
            }
            false
        }.getOrDefault(false)
    }

    fun isKeyguardLocked(): Boolean {
        val km = appContext.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            ?: return false
        return runCatching { km.isKeyguardLocked }.getOrDefault(false)
    }

    @SuppressLint("MissingPermission")
    fun getBondedBluetoothDevices(extraConnectedAddresses: Set<String> = emptySet()): List<BondedBluetoothDeviceInfo> {
        if (!hasBluetoothConnectPermission()) return emptyList()
        val btManager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            ?: return emptyList()
        val adapter = btManager.adapter ?: return emptyList()
        val bonded = runCatching { adapter.bondedDevices }.getOrNull() ?: return emptyList()
        val normalizedExtra = extraConnectedAddresses.map { it.uppercase() }.toSet()

        return bonded.map { device ->
            val addr = device.address.uppercase()
            val connected = isBluetoothDeviceConnected(device) || addr in normalizedExtra
            BondedBluetoothDeviceInfo(
                name = runCatching { device.name }.getOrNull()?.takeIf { it.isNotBlank() } ?: addr,
                address = addr,
                connected = connected,
                majorDeviceClass = runCatching { device.bluetoothClass?.majorDeviceClass ?: 0 }.getOrDefault(0)
            )
        }.sortedWith(compareByDescending<BondedBluetoothDeviceInfo> { it.connected }.thenBy { it.name.lowercase() })
    }

    fun isBluetoothDeviceConnected(device: BluetoothDevice): Boolean {
        return runCatching {
            val method = device.javaClass.getMethod("isConnected")
            (method.invoke(device) as? Boolean) == true
        }.getOrDefault(false)
    }
}
