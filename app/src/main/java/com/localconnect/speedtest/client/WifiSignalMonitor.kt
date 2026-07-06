package com.localconnect.speedtest.client

import android.content.Context
import android.net.wifi.SupplicantState
import android.net.wifi.WifiManager
import android.os.Build

/**
 * 读取当前 WiFi 连接的信号指标。
 * 注意：Android 10+ 需要授予定位权限，否则部分字段读不到。
 */
class WifiSignalMonitor(context: Context) {

    private val wifi =
        context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager

    data class Signal(
        val rssiDbm: Int,        // 信号强度，越接近 0 越好
        val level: Int,          // 0..maxLevel 的档位
        val maxLevel: Int,
        val linkSpeedMbps: Int,  // 物理层协商速率（吞吐上限的参考值）
        val freqMhz: Int,        // 2.4GHz / 5GHz 频段
    )

    @Suppress("DEPRECATION")
    fun read(): Signal? {
        return try {
            val info = wifi.connectionInfo ?: return null
            if (info.supplicantState != SupplicantState.COMPLETED) return null
            if (info.rssi == -127 || info.rssi == Int.MIN_VALUE) return null
            val level: Int
            val maxLevel: Int
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                level = wifi.calculateSignalLevel(info.rssi)
                maxLevel = wifi.maxSignalLevel
            } else {
                level = WifiManager.calculateSignalLevel(info.rssi, 5)
                maxLevel = 4
            }
            Signal(info.rssi, level, maxLevel, info.linkSpeed, info.frequency)
        } catch (_: Exception) {
            null
        }
    }
}
