package com.localconnect.speedtest.wifidirect

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.net.wifi.WpsInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.localconnect.speedtest.util.NetUtils
import java.security.SecureRandom

class WifiDirectTransport(
    context: Context,
    private val onLog: (String) -> Unit,
    private val onGroupOwnerIp: (String) -> Unit,
) {
    private val appContext = context.applicationContext
    private val manager = appContext.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    private val channel = manager?.initialize(appContext, appContext.mainLooper) {
        onLog("Wi-Fi Direct channel disconnected.")
    }
    private val handler = Handler(Looper.getMainLooper())
    private val wifiRestore = WifiRestoreHelper(appContext, onLog)

    private var receiverRegistered = false
    private var autoConnect = false
    private var isHostRole = false
    private var connectingTo: String? = null
    private var lastP2pEnabled: Boolean? = null
    private var groupReady = false
    private var rediscoverRounds = 0
    private var currentGroupName = ""
    private var currentPassphrase = ""

    /** OEM 的 P2P 扫描窗口很短，客户端周期性重扫直到连上为止。 */
    private val rediscoverRunnable = object : Runnable {
        override fun run() {
            if (!autoConnect || groupReady || connectingTo != null) return
            if (rediscoverRounds >= MAX_REDISCOVER) {
                onLog("Still no usable peer after $MAX_REDISCOVER scan rounds. Confirm the " +
                    "host log shows 'group created', keep both apps in the foreground, and " +
                    "check the system WLAN Direct page can see the host at all.")
                return
            }
            rediscoverRounds++
            onLog("Re-scanning for peers (round $rediscoverRounds)...")
            try {
                manager?.discoverPeers(channel, null)
            } catch (_: SecurityException) {
            }
            handler.postDelayed(this, REDISCOVER_MS)
        }
    }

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
                    val enabled = state == WifiP2pManager.WIFI_P2P_STATE_ENABLED
                    if (enabled != lastP2pEnabled) {
                        lastP2pEnabled = enabled
                        onLog(
                            if (enabled) "Wi-Fi Direct framework: enabled."
                            else "Wi-Fi Direct framework: DISABLED - Wi-Fi is off or another " +
                                "feature (hotspot / cast) is blocking P2P."
                        )
                    }
                }
                WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> requestPeers()
                // The NetworkInfo extra is deprecated and null on some OEM builds,
                // so always ask the framework for the current connection state instead.
                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> requestConnectionInfo()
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
                    if (device != null) {
                        onLog("This device: ${device.deviceName} (${statusName(device.status)})")
                    }
                }
            }
        }
    }

    fun isSupported(): Boolean = manager != null && channel != null &&
        appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT)

    /** Android 13+ needs NEARBY_WIFI_DEVICES for all P2P ops; 10-12 need fine location. */
    fun hasPermission(): Boolean {
        val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.NEARBY_WIFI_DEVICES
        } else {
            Manifest.permission.ACCESS_FINE_LOCATION
        }
        return appContext.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED
    }

    fun startHost() {
        isHostRole = true
        generateSessionCredentials()
        if (!preflight()) return
        wifiRestore.rememberCurrentWifi()
        register()
        clearStaleP2pState { createGroupWithRetry() }
    }

    fun discoverAndConnect() {
        isHostRole = false
        if (!preflight()) return
        wifiRestore.rememberCurrentWifi()
        register()
        autoConnect = true
        connectingTo = null
        groupReady = false
        rediscoverRounds = 0
        clearStaleP2pState {
            discoverWithRetry()
            handler.postDelayed(rediscoverRunnable, REDISCOVER_MS)
        }
    }

    fun stop() {
        handler.removeCallbacksAndMessages(null)
        if (manager == null || channel == null) return
        manager.stopPeerDiscovery(channel, null)
        manager.cancelConnect(channel, null)
        manager.removeGroup(channel, null)
        unregister()
        autoConnect = false
        connectingTo = null
        groupReady = false
        wifiRestore.restoreAfterPair()
    }

    /** Fail fast with an actionable message instead of a SecurityException or silent BUSY. */
    private fun preflight(): Boolean {
        if (!isSupported()) {
            onLog("Wi-Fi Direct is not supported on this device.")
            return false
        }
        if (!hasPermission()) {
            val label = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                "Nearby devices"
            } else {
                "Location"
            }
            onLog("Missing $label permission. Grant it in the system dialog / app settings, then retry.")
            return false
        }
        val wifi = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        if (wifi?.isWifiEnabled == false) {
            onLog("Wi-Fi radio is OFF. Turn Wi-Fi on (no network join needed), then retry.")
            return false
        }
        val apLike = NetUtils.localIps().any {
            it.first.startsWith("swlan") || it.first.startsWith("ap")
        }
        if (apLike) {
            onLog("Warning: personal hotspot appears to be ON. Many chipsets cannot run a " +
                "hotspot and a Wi-Fi Direct group at the same time - turn the hotspot off.")
        }
        if (!locationServiceOn()) {
            // Officially only required below Android 13, but several OEM ROMs still
            // filter P2P scan results to zero while Location is off.
            onLog("Warning: system Location is OFF. Many devices return 0 P2P peers " +
                "until Location is turned on - enable it if discovery stays empty.")
        }
        return true
    }

    private fun locationServiceOn(): Boolean {
        val lm = appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return true
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            lm.isLocationEnabled
        } else {
            lm.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        }
    }

    @SuppressLint("MissingPermission")
    private fun createGroupWithRetry(attempt: Int = 0, forceLegacy: Boolean = false) {
        val listener = action(
            success = "Wi-Fi Direct group created. Waiting for client.",
            operation = "create group",
            onBusy = {
                retry("create group", attempt) {
                    deepClean { createGroupWithRetry(attempt + 1, forceLegacy) }
                }
            },
            onFailureExtra = { reason ->
                // Some OEMs reject config-based group creation - fall back to the
                // legacy call (band left to the OS) instead of giving up.
                if (!forceLegacy && reason != WifiP2pManager.BUSY &&
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                ) {
                    onLog("Retrying group creation without the 2.4GHz band preference...")
                    handler.postDelayed({ createGroupWithRetry(attempt, forceLegacy = true) }, 800)
                }
            },
        ) {
            requestConnectionInfo()
            handler.postDelayed({ logGroupInfo() }, 1000)
            // Visibility boost: some OEM stacks only surface this device to scanning
            // peers reliably while it is itself in discovery mode.
            try {
                manager?.discoverPeers(channel, null)
            } catch (_: SecurityException) {
            }
        }
        try {
            val ch = channel
            if (!forceLegacy && ch != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                // Pin the group to 2.4GHz: 5GHz/DFS group channels are a common reason
                // a beaconing group owner is invisible to cross-brand scanning phones.
                val config = WifiP2pConfig.Builder()
                    .setNetworkName(currentGroupName)
                    .setPassphrase(currentPassphrase)
                    .setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_2GHZ)
                    .build()
                manager?.createGroup(ch, config, listener)
            } else {
                manager?.createGroup(channel, listener)
            }
        } catch (e: SecurityException) {
            onLog("Create group blocked by missing permission: ${e.message}")
        } catch (e: IllegalArgumentException) {
            onLog("Config-based group rejected (${e.message}); using legacy group creation.")
            try {
                manager?.createGroup(channel, listener)
            } catch (_: SecurityException) {
            }
        }
    }

    /** 读取当前群组的真实凭据（无论 config/legacy 建群），供 BLE 凭据交换使用。 */
    @SuppressLint("MissingPermission")
    fun fetchGroupCredentials(callback: (ssid: String, passphrase: String) -> Unit) {
        try {
            manager?.requestGroupInfo(channel) { group ->
                val ssid = group?.networkName
                val pass = group?.passphrase
                if (ssid != null && pass != null) callback(ssid, pass)
            }
        } catch (_: SecurityException) {
        }
    }

    @SuppressLint("MissingPermission")
    private fun logGroupInfo() {
        try {
            manager?.requestGroupInfo(channel) { group ->
                if (group != null) {
                    val freq = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        "${group.frequency} MHz"
                    } else {
                        "unknown"
                    }
                    // Never log the passphrase — the diagnostics log is user-visible/exportable.
                    onLog("Group info: name '${group.networkName}', frequency $freq")
                }
            }
        } catch (_: SecurityException) {
        }
    }

    @SuppressLint("MissingPermission")
    private fun discoverWithRetry(attempt: Int = 0) {
        try {
            manager?.discoverPeers(channel, action(
                success = "Wi-Fi Direct discovery started.",
                operation = "discover peers",
                onBusy = {
                    retry("discover peers", attempt) {
                        deepClean { discoverWithRetry(attempt + 1) }
                    }
                },
            ) {})
        } catch (e: SecurityException) {
            onLog("Peer discovery blocked by missing permission: ${e.message}")
        }
    }

    @SuppressLint("MissingPermission")
    private fun requestPeers() {
        if (!autoConnect) return
        try {
            manager?.requestPeers(channel) { list ->
                val peers = list.deviceList.toList()
                if (peers.isEmpty()) {
                    onLog("Wi-Fi Direct peers: 0. Keep both phones on their transport screens.")
                    return@requestPeers
                }
                onLog("Wi-Fi Direct peers: " +
                    peers.joinToString { it.deviceName ?: it.deviceAddress ?: "?" })
                // Prefer the peer that already created a group (our host), so we do not
                // pair with a random TV/laptop that also speaks Wi-Fi Direct.
                val target = peers.firstOrNull { it.isGroupOwner } ?: peers.first()
                if (connectingTo != target.deviceAddress) connect(target)
            }
        } catch (e: SecurityException) {
            onLog("Peer query blocked by missing permission: ${e.message}")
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
        try {
            manager?.connect(channel, config, action(
                success = "Wi-Fi Direct connection requested. Accept the system dialog on the host if it appears.",
                operation = "connect",
                onBusy = {
                    retry("connect", attempt) {
                        connectingTo = null
                        clearStaleP2pState { connect(device, attempt + 1) }
                    }
                },
                onFailureExtra = {
                    connectingTo = null
                    // Connection failed for a non-BUSY reason: resume periodic scanning.
                    handler.postDelayed(rediscoverRunnable, REDISCOVER_MS)
                },
            ) {})
        } catch (e: SecurityException) {
            connectingTo = null
            onLog("Connect blocked by missing permission: ${e.message}")
        }
    }

    private fun requestConnectionInfo() {
        manager?.requestConnectionInfo(channel) { info ->
            if (!info.groupFormed) {
                if (groupReady) {
                    groupReady = false
                    wifiRestore.restoreAfterPair()
                }
                if (isHostRole || connectingTo != null) {
                    onLog("No Wi-Fi Direct group formed yet.")
                }
                return@requestConnectionInfo
            }
            if (!isHostRole && info.isGroupOwner) {
                onLog("This phone became the group owner, so there is no host to connect to. " +
                    "Start host mode on the other phone FIRST, then rediscover here.")
                return@requestConnectionInfo
            }
            val ip = info.groupOwnerAddress?.hostAddress
            if (ip != null) {
                groupReady = true
                onLog("Wi-Fi Direct group ready. Group owner: $ip")
                onGroupOwnerIp(ip)
            } else {
                onLog("Wi-Fi Direct group ready, but group owner IP is unavailable.")
            }
        }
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
        onFailureExtra: (Int) -> Unit = {},
        afterSuccess: () -> Unit,
    ) =
        object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                onLog(success)
                afterSuccess()
            }

            override fun onFailure(reason: Int) {
                onLog("Wi-Fi Direct $operation failed: ${reasonName(reason)} ($reason)")
                onFailureExtra(reason)
                if (reason == WifiP2pManager.BUSY) onBusy()
            }
        }

    private fun retry(operation: String, attempt: Int, block: () -> Unit) {
        if (attempt >= MAX_BUSY_RETRY) {
            onLog("Wi-Fi Direct $operation is still BUSY after ${MAX_BUSY_RETRY + 1} attempts. " +
                "Something else is holding P2P. Check: personal hotspot OFF, screen cast / " +
                "Miracast OFF, dual-WLAN acceleration OFF, OEM share services (Huawei Share / " +
                "Mi Share / OPPO Share) OFF. Then toggle Wi-Fi off-on and retry. " +
                "A reboot clears stuck P2P state as a last resort.")
            logExistingGroup()
            return
        }
        val delayMs = RETRY_BASE_MS * (1L shl attempt)
        onLog("Wi-Fi Direct is busy; deep-cleaning and retrying $operation in ${delayMs / 1000.0}s...")
        handler.postDelayed(block, delayMs)
    }

    /**
     * Heavier recovery between BUSY retries:
     * 1) delete stored persistent groups (a classic cause of endless BUSY),
     * 2) run a short discovery cycle to nudge a stuck p2p supplicant,
     * 3) then the normal stale-state cleanup.
     */
    @SuppressLint("MissingPermission")
    private fun deepClean(done: () -> Unit) {
        deletePersistentGroups()
        try {
            manager?.discoverPeers(channel, null)
        } catch (_: SecurityException) {
        }
        handler.postDelayed({
            manager?.stopPeerDiscovery(channel, null)
            clearStaleP2pState(done)
        }, KICK_MS)
    }

    /** Hidden API, best effort: clears remembered P2P groups that can wedge the framework. */
    private fun deletePersistentGroups() {
        try {
            val method = WifiP2pManager::class.java.getMethod(
                "deletePersistentGroup",
                WifiP2pManager.Channel::class.java,
                Int::class.javaPrimitiveType,
                WifiP2pManager.ActionListener::class.java,
            )
            for (netId in 0 until 32) {
                method.invoke(manager, channel, netId, null)
            }
            onLog("Cleared persistent P2P groups.")
        } catch (_: Exception) {
            // Hidden API blocked on this OS build; skip silently.
        }
    }

    @SuppressLint("MissingPermission")
    private fun logExistingGroup() {
        try {
            manager?.requestGroupInfo(channel) { group ->
                if (group != null) {
                    onLog("Diagnostic: a P2P group is ALREADY active - name '${group.networkName}', " +
                        "owner '${group.owner?.deviceName}'. A system feature likely owns it.")
                }
            }
        } catch (_: SecurityException) {
        }
    }

    private fun reasonName(reason: Int): String = when (reason) {
        WifiP2pManager.ERROR -> "ERROR"
        WifiP2pManager.P2P_UNSUPPORTED -> "P2P_UNSUPPORTED"
        WifiP2pManager.BUSY -> "BUSY"
        WifiP2pManager.NO_SERVICE_REQUESTS -> "NO_SERVICE_REQUESTS"
        else -> "UNKNOWN"
    }

    private fun statusName(status: Int): String = when (status) {
        WifiP2pDevice.AVAILABLE -> "available"
        WifiP2pDevice.INVITED -> "invited"
        WifiP2pDevice.CONNECTED -> "connected"
        WifiP2pDevice.FAILED -> "failed"
        WifiP2pDevice.UNAVAILABLE -> "unavailable"
        else -> "?"
    }

    private fun generateSessionCredentials() {
        currentGroupName = "DIRECT-LC-${randomToken(4).uppercase()}"
        currentPassphrase = randomToken(14)
        onLog("Generated one-time Wi-Fi Direct credentials for this host session.")
    }

    private fun randomToken(length: Int): String {
        val chars = "abcdefghijkmnopqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        val rnd = SecureRandom()
        return buildString {
            repeat(length) { append(chars[rnd.nextInt(chars.length)]) }
        }
    }

    companion object {
        private const val MAX_BUSY_RETRY = 4
        private const val P2P_SETTLE_MS = 500L
        private const val RETRY_BASE_MS = 1200L
        private const val KICK_MS = 1500L
        private const val MAX_REDISCOVER = 5
        private const val REDISCOVER_MS = 12_000L

        /**
         * 固定的群组凭据（Wi-Fi Direct 规范要求组名以 DIRECT-xy 开头）。
         * 客户端可用它们以普通 WiFi 方式加入群组（见 GroupJoiner），
         * 绕开 P2P 发现和主机侧邀请确认。GO 地址固定为 192.168.49.1。
         */
        const val GROUP_OWNER_IP = "192.168.49.1"
    }
}
