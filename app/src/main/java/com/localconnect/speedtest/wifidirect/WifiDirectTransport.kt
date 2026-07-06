package com.localconnect.speedtest.wifidirect

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.NetworkInfo
import android.net.wifi.WpsInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build

class WifiDirectTransport(
    private val context: Context,
    private val onLog: (String) -> Unit,
    private val onGroupOwnerIp: (String) -> Unit,
) {
    private val appContext = context.applicationContext
    private val manager = appContext.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    private val channel = manager?.initialize(appContext, appContext.mainLooper) {
        onLog("Wi-Fi Direct channel disconnected.")
    }

    private var receiverRegistered = false
    private var autoConnect = false
    private var connectingTo: String? = null

    private val filter = IntentFilter().apply {
        addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
        addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
        addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
        addAction(WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION)
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> {
                    val state = intent.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE, -1)
                    onLog(if (state == WifiP2pManager.WIFI_P2P_STATE_ENABLED) {
                        "Wi-Fi Direct is enabled."
                    } else {
                        "Wi-Fi Direct is disabled on this device."
                    })
                }
                WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> requestPeers()
                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> {
                    @Suppress("DEPRECATION")
                    val networkInfo = intent.getParcelableExtra<NetworkInfo>(WifiP2pManager.EXTRA_NETWORK_INFO)
                    if (networkInfo?.isConnected == true) {
                        requestConnectionInfo()
                    } else {
                        onLog("Wi-Fi Direct disconnected.")
                    }
                }
                WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION -> {
                    val device = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(
                            WifiP2pManager.EXTRA_WIFI_P2P_DEVICE,
                            WifiP2pDevice::class.java,
                        )
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(WifiP2pManager.EXTRA_WIFI_P2P_DEVICE)
                    }
                    if (device != null) onLog("This device: ${device.deviceName}.")
                }
            }
        }
    }

    fun isSupported(): Boolean = manager != null && channel != null &&
        appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT)

    fun startHost() {
        if (!isSupported()) {
            onLog("Wi-Fi Direct is not supported on this device.")
            return
        }
        register()
        removeGroup {
            manager?.createGroup(channel, action("Wi-Fi Direct group created. Waiting for client.") {
                requestConnectionInfo()
            })
        }
    }

    fun discoverAndConnect() {
        if (!isSupported()) {
            onLog("Wi-Fi Direct is not supported on this device.")
            return
        }
        register()
        autoConnect = true
        connectingTo = null
        manager?.discoverPeers(channel, action("Wi-Fi Direct discovery started.") {})
    }

    fun stop() {
        if (!isSupported()) return
        manager?.stopPeerDiscovery(channel, null)
        manager?.removeGroup(channel, null)
        unregister()
        autoConnect = false
        connectingTo = null
    }

    @SuppressLint("MissingPermission")
    private fun requestPeers() {
        manager?.requestPeers(channel) { list ->
            val peers = list.deviceList.sortedBy { it.deviceName.orEmpty() }
            onLog("Wi-Fi Direct peers: ${peers.size}.")
            val target = peers.firstOrNull()
            if (autoConnect && target != null && connectingTo != target.deviceAddress) {
                connect(target)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun connect(device: WifiP2pDevice) {
        connectingTo = device.deviceAddress
        val config = WifiP2pConfig().apply {
            deviceAddress = device.deviceAddress
            wps.setup = WpsInfo.PBC
            groupOwnerIntent = 0
        }
        onLog("Connecting to Wi-Fi Direct peer: ${device.deviceName}.")
        manager?.connect(channel, config, action("Wi-Fi Direct connection requested.") {})
    }

    private fun requestConnectionInfo() {
        manager?.requestConnectionInfo(channel) { info ->
            if (info.groupFormed) {
                val ip = info.groupOwnerAddress?.hostAddress
                if (ip != null) {
                    onLog("Wi-Fi Direct group ready. Group owner: $ip")
                    onGroupOwnerIp(ip)
                } else {
                    onLog("Wi-Fi Direct group ready, but group owner IP is unavailable.")
                }
            }
        }
    }

    private fun removeGroup(done: () -> Unit) {
        manager?.removeGroup(channel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() = done()
            override fun onFailure(reason: Int) = done()
        })
    }

    private fun register() {
        if (receiverRegistered) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            appContext.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            appContext.registerReceiver(receiver, filter)
        }
        receiverRegistered = true
    }

    private fun unregister() {
        if (!receiverRegistered) return
        runCatching { appContext.unregisterReceiver(receiver) }
        receiverRegistered = false
    }

    private fun action(success: String, afterSuccess: () -> Unit) =
        object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                onLog(success)
                afterSuccess()
            }

            override fun onFailure(reason: Int) {
                onLog("Wi-Fi Direct action failed: $reason")
            }
        }
}
