package com.localconnect.speedtest.wifidirect

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import androidx.annotation.RequiresApi
import com.localconnect.speedtest.net.Protocol
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.concurrent.thread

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
class GroupJoiner(private val context: Context) {

    enum class JoinState {
        WAITING_FOR_SYSTEM,
        VERIFYING_ROUTE,
        UNAVAILABLE,
        LOST,
    }

    private val cm = context.applicationContext
        .getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var pairNetwork: Network? = null
    private var restoreHelper: WifiRestoreHelper? = null
    private var pendingSsid: String? = null

    fun join(
        ssid: String,
        passphrase: String,
        hostIp: String,
        speedPort: Int = Protocol.TCP_PORT,
        onLog: (String) -> Unit,
        onReady: (String) -> Unit,
        onState: (JoinState) -> Unit = {},
    ) {
        // A repeat join for the same SSID while the first is still pending would cancel the system
        // "choose a device" dialog ("the application has cancelled the request..."). Just wait.
        if (callback != null && pendingSsid == ssid) {
            onLog("Join for '$ssid' already pending; waiting for the system dialog.")
            onState(JoinState.WAITING_FOR_SYSTEM)
            return
        }
        release(restoreWifi = false)
        pendingSsid = ssid
        restoreHelper = WifiRestoreHelper(context, onLog).also { it.rememberCurrentWifi() }
        onLog("Joining group '$ssid' as a regular Wi-Fi client " +
            "(no host-side confirmation needed)...")
        onState(JoinState.WAITING_FOR_SYSTEM)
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
                pendingSsid = null
                pairNetwork = network
                cm.bindProcessToNetwork(network)
                onLog("Joined the host group. Checking TCP route to host...")
                onState(JoinState.VERIFYING_ROUTE)
                confirmHostRoute(network, hostIp, speedPort, onLog, onReady)
            }

            override fun onUnavailable() {
                pendingSsid = null
                onLog("Group join failed / timed out. Confirm the host shows 'group created' " +
                    "and 'frequency 24xx MHz', then tap join again and accept the system dialog.")
                onState(JoinState.UNAVAILABLE)
            }

            override fun onLost(network: Network) {
                if (network == pairNetwork) {
                    pairNetwork = null
                    cm.bindProcessToNetwork(null)
                    onLog("Group network lost.")
                    restoreHelper?.restoreAfterPair()
                    onState(JoinState.LOST)
                }
            }
        }
        callback = cb
        try {
            cm.requestNetwork(request, cb, JOIN_TIMEOUT_MS)
        } catch (e: Exception) {
            callback = null
            pendingSsid = null
            onLog("Group join request failed: ${e.message ?: e.javaClass.simpleName}")
            onState(JoinState.UNAVAILABLE)
        }
    }

    fun release(restoreWifi: Boolean = true) {
        callback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        callback = null
        pendingSsid = null
        pairNetwork = null
        cm.bindProcessToNetwork(null)
        if (restoreWifi) {
            restoreHelper?.restoreAfterPair()
        }
    }

    companion object {
        private const val JOIN_TIMEOUT_MS = 30_000
        private const val HOST_PROBE_TIMEOUT_MS = 900
    }

    private fun confirmHostRoute(
        pairNetwork: Network,
        advertisedHostIp: String,
        speedPort: Int,
        onLog: (String) -> Unit,
        onReady: (String) -> Unit,
    ) {
        thread(name = "lc-host-probe", isDaemon = true) {
            val pairCandidates = pairHostCandidates(pairNetwork, advertisedHostIp)
            onLog("Pair TCP candidates: ${pairCandidates.joinToString()}")
            val pairHit = pairCandidates.firstOrNull { canConnect(pairNetwork, it, speedPort) }
            if (pairHit != null) {
                cm.bindProcessToNetwork(pairNetwork)
                if (pairHit != advertisedHostIp) {
                    onLog("Advertised host IP $advertisedHostIp was not reachable on Pair; using $pairHit.")
                } else {
                    onLog("Host TCP route confirmed: $pairHit")
                }
                onReady(pairHit)
                return@thread
            }

            val fallbackNetwork = fallbackWifiNetworks(pairNetwork)
                .firstOrNull { canConnect(it, advertisedHostIp, speedPort) }
            if (fallbackNetwork != null) {
                cm.bindProcessToNetwork(fallbackNetwork)
                onLog("Host TCP route confirmed on current Wi-Fi: $advertisedHostIp")
                onReady(advertisedHostIp)
                return@thread
            }

            cm.bindProcessToNetwork(null)
            if (canConnect(null, advertisedHostIp, speedPort)) {
                onLog("Host TCP route confirmed on default network: $advertisedHostIp")
                onReady(advertisedHostIp)
                return@thread
            }

            cm.bindProcessToNetwork(pairNetwork)
            onLog("No TCP route answered yet; using advertised host IP $advertisedHostIp.")
            onReady(advertisedHostIp)
        }
    }

    private fun pairHostCandidates(network: Network, advertisedHostIp: String): List<String> {
        val candidates = linkedSetOf<String>()
        candidates.addIp(advertisedHostIp)
        val linkProperties = cm.getLinkProperties(network)
        linkProperties?.routes
            ?.mapNotNull { it.gateway as? Inet4Address }
            ?.forEach { candidates.addIp(it.hostAddress) }
        linkProperties?.linkAddresses
            ?.mapNotNull { it.address as? Inet4Address }
            ?.forEach { address ->
                candidates.addIp(address.hostAddress)
                candidates.addIp(gatewayGuess(address.hostAddress))
            }
        candidates.addIp(WifiDirectTransport.GROUP_OWNER_IP)
        candidates.addIp("192.168.4.1")
        return candidates.toList()
    }

    @Suppress("DEPRECATION")
    private fun fallbackWifiNetworks(pairNetwork: Network): List<Network> {
        val networks = linkedSetOf<Network>()
        cm.activeNetwork?.takeIf { it != pairNetwork }?.let { networks.add(it) }
        cm.allNetworks.filterTo(networks) { it != pairNetwork }
        return networks.filter { network ->
            cm.getNetworkCapabilities(network)
                ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }
    }

    private fun MutableSet<String>.addIp(ip: String?) {
        val parsed = runCatching { InetAddress.getByName(ip?.trim().orEmpty()) }
            .getOrNull() as? Inet4Address ?: return
        if (!parsed.isAnyLocalAddress && !parsed.isLoopbackAddress && !parsed.isMulticastAddress) {
            parsed.hostAddress?.let { add(it) }
        }
    }

    private fun gatewayGuess(ip: String?): String? {
        val parts = ip?.split('.') ?: return null
        if (parts.size != 4 || parts.last() == "1") return null
        return parts.take(3).joinToString(".") + ".1"
    }

    private fun canConnect(network: Network?, ip: String, speedPort: Int): Boolean {
        val socket = runCatching {
            network?.socketFactory?.createSocket() as? Socket ?: Socket()
        }.getOrNull() ?: return false
        return try {
            socket.tcpNoDelay = true
            socket.connect(InetSocketAddress(ip, speedPort), HOST_PROBE_TIMEOUT_MS)
            true
        } catch (_: Exception) {
            false
        } finally {
            runCatching { socket.close() }
        }
    }
}
