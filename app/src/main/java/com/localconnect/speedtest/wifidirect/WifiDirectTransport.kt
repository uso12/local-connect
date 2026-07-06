package com.localconnect.speedtest.wifidirect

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
import android.os.Handler
import android.os.Looper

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
    private val handler = Handler(Looper.getMainLooper())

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
        clearStaleP2pState {
            createGroupWithRetry()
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
        clearStaleP2pState {
            discoverWithRetry()
        }
    }

    fun stop() {
        if (!isSupported()) return
        manager?.stopPeerDiscovery(channel, null)
        manager?.cancelConnect(channel, null)
        manager?.removeGroup(channel, null)
        unregister()
        autoConnect = false
        connectingTo = null
    }

    private fun createGroupWithRetry(attempt: Int = 0) {
        manager?.createGroup(channel, action(
            success = "Wi-Fi Direct group created. Waiting for client.",
            operation = "create group",
            onBusy = {
                retry("create group", attempt) {
                    clearStaleP2pState { createGroupWithRetry(attempt + 1) }
                }
            },
        ) {
            requestConnectionInfo()
        })
    }

    private fun discoverWithRetry(attempt: Int = 0) {
        manager?.discoverPeers(channel, action(
            success = "Wi-Fi Direct discovery started.",
            operation = "discover peers",
            onBusy = {
                retry("discover peers", attempt) {
                    clearStaleP2pState { discoverWithRetry(attempt + 1) }
                }
            },
        ) {})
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
    private fun connect(device: WifiP2pDevice, attempt: Int = 0) {
        connectingTo = device.deviceAddress
        val config = WifiP2pConfig().apply {
            deviceAddress = device.deviceAddress
            wps.setup = WpsInfo.PBC
            groupOwnerIntent = 0
        }
        onLog("Connecting to Wi-Fi Direct peer: ${device.deviceName}.")
        manager?.stopPeerDiscovery(channel, null)
        manager?.connect(channel, config, action(
            success = "Wi-Fi Direct connection requested.",
            operation = "connect",
            onBusy = {
                retry("connect", attempt) {
                    connectingTo = null
                    clearStaleP2pState { connect(device, attempt + 1) }
                }
            },
            onFailureExtra = {
                connectingTo = null
            },
        ) {})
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

    private fun clearStaleP2pState(done: () -> Unit) {
        manager?.stopPeerDiscovery(channel, null)
        manager?.cancelConnect(channel, null)
        manager?.removeGroup(channel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                handler.postDelayed(done, P2P_SETTLE_MS)
            }

            override fun onFailure(reason: Int) {
                handler.postDelayed(done, P2P_SETTLE_MS)
            }
        }) ?: handler.postDelayed(done, P2P_SETTLE_MS)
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

    private fun action(
        success: String,
        operation: String,
        onBusy: () -> Unit = {},
        onFailureExtra: () -> Unit = {},
        afterSuccess: () -> Unit,
    ) =
        object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                onLog(success)
                afterSuccess()
            }

            override fun onFailure(reason: Int) {
                onLog("Wi-Fi Direct $operation failed: ${reasonName(reason)} ($reason)")
                onFailureExtra()
                if (reason == WifiP2pManager.BUSY) onBusy()
            }
        }

    private fun retry(operation: String, attempt: Int, block: () -> Unit) {
        if (attempt >= MAX_BUSY_RETRY) {
            onLog("Wi-Fi Direct $operation is still busy after retries. Toggle Wi-Fi or wait 10s, then try again.")
            return
        }
        onLog("Wi-Fi Direct is busy; clearing stale state and retrying $operation...")
        handler.postDelayed(block, RETRY_DELAY_MS)
    }

    private fun reasonName(reason: Int): String = when (reason) {
        WifiP2pManager.ERROR -> "ERROR"
        WifiP2pManager.P2P_UNSUPPORTED -> "P2P_UNSUPPORTED"
        WifiP2pManager.BUSY -> "BUSY"
        WifiP2pManager.NO_SERVICE_REQUESTS -> "NO_SERVICE_REQUESTS"
        else -> "UNKNOWN"
    }

    companion object {
        private const val MAX_BUSY_RETRY = 2
        private const val P2P_SETTLE_MS = 500L
        private const val RETRY_DELAY_MS = 900L
    }
}
