package com.localconnect.speedtest.wifidirect

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import androidx.annotation.RequiresApi

/**
 * P2P 发现/邀请握手失败时的兜底路径（Android 10+）：
 * 用固定的群组凭据，让客户端像连普通 WiFi 一样加入主机的 P2P 群组
 * （P2P GO 兼容 legacy WPA2 客户端接入，且无需主机侧确认），
 * 然后直接对 192.168.49.1 跑 V1 TCP 测速。
 *
 * 注意：WifiNetworkSpecifier 建立的是 app 专属网络，必须
 * bindProcessToNetwork 之后本应用的 socket 才会走这条链路。
 */
@RequiresApi(Build.VERSION_CODES.Q)
class GroupJoiner(context: Context) {

    private val cm = context.applicationContext
        .getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private var callback: ConnectivityManager.NetworkCallback? = null

    fun join(
        ssid: String,
        passphrase: String,
        hostIp: String,
        onLog: (String) -> Unit,
        onReady: (String) -> Unit,
    ) {
        release()
        onLog("Joining group '$ssid' as a regular Wi-Fi client " +
            "(no host-side confirmation needed)...")
        val specifier = WifiNetworkSpecifier.Builder()
            .setSsid(ssid)
            .setWpa2Passphrase(passphrase)
            .build()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                cm.bindProcessToNetwork(network)
                onLog("Joined the host group. Host IP: $hostIp")
                onReady(hostIp)
            }

            override fun onUnavailable() {
                onLog("Group join failed / timed out. Confirm the host shows 'group created' " +
                    "and 'frequency 24xx MHz', then tap join again and accept the system dialog.")
            }

            override fun onLost(network: Network) {
                cm.bindProcessToNetwork(null)
                onLog("Group network lost.")
            }
        }
        callback = cb
        cm.requestNetwork(request, cb, JOIN_TIMEOUT_MS)
    }

    fun release() {
        callback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        callback = null
        cm.bindProcessToNetwork(null)
    }

    companion object {
        private const val JOIN_TIMEOUT_MS = 30_000
    }
}
