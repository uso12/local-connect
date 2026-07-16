package com.localconnect.speedtest.wifidirect

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper

@Suppress("DEPRECATION")
internal class WifiRestoreHelper(
    context: Context,
    private val onLog: (String) -> Unit,
) {
    private val appContext = context.applicationContext
    private val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val wifi = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val handler = Handler(Looper.getMainLooper())

    private var snapshot: Snapshot? = null

    fun rememberCurrentWifi() {
        snapshot = readSnapshot()
        snapshot?.label?.let { onLog("Remembered Wi-Fi before Pair: $it") }
    }

    fun restoreAfterPair() {
        val previous = snapshot ?: return
        snapshot = null
        cm.bindProcessToNetwork(null)
        handler.removeCallbacksAndMessages(null)

        val reconnectRequested = requestReconnect(previous)
        val target = previous.label ?: "the previous/default Wi-Fi"
        onLog(
            if (reconnectRequested) {
                "Pair network released; restoring Wi-Fi: $target"
            } else {
                "Pair network released; Android is restoring Wi-Fi: $target"
            }
        )

        scheduleRestoreCheck(previous, attempt = 0)
    }

    @SuppressLint("MissingPermission")
    private fun readSnapshot(): Snapshot {
        val info = currentWifiInfo()
        val network = currentWifiNetwork()
        return Snapshot(
            network = network,
            ssid = cleanSsid(info?.ssid),
            bssid = cleanBssid(info?.bssid),
            networkId = info?.networkId?.takeIf { it >= 0 },
        )
    }

    private fun currentWifiNetwork(): Network? {
        val bound = cm.boundNetworkForProcess
        if (bound != null && isWifi(bound)) return bound
        val active = cm.activeNetwork
        if (active != null && isWifi(active)) return active
        return cm.allNetworks.firstOrNull { network ->
            val caps = cm.getNetworkCapabilities(network)
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } ?: cm.allNetworks.firstOrNull { isWifi(it) }
    }

    private fun isWifi(network: Network): Boolean =
        cm.getNetworkCapabilities(network)
            ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true

    @SuppressLint("MissingPermission")
    private fun currentWifiInfo(): WifiInfo? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val networks = listOfNotNull(cm.boundNetworkForProcess, cm.activeNetwork) +
                cm.allNetworks.toList()
            networks.forEach { network ->
                val info = cm.getNetworkCapabilities(network)?.transportInfo as? WifiInfo
                if (info != null && cleanSsid(info.ssid) != null) return info
            }
        }
        return runCatching { wifi?.connectionInfo }.getOrNull()
    }

    @Suppress("DEPRECATION")
    private fun requestReconnect(previous: Snapshot): Boolean {
        val manager = wifi ?: return false
        if (!manager.isWifiEnabled) return false
        val selectedPreviousNetwork = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            previous.networkId?.let { runCatching { manager.enableNetwork(it, true) }.getOrDefault(false) }
                ?: false
        } else {
            false
        }
        val reconnecting = runCatching { manager.reconnect() }.getOrDefault(false)
        val reassociating = runCatching { manager.reassociate() }.getOrDefault(false)
        return selectedPreviousNetwork || reconnecting || reassociating
    }

    private fun scheduleRestoreCheck(previous: Snapshot, attempt: Int) {
        val delay = RESTORE_CHECK_DELAYS_MS.getOrElse(attempt) { RESTORE_CHECK_DELAYS_MS.last() }
        handler.postDelayed({ reportRestoreResult(previous, attempt) }, delay)
    }

    private fun reportRestoreResult(previous: Snapshot, attempt: Int) {
        val info = currentWifiInfo()
        val ssid = cleanSsid(info?.ssid)
        val bssid = cleanBssid(info?.bssid)
        val restored = when {
            previous.ssid != null && previous.ssid == ssid -> true
            previous.bssid != null && previous.bssid == bssid -> true
            previous.network != null && previous.network == currentWifiNetwork() -> true
            else -> false
        }
        when {
            restored -> onLog("Wi-Fi restored: ${previous.label ?: ssid ?: "default Wi-Fi"}.")
            ssid != null && previous.label == null -> onLog("Wi-Fi is back on: $ssid.")
            attempt < RESTORE_CHECK_DELAYS_MS.lastIndex -> {
                requestReconnect(previous)
                onLog("Waiting for Android to restore Wi-Fi: ${previous.label ?: "default Wi-Fi"}...")
                scheduleRestoreCheck(previous, attempt + 1)
            }
            ssid != null -> onLog(
                "Wi-Fi is connected to $ssid; select ${previous.label} in system Wi-Fi " +
                    "settings if Android does not switch back automatically."
            )
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> onLog(
                "Android did not restore the previous Wi-Fi automatically. Android 10+ can " +
                    "block apps from forcing a saved network; open system Wi-Fi if it stays disconnected."
            )
            else -> onLog("Waiting for Android to restore the previous Wi-Fi.")
        }
    }

    private fun cleanSsid(raw: String?): String? {
        val value = raw
            ?.trim()
            ?.removePrefix("\"")
            ?.removeSuffix("\"")
            ?: return null
        return value.takeUnless {
            it.isBlank() || it.equals("<unknown ssid>", ignoreCase = true) || it == "0x"
        }
    }

    private fun cleanBssid(raw: String?): String? {
        val value = raw?.trim()?.lowercase() ?: return null
        return value.takeUnless {
            it.isBlank() || it == "00:00:00:00:00:00" || it == "02:00:00:00:00:00"
        }
    }

    private data class Snapshot(
        val network: Network?,
        val ssid: String?,
        val bssid: String?,
        val networkId: Int?,
    ) {
        val label: String?
            get() = ssid ?: bssid
    }

    companion object {
        fun releaseProcessBindingAndReconnect(context: Context) {
            val appContext = context.applicationContext
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            cm?.bindProcessToNetwork(null)
            val wifi = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
            if (!wifi.isWifiEnabled) return
            runCatching { wifi.reconnect() }
            runCatching { wifi.reassociate() }
        }

        private val RESTORE_CHECK_DELAYS_MS = longArrayOf(1_500L, 3_500L, 7_000L, 12_000L)
    }
}
