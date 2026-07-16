package com.localconnect.speedtest.host

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.localconnect.speedtest.R
import com.localconnect.speedtest.ble.BleHostAdvertiser
import com.localconnect.speedtest.chat.ChatActivity
import com.localconnect.speedtest.chat.SignalChannel
import com.localconnect.speedtest.databinding.ActivityHostBinding
import com.localconnect.speedtest.i18n.LocalizedActivity
import com.localconnect.speedtest.model.ProfileStore
import com.localconnect.speedtest.nearby.NearbyTransport
import com.localconnect.speedtest.transport.SessionPorts
import com.localconnect.speedtest.transport.TransportMode
import com.localconnect.speedtest.util.NetUtils
import com.localconnect.speedtest.wifidirect.WifiDirectTransport
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class HostActivity : LocalizedActivity() {

    private lateinit var binding: ActivityHostBinding
    private var server: SpeedTestServer? = null
    private var wifiDirect: WifiDirectTransport? = null
    private var bleAdvertiser: BleHostAdvertiser? = null
    private var bleStarted = false
    private var signalChannel: SignalChannel? = null
    private var peerProfileJson: String? = null
    private var resumed = false
    private var inviteShown = false
    private var pendingInvite = false
    private var inviteDialog: AlertDialog? = null
    private var inviteWaitedForProfile = false
    private var peerInChat = false
    private var launchedChat = false
    private var debugHostIpOverride = ""
    private var sessionPorts = SessionPorts.random()

    /** 最近一次 BLE 广播参数 (ssid, pass, ip)，用于回到本页时以最新资料重挂载荷 */
    private var lastBleArgs: Triple<String, String, String>? = null
    private val log = StringBuilder()

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
            if (grants.values.any { !it }) {
                appendLog(getString(R.string.host_permissions_denied))
            }
            restartTransport()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityHostBinding.inflate(layoutInflater)
        setContentView(binding.root)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        refreshIps()
        binding.buttonRefresh.text = getString(R.string.host_refresh_transport)
        binding.buttonRefresh.setOnClickListener {
            refreshIps()
            restartTransport()
        }
        binding.buttonApplyHostIp.setOnClickListener { applyDebugHostIp() }
        binding.radioGroupTransport.setOnCheckedChangeListener { _, _ -> restartTransport() }
        binding.buttonChat.setOnClickListener { enterChat() }

        val missing = missingPermissions()
        if (missing.isEmpty()) {
            restartTransport()
        } else {
            appendLog(getString(R.string.host_permissions_requesting))
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    private fun missingPermissions(): List<String> {
        val wanted = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            wanted.add(Manifest.permission.BLUETOOTH_SCAN)
            wanted.add(Manifest.permission.BLUETOOTH_ADVERTISE)
            wanted.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            wanted.add(Manifest.permission.NEARBY_WIFI_DEVICES)
        }
        return wanted.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
    }

    private fun restartTransport() {
        stopTransport()
        renderSpeed(0.0)
        when (selectedMode()) {
            TransportMode.WIFI_DIRECT -> startWifiDirectHost()
            TransportMode.GOOGLE_NEARBY -> startNearbyHost()
        }
    }

    private fun startWifiDirectHost() {
        appendLog(getString(R.string.host_start_wifi_direct))
        binding.textHotspotIp.text = getString(R.string.host_creating_group)
        startTcpServer()
        wifiDirect = WifiDirectTransport(
            context = this,
            onLog = ::appendLog,
            onGroupOwnerIp = { ip ->
                runOnUiThread {
                    binding.textHotspotIp.text = getString(R.string.host_group_owner_ip, ip)
                    startBleAdvertising(ip)
                    startSignalChannel()
                }
            },
        ).also { it.startHost() }
    }

    /** 用当前（最新）的资料重挂 BLE 载荷。改完"我的主页"回到本页会自动刷新。 */
    private fun armBlePayload() {
        val (ssid, pass, ip) = lastBleArgs ?: return
        val profile = ProfileStore.load(this)
        val name = profile.name.ifBlank { Build.MODEL ?: getString(R.string.host_title) }
        val displayName = "${profile.emoji.ifBlank { "😀" }} $name"
        val advertisedIp = debugHostIpOverride.ifBlank { ip }
        val adv = bleAdvertiser
            ?: BleHostAdvertiser(this, ::appendLog).also { bleAdvertiser = it }
        adv.start(displayName, ssid, pass, advertisedIp, sessionPorts, profile.toPreviewJson())
    }

    /** 群主监听信令端口：客户端加入/进聊天时，这里会收到资料与通知。 */
    private fun startSignalChannel() {
        if (signalChannel != null) return
        signalChannel = SignalChannel(
            context = this,
            isHost = true,
            hostIp = null,
            profileProvider = { ProfileStore.load(this).toJson() },
            listener = object : SignalChannel.Listener {
                override fun onPeerProfile(profileJson: String) {
                    peerProfileJson = profileJson
                    val name = com.localconnect.speedtest.model.UserProfile.fromJson(profileJson).name
                    runOnUiThread {
                        appendLog(getString(R.string.host_peer_joined, name))
                        if (pendingInvite || inviteShown) refreshEnterChatInvite()
                    }
                }

                override fun onPeerEnteredChat() {
                    runOnUiThread {
                        peerInChat = true
                        showEnterChatInvite()
                    }
                }

                override fun onPeerLeftChat() {
                    runOnUiThread { clearPeerChatInvite(showStatus = true) }
                }

                override fun onLog(msg: String) = appendLog(msg)
            },
        ).also { it.start() }
    }

    private fun enterChat() {
        launchedChat = true
        signalChannel?.sendEnterChat()
        inviteShown = false
        startActivity(
            android.content.Intent(this, ChatActivity::class.java)
                .putExtra(ChatActivity.EXTRA_MODE, "host")
        )
    }

    /** 对方先进聊天 → 弹出对方资料卡并询问是否进入。本页不在前台时排队，回来再弹。 */
    private fun showEnterChatInvite() {
        if (!peerInChat || launchedChat) return
        if (!resumed) {
            pendingInvite = true
            return
        }
        if (peerProfileJson == null && !inviteWaitedForProfile) {
            inviteWaitedForProfile = true
            pendingInvite = true
            binding.root.postDelayed({
                if (pendingInvite && resumed) {
                    pendingInvite = false
                    showEnterChatInvite()
                }
            }, 900)
            return
        }
        if (inviteShown) return
        inviteWaitedForProfile = false
        inviteShown = true
        val peer = peerProfileJson?.let {
            com.localconnect.speedtest.model.UserProfile.fromJson(it)
        }
        val view = com.localconnect.speedtest.chat.ProfileCard.build(
            this,
            peer,
            getString(R.string.host_invite_waiting),
        )
        inviteDialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.host_invite_title)
            .setView(view)
            .setPositiveButton(R.string.host_invite_enter) { _, _ -> enterChat() }
            .setNegativeButton(R.string.host_invite_later, null)
            .setOnDismissListener {
                inviteShown = false
                inviteDialog = null
            }
            .show()
    }

    private fun refreshEnterChatInvite() {
        if (!peerInChat) return
        if (inviteShown) {
            inviteDialog?.dismiss()
            inviteShown = false
        }
        pendingInvite = false
        inviteWaitedForProfile = false
        showEnterChatInvite()
    }

    private fun clearPeerChatInvite(showStatus: Boolean) {
        peerInChat = false
        pendingInvite = false
        inviteWaitedForProfile = false
        if (inviteShown) {
            inviteDialog?.dismiss()
            inviteShown = false
        }
        if (showStatus) appendLog(getString(R.string.signal_peer_left_chat))
    }

    /** 群组就绪后开 BLE 广播：客户端"扫描附近的人"即可看到并点选加入。 */
    private fun startBleAdvertising(hostIp: String) {
        if (bleStarted) return
        bleStarted = true
        wifiDirect?.fetchGroupCredentials { ssid, pass ->
            runOnUiThread {
                lastBleArgs = Triple(ssid, pass, hostIp)
                armBlePayload()
            }
        }
    }

    private fun applyDebugHostIp() {
        debugHostIpOverride = binding.editDebugHostIp.text.toString().trim()
        if (bleStarted) armBlePayload()
        val shown = debugHostIpOverride.ifBlank { getString(R.string.host_debug_ip_auto) }
        appendLog(getString(R.string.host_debug_ip_applied, shown))
    }

    private fun startNearbyHost() {
        appendLog(getString(R.string.host_start_nearby))
        binding.textHotspotIp.text = getString(R.string.host_nearby_advertising)
        NearbyTransport.startHost(
            context = this,
            name = Build.MODEL ?: "Android Host",
            log = ::appendLog,
            speed = ::renderSpeed,
        )
    }

    private fun startTcpServer() {
        server = SpeedTestServer(
            context = this,
            deviceName = Build.MODEL ?: "Android Host",
            onLog = ::appendLog,
            onSpeed = ::renderSpeed,
        )
        server?.start()
    }

    private fun stopTransport() {
        server?.stop()
        server = null
        wifiDirect?.stop()
        wifiDirect = null
        bleAdvertiser?.stop()
        bleStarted = false
        signalChannel?.stop()
        signalChannel = null
        NearbyTransport.stop()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        if (launchedChat) {
            launchedChat = false
            signalChannel?.sendLeaveChat()
        }
        // 从"我的主页"改完资料回来 → 用最新资料重挂 BLE 载荷
        if (bleStarted) armBlePayload()
        if (pendingInvite && peerInChat) {
            pendingInvite = false
            showEnterChatInvite()
        }
    }

    override fun onPause() {
        super.onPause()
        resumed = false
    }

    private fun selectedMode(): TransportMode =
        if (binding.radioGoogleNearby.isChecked) TransportMode.GOOGLE_NEARBY else TransportMode.WIFI_DIRECT

    private fun refreshIps() {
        val ips = NetUtils.localIps()
        binding.textIps.text =
            if (ips.isEmpty()) getString(R.string.host_no_ipv4)
            else ips.joinToString("\n") { "- ${it.first}: ${it.second}" }
        if (selectedMode() == TransportMode.WIFI_DIRECT) {
            binding.textHotspotIp.text = getString(R.string.host_wifi_direct_hint)
        }
    }

    private fun appendLog(msg: String) {
        runOnUiThread {
            val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
            log.append("[").append(ts).append("] ").append(msg).append('\n')
            binding.textLog.text = log
            binding.scrollLog.post { binding.scrollLog.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private fun renderSpeed(mbps: Double) {
        runOnUiThread {
            binding.textLiveSpeed.text =
                if (mbps <= 0.0) getString(R.string.host_idle) else String.format(Locale.US, "%.1f Mbps", mbps)
        }
    }

    override fun onDestroy() {
        stopTransport()
        super.onDestroy()
    }
}
