package com.localconnect.speedtest.host

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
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
import com.localconnect.speedtest.diagnostics.DiagnosticsActivity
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
    private var autoHost = false
    private var grantNonce: String? = null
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

        if (intent.getBooleanExtra(EXTRA_CLEAN, false)) applyCleanMode()
        autoHost = intent.getBooleanExtra(EXTRA_AUTO_HOST, false)
        grantNonce = intent.getStringExtra(EXTRA_GRANT_NONCE)
        if (autoHost) {
            // The acceptor never operates this page: it is a transient "connecting" state on the
            // way into the chat, not the legacy be-discoverable console. The manual chat button
            // returns only if the stall watchdog fires.
            binding.textHostTitle.text = getString(R.string.host_auto_connecting_title)
            binding.textHostSubtitle.text = getString(R.string.host_auto_connecting_sub)
            binding.textHostSubtitle.visibility = View.VISIBLE
            binding.buttonChat.visibility = View.GONE
        }
        // The host GATT server is about to own SERVICE_UUID; silence the presence advertiser so
        // the joining peer cannot resolve the wrong service instance (restored in onDestroy).
        com.localconnect.speedtest.PresenceService.setHostingSuppression(this, true)
        if (intent.getStringExtra(EXTRA_DIAGNOSTICS_TRANSPORT) == DiagnosticsActivity.TRANSPORT_NEARBY) {
            binding.radioGoogleNearby.isChecked = true
        }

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

        if (autoHost) {
            // On-demand hosting must never die silently: if the group hasn't formed by now the
            // reason (missing Nearby-devices permission, Wi-Fi off, BUSY exhausted) is sitting in
            // the console clean mode hides — reveal it instead of leaving a dead screen.
            binding.root.postDelayed({
                if (!launchedChat && !isFinishing && !isDestroyed) {
                    binding.textHotspotIp.visibility = View.VISIBLE
                    binding.hostDebugSection.visibility = View.VISIBLE
                    binding.buttonChat.visibility = View.VISIBLE
                    appendLog(getString(R.string.host_auto_stalled))
                }
            }, AUTO_HOST_STALL_MS)
        }
    }

    /** Discoverable (clean) mode: same transport, but hide the diagnostics chrome. */
    private fun applyCleanMode() {
        binding.textHostTitle.text = getString(R.string.host_clean_title)
        binding.textHostSubtitle.visibility = View.VISIBLE
        binding.textHotspotIp.visibility = View.GONE
        binding.hostDebugSection.visibility = View.GONE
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
        sessionPorts = SessionPorts.random()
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
                    // Auto-host (peer already consented on their side): jump straight into the chat
                    // so OUR chat TCP server is listening BEFORE the client joins. The old flow
                    // waited for the client's "entered chat" signal first, which left the client
                    // sitting on "waiting for peer" while we reacted. Chat shows "connecting" inline.
                    if (autoHost && !launchedChat) {
                        binding.root.postDelayed({ if (!launchedChat) enterChat() }, 400)
                    }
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
        adv.start(displayName, ssid, pass, advertisedIp, sessionPorts, profile.toPreviewJson(), grantNonce)
    }

    /** 群主监听信令端口：客户端加入/进聊天时，这里会收到资料与通知。 */
    private fun startSignalChannel() {
        if (signalChannel != null) return
        signalChannel = SignalChannel(
            context = this,
            isHost = true,
            hostIp = null,
            port = sessionPorts.signalPort,
            // Wi-Fi is up by the time the signal channel connects — send the full profile shell
            // (bounded: full-res avatar + small media thumbnails, no raw media bytes) so the
            // enter-chat invite dialog shows a sharp photo instead of the 96px BLE preview.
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
                .putExtra(ChatActivity.EXTRA_CHAT_PORT, sessionPorts.chatPort)
                .putExtra(ChatActivity.EXTRA_AUDIO_PORT, sessionPorts.audioPort)
                .putExtra(ChatActivity.EXTRA_VIDEO_PORT, sessionPorts.videoPort)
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
        // On-demand host: the peer already chose us on their side, so skip the manual prompt.
        if (autoHost) { enterChat(); return }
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
            ports = sessionPorts,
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
        if (launchedChat && autoHost) {
            // On-demand hosting exists only to carry one chat: returning from it goes straight
            // back to the radar. Lingering here re-showed the legacy console and re-triggered
            // "peer entered chat" dialogs for a conversation the user deliberately left.
            signalChannel?.sendLeaveChat()
            finish()
            return
        }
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
        // The on-screen console is hidden in clean mode; logcat must still carry every transport
        // message or a stalled host (permission denied, Wi-Fi off, BUSY exhausted) is undiagnosable.
        Log.i(TAG, msg)
        runOnUiThread {
            val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
            log.append("[").append(ts).append("] ").append(msg).append('\n')
            binding.textLog.text = log
            binding.textLog.post {
                val bottom = (binding.textLog.layout?.height ?: 0) - binding.textLog.height
                binding.textLog.scrollTo(0, bottom.coerceAtLeast(0))
            }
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
        com.localconnect.speedtest.PresenceService.setHostingSuppression(this, false)
        com.localconnect.speedtest.chat.ProfileCard.cleanupCache(this)
        super.onDestroy()
    }

    companion object {
        /** true = clean "be discoverable" UI; false (default) = full diagnostics console. */
        const val EXTRA_CLEAN = "clean"

        /** true = on-demand host (peer requested us): auto-enter chat when the peer joins. */
        const val EXTRA_AUTO_HOST = "autoHost"

        /** Hex nonce from the consented request — credentials are granted to it exactly once. */
        const val EXTRA_GRANT_NONCE = "grantNonce"

        /** Transport preselected by the unified debug-only diagnostics console. */
        const val EXTRA_DIAGNOSTICS_TRANSPORT = "diagnosticsTransport"

        /** Auto-host grace before the hidden console is revealed with the stall reason. */
        private const val AUTO_HOST_STALL_MS = 25_000L

        private const val TAG = "LocalConnect.Host"
    }
}
