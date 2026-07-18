package com.localconnect.speedtest.client

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.localconnect.speedtest.PeerDetailActivity
import com.localconnect.speedtest.R
import com.localconnect.speedtest.databinding.ActivityClientBinding
import com.localconnect.speedtest.diagnostics.DiagnosticsActivity
import com.localconnect.speedtest.diagnostics.DiagnosticsRecordStore
import com.localconnect.speedtest.i18n.LocalizedActivity
import com.localconnect.speedtest.model.TestRecord
import com.localconnect.speedtest.ble.BleScanner
import com.localconnect.speedtest.ble.PeerIdentity
import com.localconnect.speedtest.chat.ChatActivity
import com.localconnect.speedtest.chat.SignalChannel
import com.localconnect.speedtest.nearby.NearbyTransport
import com.localconnect.speedtest.transport.SessionPorts
import com.localconnect.speedtest.transport.TransportMode
import com.localconnect.speedtest.util.NetUtils
import com.localconnect.speedtest.wifidirect.GroupJoiner
import com.localconnect.speedtest.wifidirect.WifiDirectTransport
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

class ClientActivity : LocalizedActivity() {

    private lateinit var binding: ActivityClientBinding
    private lateinit var monitor: WifiSignalMonitor
    private var wifiDirect: WifiDirectTransport? = null
    private var groupJoiner: GroupJoiner? = null
    private var bleScanner: BleScanner? = null
    private val nearbyHosts = mutableMapOf<String, BleScanner.NearbyHost>()
    private var signalChannel: SignalChannel? = null
    private var peerProfileJson: String? = null
    private var resumed = false
    private var inviteShown = false
    private var pendingInvite = false
    private var inviteDialog: AlertDialog? = null
    private var inviteWaitedForProfile = false
    private var peerInChat = false
    private var launchedChat = false
    private var sessionPorts = SessionPorts()
    private var portsJob: Job? = null
    private var discoverFallbackJob: Job? = null
    private var profileFetchToken = 0
    private var cleanMode = false
    private var targetAddr: String? = null
    private var targetName: String = ""

    /** Stable peerId of the target (adv v2) — matching is exact, name is display-only. */
    private var targetPeerId: String = ""

    /** Per-attempt nonce sent with the host request; the host grants credentials to it once. */
    private var directNonce: String = ""
    private var pendingDirectConnect = false
    private var directDevice: android.bluetooth.BluetoothDevice? = null
    private var directDeadline = 0L

    /** Bumped on every direct-flow step; stale watchdogs/callbacks compare and no-op. */
    private var directToken = 0

    /**
     * Address that served a profile but NO credentials (a presence server, not the host). Rescans
     * prefer any other same-name address — the host advertisement — over this one.
     */
    private var directAvoidAddr: String? = null

    private val records = mutableListOf<TestRecord>()
    private var lastPing: SpeedTestClient.PingStats? = null

    @Volatile
    private var currentSignal: WifiSignalMonitor.Signal? = null
    private var testing = false

    private val signalHandler = Handler(Looper.getMainLooper())
    private val signalPoll = object : Runnable {
        override fun run() {
            currentSignal = monitor.read()
            renderSignal(currentSignal)
            signalHandler.postDelayed(this, 1000)
        }
    }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
            binding.textConnStatus.text = if (grants.values.any { !it }) {
                getString(R.string.client_permissions_denied)
            } else {
                getString(R.string.client_permissions_granted)
            }
            if (pendingDirectConnect && missingPermissions().isEmpty()) startDirectConnect()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityClientBinding.inflate(layoutInflater)
        setContentView(binding.root)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        targetAddr = intent.getStringExtra(EXTRA_TARGET_ADDR)
        targetName = intent.getStringExtra(EXTRA_TARGET_NAME) ?: ""
        targetPeerId = intent.getStringExtra(EXTRA_TARGET_ID) ?: ""

        monitor = WifiSignalMonitor(this)
        if (intent.getStringExtra(EXTRA_DIAGNOSTICS_TRANSPORT) == DiagnosticsActivity.TRANSPORT_NEARBY) {
            binding.radioGoogleNearby.isChecked = true
        }
        records.addAll(DiagnosticsRecordStore.load(this))
        requestPermissionsIfNeeded()

        binding.buttonDiscover.setOnClickListener { discover() }
        binding.buttonScanNearby.setOnClickListener { scanNearby() }
        binding.buttonProximity.setOnClickListener { toggleProximity() }

        if (intent.getBooleanExtra(EXTRA_CLEAN, false)) applyCleanMode()
        binding.buttonChat.setOnClickListener { enterChat() }
        binding.buttonPing.setOnClickListener { launchTest { doPing(it) } }
        binding.buttonDownload.setOnClickListener { launchTest { doThroughput(it, isDownload = true) } }
        binding.buttonUpload.setOnClickListener { launchTest { doThroughput(it, isDownload = false) } }
        binding.buttonFull.setOnClickListener {
            launchTest { endpoint ->
                doPing(endpoint)
                doThroughput(endpoint, isDownload = true)
                doThroughput(endpoint, isDownload = false)
            }
        }
        binding.buttonExport.setOnClickListener { exportCsv() }
        binding.radioGroupTransport.setOnCheckedChangeListener { _, _ ->
            binding.editIp.setText("")
            binding.textConnStatus.text = getString(R.string.client_mode_selected, selectedModeLabel())
        }
        binding.textConnStatus.text = getString(R.string.client_mode_selected, selectedModeLabel())
        renderRecords()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        signalHandler.post(signalPoll)
        if (launchedChat && cleanMode) {
            // The ceremony flow exists only to reach one chat: leaving that chat returns to the
            // radar. Staying here exposed the diagnostics console and re-showed "peer entered
            // chat" invites for a conversation the user deliberately left.
            signalChannel?.sendLeaveChat()
            finish()
            return
        }
        if (launchedChat) {
            launchedChat = false
            signalChannel?.sendLeaveChat()
        }
        if (pendingInvite && peerInChat) {
            pendingInvite = false
            showEnterChatInvite()
        }
    }

    override fun onPause() {
        super.onPause()
        resumed = false
        signalHandler.removeCallbacks(signalPoll)
    }

    override fun onStop() {
        super.onStop()
        if (isFinishing) releasePairTransports()
    }

    override fun onDestroy() {
        com.localconnect.speedtest.ble.HostRequestRouter.unregister(crossedRequestHandler)
        stopProximity()
        releasePairTransports()
        com.localconnect.speedtest.chat.ProfileCard.cleanupCache(this)
        super.onDestroy()
    }

    private fun releasePairTransports() {
        wifiDirect?.stop()
        wifiDirect = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) groupJoiner?.release()
        groupJoiner = null
        bleScanner?.release()
        bleScanner = null
        signalChannel?.stop()
        signalChannel = null
        NearbyTransport.stop()
    }

    /** 加入主机成功后：填 IP、启动信令通道（用于进聊天互相通知）。 */
    private fun onHostReady(ip: String) {
        if (ceremonyView != null) logDirectState("host_route_ready")
        binding.editIp.setText(ip)
        if (ip.isBlank() || ip.startsWith("Nearby")) return
        signalChannel?.stop()
        signalChannel = SignalChannel(
            context = this,
            isHost = false,
            hostIp = ip,
            port = sessionPorts.signalPort,
            // Wi-Fi is up here — full profile shell (sharp avatar + thumbnails, no raw media).
            profileProvider = { com.localconnect.speedtest.model.ProfileStore.load(this).toJson() },
            listener = object : SignalChannel.Listener {
                override fun onPeerProfile(profileJson: String) {
                    peerProfileJson = profileJson
                    val name = com.localconnect.speedtest.model.UserProfile.fromJson(profileJson).name
                    runOnUiThread {
                        binding.textConnStatus.text = getString(R.string.client_connected_host, name)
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

                override fun onLog(msg: String) {
                    runOnUiThread { binding.textConnStatus.text = msg }
                }
            },
        ).also { it.start() }

        // Ceremony: Wi-Fi is up → flash the final step, then open the chat almost immediately (the
        // host is already listening, so the chat connects fast and shows progress inline). The old
        // 1.4s pad just made the user wait longer on a page they don't need.
        if (ceremonyView != null) {
            advanceCeremonyToLink()
            binding.root.postDelayed({
                if (ceremonyView != null && !launchedChat) enterChat()
            }, 500)
        }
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
        val peer = peerProfileJson?.let { com.localconnect.speedtest.model.UserProfile.fromJson(it) }
        val view = com.localconnect.speedtest.chat.ProfileCard.build(
            this,
            peer,
            getString(R.string.host_invite_waiting),
        )
        inviteDialog = com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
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
        if (showStatus) binding.textConnStatus.text = getString(R.string.signal_peer_left_chat)
    }

    // ---------- M2：BLE 附近的人 ----------

    /** Discover (clean) mode: hide the diagnostics cards + manual-IP debug, auto-start scanning. */
    private fun applyCleanMode() {
        cleanMode = true
        binding.textClientTitle.text = getString(R.string.client_clean_title)
        binding.textClientSubtitle.visibility = View.VISIBLE
        binding.radioGroupTransport.visibility = View.GONE
        binding.debugConnectRow.visibility = View.GONE
        binding.cardSignal.visibility = View.GONE
        binding.cardTest.visibility = View.GONE
        binding.cardCapability.visibility = View.GONE
        binding.cardRecords.visibility = View.GONE
        // Privacy: no distance tooling pre-match. The proximity radar (dBm/meters) is diagnostics-only.
        binding.buttonProximity.visibility = View.GONE
        binding.proximityPanel.visibility = View.GONE
        // Direct-connect mode (came from the radar): skip discovery, go straight to this peer.
        if (targetAddr != null) {
            binding.cardStack.visibility = View.GONE
            binding.textConnStatus.text = getString(R.string.client_fetching_profile, targetName)
            binding.root.post { startDirectConnect() }
            return
        }

        // Discover = swipeable card stack instead of the debug list.
        binding.listNearby.visibility = View.GONE
        binding.cardStack.visibility = View.VISIBLE
        binding.cardStack.cardLayoutRes = R.layout.item_discover_card
        binding.cardStack.binder = { view, item ->
            val host = item as BleScanner.NearbyHost
            view.findViewById<android.widget.TextView>(R.id.textCardName).text = host.name
        }
        binding.cardStack.onLike = { item -> connectNearbyHost(item as BleScanner.NearbyHost) }
        binding.cardStack.onEmpty = {
            binding.textCardEmpty.visibility = View.VISIBLE
            binding.cardStack.visibility = View.GONE
        }
        binding.root.post { scanNearby() }
    }

    /**
     * On-demand connect to a specific peer picked on the radar. Sequence:
     *   1. send a host request carrying our stripped profile (so they can review who's asking);
     *   2. wait for them to accept + create the group;
     *   3. read the group credentials and join.
     * The peer's BLE address ROTATES whenever they restart advertising (normal Android privacy
     * behavior) — and a GATT connect to a dead address can hang ~30s. So every step scans for the
     * target's advertised name FIRST to resolve their freshest address, and every GATT op runs
     * under a token watchdog that force-closes and moves on instead of hanging.
     */
    private fun startDirectConnect() {
        if (missingPermissions().isNotEmpty()) {
            pendingDirectConnect = true
            permissionLauncher.launch(missingPermissions().toTypedArray())
            return
        }
        pendingDirectConnect = false
        val adapter = (getSystemService(Context.BLUETOOTH_SERVICE) as android.bluetooth.BluetoothManager).adapter
        directDevice = runCatching { adapter?.getRemoteDevice(targetAddr) }.getOrNull()
        if (directDevice == null) {
            binding.textConnStatus.text = getString(R.string.client_fetch_failed)
            return
        }
        bleScanner ?: BleScanner(this) { msg ->
            runOnUiThread { binding.textConnStatus.text = msg }
        }.also { bleScanner = it }
        directDeadline = System.currentTimeMillis() + DIRECT_TOTAL_BUDGET_MS
        directAvoidAddr = null
        directNonce = com.localconnect.speedtest.ble.PeerIdentity.newNonce()
        // Crossed-tap arbitration: if the target requests US while we're requesting THEM, decide
        // the host by name order instead of deadlocking with two clients waiting on each other.
        com.localconnect.speedtest.ble.HostRequestRouter.register(crossedRequestHandler)
        // Ceremony goes up right away — the code cells fill in once credentials arrive, and the
        // peer still has to accept our request on their side during the first steps.
        showCeremony(null)
        logDirectState("started")
        sendHostRequest()
    }

    private val crossedRequestHandler: (String, String?) -> Boolean = { _, requesterJson ->
        handleCrossedRequest(requesterJson)
    }

    /**
     * Both users tapped each other: two client flows, no host, guaranteed mutual timeout. Both
     * phones know both peerIds, so both compute the same rule — the lexicographically SMALLER
     * peerId becomes the host; the other keeps polling and joins as planned. peerIds are unique
     * random values, so the old identical-names deadlock cannot happen.
     */
    private fun handleCrossedRequest(requesterJson: String?): Boolean {
        if (targetAddr == null || launchedChat) return false
        if (requesterJson == null) return false
        val obj = runCatching { org.json.JSONObject(requesterJson) }.getOrNull() ?: return false
        val requesterPid = obj.optString("pid").takeIf { it.isNotBlank() }
        val requesterNonce = obj.optString("nonce").takeIf { it.isNotBlank() }
        val requesterName = runCatching {
            com.localconnect.speedtest.model.UserProfile.fromJson(requesterJson).name
        }.getOrNull()?.takeIf { it.isNotBlank() }
        // Only arbitrate when the requester IS our target — strict id equality when available.
        val isOurTarget = when {
            requesterPid != null && targetPeerId.isNotBlank() -> requesterPid == targetPeerId
            requesterName != null && targetName.isNotBlank() ->
                requesterName.contains(targetName) || targetName.contains(requesterName)
            else -> false
        }
        if (!isOurTarget) return false
        val myId = com.localconnect.speedtest.ble.PeerIdentity.id(this)
        val theirId = requesterPid ?: requesterName.orEmpty()
        if (myId < theirId) {
            runOnUiThread {
                directToken++   // cancel all pending polling/watchdogs
                hideCeremony()
                com.localconnect.speedtest.ble.HostRequestRouter.unregister(crossedRequestHandler)
                // Kill our presence advertising before hosting — a same-name advertisement with no
                // credentials would strand the peer's credential polling.
                com.localconnect.speedtest.PresenceService.stop(this)
                startActivity(
                    Intent(this, com.localconnect.speedtest.host.HostActivity::class.java)
                        .putExtra(com.localconnect.speedtest.host.HostActivity.EXTRA_CLEAN, true)
                        .putExtra(com.localconnect.speedtest.host.HostActivity.EXTRA_AUTO_HOST, true)
                        .putExtra(com.localconnect.speedtest.host.HostActivity.EXTRA_GRANT_NONCE, requesterNonce)
                )
                finish()
            }
        }
        // Either way the request is consumed: no consent page on top of an active connect flow.
        return true
    }

    /** Stripped self profile (no avatar/media/prompts) small enough for a single GATT write. */
    private fun miniProfileJson(): ByteArray {
        val obj = org.json.JSONObject(
            com.localconnect.speedtest.model.ProfileStore.load(this).toPreviewJson()
        )
        arrayOf("avatar", "media", "blocks", "prompts").forEach { obj.remove(it) }
        for (field in arrayOf("bio", "interests", "school", "work", "lookingFor", "faith")) {
            if (obj.toString().toByteArray(Charsets.UTF_8).size <= DIRECT_REQUEST_MAX_BYTES) break
            obj.remove(field)
        }
        // Identity + grant binding: pid identifies us exactly (names are display-only), nonce is
        // what the host's one-shot credential grant will be armed with. Added after trimming so
        // they always survive.
        obj.put("pid", com.localconnect.speedtest.ble.PeerIdentity.id(this))
        obj.put("nonce", directNonce)
        return obj.toString().toByteArray(Charsets.UTF_8)
    }

    private fun setCeremonyStatus(text: String) {
        ceremonyView?.findViewById<android.widget.TextView>(R.id.ceremonyStatus)?.text = text
    }

    private fun directFailed() {
        if (isFinishing || isDestroyed) return
        logDirectState("failed")
        directToken++
        com.localconnect.speedtest.ble.HostRequestRouter.unregister(crossedRequestHandler)
        hideCeremony()
        // Go back to the radar instead of sitting on a dead screen — staying here leaves THIS
        // phone undiscoverable too, which is how both sides end up as ghosts to each other.
        Toast.makeText(this, R.string.direct_failed_back, Toast.LENGTH_LONG).show()
        finish()
    }

    private fun cancelDirectConnect() {
        if (isFinishing || isDestroyed) return
        logDirectState("cancelled")
        directToken++
        com.localconnect.speedtest.ble.HostRequestRouter.unregister(crossedRequestHandler)
        hideCeremony()
        finish()
    }

    private fun logDirectState(state: String) {
        val elapsed = (DIRECT_TOTAL_BUDGET_MS - (directDeadline - System.currentTimeMillis()))
            .coerceAtLeast(0L)
        Log.i(DIRECT_TAG, "state=$state elapsedMs=$elapsed")
    }

    private fun directExpired(): Boolean {
        if (System.currentTimeMillis() <= directDeadline) return false
        directFailed()
        return true
    }

    private fun sendHostRequest() {
        if (directExpired()) return
        val device = directDevice ?: return directFailed()
        val token = ++directToken
        logDirectState("requesting_presence")
        setCeremonyStatus(getString(R.string.direct_status_requesting))
        signalHandler.postDelayed({
            if (token == directToken) {
                directToken++
                bleScanner?.closeGatt()
                // Request never landed (likely a dead rotated address) — find them again and retry.
                rescanDirectTarget(PeerIdentity.Role.PRESENCE) { sendHostRequest() }
            }
        }, DIRECT_OP_TIMEOUT_MS)
        bleScanner?.requestHost(device, miniProfileJson()) { ok ->
            runOnUiThread {
                if (token != directToken) return@runOnUiThread
                directToken++
                if (ok) {
                    logDirectState("request_delivered")
                    // Delivered. Start looking for their group right away — the scan-first poll is
                    // harmless while they're still reading the request (no HOST advertisement yet
                    // just re-arms the scan), and waiting here only added dead time when the peer
                    // accepted quickly.
                    setCeremonyStatus(getString(R.string.direct_status_request_sent))
                    signalHandler.postDelayed({ pollHostCredentials() }, DIRECT_POST_REQUEST_MS)
                } else {
                    rescanDirectTarget(PeerIdentity.Role.PRESENCE) { sendHostRequest() }
                }
            }
        }
    }

    private fun pollHostCredentials() {
        if (directExpired()) return
        logDirectState("searching_host")
        // Scan-first: when the peer accepts, they re-advertise as the host — usually under a NEW
        // address. Resolving by name each round means we never poll a dead address.
        rescanDirectTarget(PeerIdentity.Role.HOST) { fetchDirectCredentials() }
    }

    private fun fetchDirectCredentials() {
        if (directExpired()) return
        val device = directDevice ?: return directFailed()
        val token = ++directToken
        logDirectState("reading_credentials")
        setCeremonyStatus(getString(R.string.direct_status_reading))
        signalHandler.postDelayed({
            if (token == directToken) {
                directToken++
                bleScanner?.closeGatt()
                pollHostCredentials()
            }
        }, DIRECT_FETCH_TIMEOUT_MS)
        // Credentials-only: we already have their profile — skipping the chunked profile read cuts
        // each poll round from ~6s to ~2s. The nonce claims the host's one-shot grant.
        bleScanner?.fetchCredentialsOnly(device, directNonce) { info ->
            runOnUiThread {
                if (token != directToken) return@runOnUiThread
                directToken++
                if (info.ssid.isNullOrBlank() || info.pass.isNullOrBlank()) {
                    // No credentials here (still forming, or a presence server) — deprioritize this
                    // address so the next rescan prefers another same-name advertisement if any.
                    directAvoidAddr = device.address
                    setCeremonyStatus(getString(R.string.direct_status_waiting))
                    signalHandler.postDelayed({ pollHostCredentials() }, DIRECT_RETRY_MS)
                    return@runOnUiThread
                }
                sessionPorts = info.ports
                updateCeremonyCode(info.pairingCode)
                logDirectState("credentials_ready")
                joinWithCredentials(info.ssid!!, info.pass!!, info.ip ?: WifiDirectTransport.GROUP_OWNER_IP)
            }
        }
    }

    /** Short scan for the target's advertised name; falls back to the last known address. */
    private fun rescanDirectTarget(preferredRole: PeerIdentity.Role, onResolved: () -> Unit) {
        if (directExpired()) return
        val s = bleScanner ?: return directFailed()
        setCeremonyStatus(getString(R.string.direct_status_searching))
        var resolved = false
        var avoidedSeen: android.bluetooth.BluetoothDevice? = null
        s.scanLive { host ->
            if (resolved) return@scanLive
            // Strict identity: match the stable peerId when both sides advertise one; the fuzzy
            // name match only remains for legacy peers (blank id) and never on blank names.
            val adv = host.name
            val matches = if (targetPeerId.isNotBlank() && host.peerId.isNotBlank()) {
                host.peerId == targetPeerId
            } else {
                adv.isNotBlank() && targetName.isNotBlank() &&
                    (adv.contains(targetName) || targetName.contains(adv))
            }
            if (matches) {
                // Select the GATT surface needed by this step. UNKNOWN keeps compatibility with
                // v1 peers, while v2 no longer wastes a 15-second credentials read on Presence.
                if (host.role != PeerIdentity.Role.UNKNOWN && host.role != preferredRole) {
                    return@scanLive
                }
                if (host.device.address == directAvoidAddr) {
                    // Known credential-less server — remember it but keep looking for the host.
                    avoidedSeen = host.device
                    return@scanLive
                }
                resolved = true
                runOnUiThread {
                    s.stopScan()
                    directDevice = host.device
                    onResolved()
                }
            }
        }
        // One continuous scan per attempt. Android throttles apps starting >5 scans per 30 s and
        // silently returns nothing afterwards — a slow host (older SoC forming the Wi-Fi group)
        // used to push this loop straight into that window, which is why the newer phone stalled
        // as client. Keep the scan alive and only re-check what it has seen so far.
        val token = directToken
        lateinit var recheck: Runnable
        recheck = Runnable {
            if (resolved || token != directToken) return@Runnable
            if (directExpired()) {
                resolved = true
                s.stopScan()
                return@Runnable
            }
            val onlyAvoided = avoidedSeen
            if (onlyAvoided != null) {
                // The avoided address is the only one matching — the GATT behind it may have
                // switched from presence to host by now, so give it another chance.
                resolved = true
                s.stopScan()
                directAvoidAddr = null
                directDevice = onlyAvoided
                onResolved()
            } else {
                // Not advertising at this moment (reviewing our request / switching to host
                // mode). The live scan keeps listening; check again shortly.
                signalHandler.postDelayed(recheck, DIRECT_RESCAN_IDLE_MS)
            }
        }
        signalHandler.postDelayed(recheck, DIRECT_RESCAN_MS)
    }

    // ---------- 靠近雷达（BLE RSSI 实时接近度） ----------

    private var proximityActive = false
    private val proximityRssi = mutableMapOf<String, Double>()
    private val proximityName = mutableMapOf<String, String>()
    private var lastProximityListRenderMs = 0L

    private fun toggleProximity() {
        if (proximityActive) {
            stopProximity()
            return
        }
        val missing = missingPermissions()
        if (missing.isNotEmpty()) {
            binding.textConnStatus.text = getString(R.string.client_wait_permissions)
            permissionLauncher.launch(missing.toTypedArray())
            return
        }
        val scanner = bleScanner ?: BleScanner(this) { msg ->
            runOnUiThread { binding.textConnStatus.text = msg }
        }.also { bleScanner = it }
        proximityRssi.clear()
        proximityName.clear()
        if (!scanner.scanLive { host -> runOnUiThread { onProximityResult(host) } }) return
        proximityActive = true
        binding.buttonProximity.text = getString(R.string.client_proximity_stop)
        binding.proximityPanel.visibility = View.VISIBLE
        binding.proximityValue.text = getString(R.string.client_proximity_none)
        binding.proximityBar.progress = 0
    }

    private fun stopProximity() {
        if (!proximityActive) return
        proximityActive = false
        bleScanner?.stopScan()
        binding.buttonProximity.text = getString(R.string.client_proximity_start)
        binding.proximityPanel.visibility = View.GONE
    }

    private fun onProximityResult(host: BleScanner.NearbyHost) {
        if (!proximityActive) return
        val key = nearbyKey(host)
        if (host.name.isBlank() && nearbyHosts[key] == null) return
        // EMA smoothing: responsive but not jumpy as you move the phone.
        val prev = proximityRssi[key]
        proximityRssi[key] = if (prev == null) host.rssi.toDouble()
        else prev * (1 - PROXIMITY_ALPHA) + host.rssi * PROXIMITY_ALPHA
        if (host.name.isNotBlank()) proximityName[key] = host.name
        mergeNearbyHost(host)
        renderProximity()
        // Keep the tap-to-connect list fresh, but not on every packet (would churn the views).
        val now = System.currentTimeMillis()
        if (now - lastProximityListRenderMs > 1200) {
            lastProximityListRenderMs = now
            renderNearbyHosts()
        }
    }

    private fun renderProximity() {
        val best = proximityRssi.maxByOrNull { it.value } ?: return
        val rssi = best.value.roundToInt()
        val name = proximityName[best.key] ?: getString(R.string.profile_unknown_user)
        val pct = ((rssi + 95).toDouble() / 65.0 * 100).roundToInt().coerceIn(0, 100)
        binding.proximityBar.progress = pct
        binding.proximityBar.progressTintList = android.content.res.ColorStateList.valueOf(rssiColor(rssi))
        binding.proximityValue.text =
            getString(R.string.client_proximity_value, name, rssi, formatMeters(estimateMeters(rssi)))
    }

    /** Very rough log-distance path-loss estimate — good enough for "are we getting closer". */
    private fun estimateMeters(rssi: Int): Double {
        val txAt1m = -59.0
        val pathLossExp = 2.5
        return Math.pow(10.0, (txAt1m - rssi) / (10.0 * pathLossExp))
    }

    private fun formatMeters(m: Double): String = when {
        m < 1.0 -> "<1 m"
        m < 10.0 -> "%.0f m".format(m)
        else -> ">10 m"
    }

    private fun scanNearby() {
        if (testing) return
        stopProximity()
        val missing = missingPermissions()
        if (missing.isNotEmpty()) {
            binding.textConnStatus.text = getString(R.string.client_wait_permissions)
            permissionLauncher.launch(missing.toTypedArray())
            return
        }
        val scanner = bleScanner ?: BleScanner(this) { msg ->
            runOnUiThread { binding.textConnStatus.text = msg }
        }.also { bleScanner = it }
        nearbyHosts.clear()
        binding.listNearby.removeAllViews()
        if (cleanMode) {
            binding.textCardEmpty.visibility = View.GONE
            binding.cardStack.visibility = View.VISIBLE
        }
        binding.buttonScanNearby.isEnabled = false
        scanner.scan(
            durationMs = 8000,
            onFound = { host -> runOnUiThread { addNearbyHost(host) } },
            onDone = {
                runOnUiThread {
                    binding.buttonScanNearby.isEnabled = true
                    if (nearbyHosts.isEmpty()) {
                        binding.textConnStatus.text = getString(R.string.client_scan_none)
                        if (cleanMode) {
                            binding.cardStack.visibility = View.GONE
                            binding.textCardEmpty.visibility = View.VISIBLE
                        }
                    } else {
                        binding.textConnStatus.text = resources.getQuantityString(
                            R.plurals.client_scan_found,
                            nearbyHosts.size,
                            nearbyHosts.size,
                        )
                        if (cleanMode) binding.cardStack.submit(nearbyHosts.values.toList())
                    }
                }
            },
        )
    }

    private fun addNearbyHost(host: BleScanner.NearbyHost) {
        val key = nearbyKey(host)
        // A result without its scan response has no stable id/role. It may refresh an existing
        // address, but must never create a second "unknown" row beside the same phone.
        if (host.name.isBlank() && nearbyHosts[key] == null) {
            val existingKey = nearbyHosts.entries.firstOrNull {
                it.value.device.address == host.device.address
            }?.key ?: return
            nearbyHosts[existingKey] = nearbyHosts.getValue(existingKey).copy(rssi = host.rssi)
        } else {
            mergeNearbyHost(host)
        }
        // In clean mode the card stack is populated once the scan completes (onDone); the debug
        // list updates live.
        if (!cleanMode) renderNearbyHosts()
    }

    private fun nearbyKey(host: BleScanner.NearbyHost): String =
        host.peerId.ifBlank { host.device.address }

    /** One row per stable peer; when both GATT surfaces exist, credentials-capable Host wins. */
    private fun mergeNearbyHost(host: BleScanner.NearbyHost): BleScanner.NearbyHost {
        val key = nearbyKey(host)
        val current = nearbyHosts[key]
        val named = if (host.name.isBlank() && current != null) host.copy(name = current.name) else host
        val selected = when {
            current == null -> named
            named.role == PeerIdentity.Role.HOST && current.role != PeerIdentity.Role.HOST -> named
            current.role == PeerIdentity.Role.HOST && named.role != PeerIdentity.Role.HOST ->
                current.copy(rssi = maxOf(current.rssi, named.rssi))
            named.rssi >= current.rssi -> named
            else -> current
        }
        nearbyHosts[key] = selected
        return selected
    }

    private fun renderNearbyHosts() {
        binding.listNearby.removeAllViews()
        nearbyHosts.values.sortedByDescending { it.rssi }.forEach { host ->
            val btn = com.google.android.material.button.MaterialButton(
                this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle,
            )
            // Privacy: clean flow shows names only; dBm stays in the diagnostics console.
            btn.text = if (cleanMode) host.name else "${signalGlyph(host.rssi)} ${host.name}   ${host.rssi} dBm"
            btn.setOnClickListener { connectNearbyHost(host) }
            binding.listNearby.addView(btn)
        }
    }

    private fun signalGlyph(rssi: Int): String = when {
        rssi >= -55 -> "▰▰▰▰"
        rssi >= -67 -> "▰▰▰▱"
        rssi >= -78 -> "▰▰▱▱"
        else -> "▰▱▱▱"
    }

    private fun connectNearbyHost(host: BleScanner.NearbyHost) {
        stopProximity()
        val token = ++profileFetchToken
        binding.textConnStatus.text = getString(R.string.client_fetching_profile, host.name)
        binding.buttonScanNearby.isEnabled = false
        bleScanner?.stopScan()
        signalHandler.postDelayed({
            if (profileFetchToken == token) {
                profileFetchToken++
                bleScanner?.closeGatt()
                binding.buttonScanNearby.isEnabled = true
                binding.textConnStatus.text = getString(R.string.client_fetch_failed)
            }
        }, PROFILE_FETCH_TIMEOUT_MS)
        bleScanner?.fetchHost(host.device) { info ->
            runOnUiThread {
                if (profileFetchToken != token) return@runOnUiThread
                profileFetchToken++
                binding.buttonScanNearby.isEnabled = true
                val profile = info.profileJson
                    ?.let { com.localconnect.speedtest.model.UserProfile.fromJson(it) }
                if (info.ssid == null || info.pass == null || profile?.isComplete() != true) {
                    binding.textConnStatus.text = getString(R.string.client_fetch_failed)
                    return@runOnUiThread
                }
                showProfilePreview(host, info, profile)
            }
        }
    }

    private var pendingHostInfo: BleScanner.HostInfo? = null

    private val peerDetailLauncher =
        registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { result ->
            val info = pendingHostInfo
            pendingHostInfo = null
            binding.buttonScanNearby.isEnabled = true
            if (result.resultCode == RESULT_OK && info != null) {
                sessionPorts = info.ports
                showCeremony(info.pairingCode)
                joinWithCredentials(info.ssid!!, info.pass!!, info.ip ?: WifiDirectTransport.GROUP_OWNER_IP)
            } else {
                binding.textConnStatus.text = getString(R.string.client_cancelled)
            }
        }

    // ---------- connecting ceremony overlay ----------

    private var ceremonyView: View? = null
    private enum class StepState { DONE, ACTIVE, PENDING }

    private fun showCeremony(pairingCode: String?) {
        if (ceremonyView != null) return
        val root = findViewById<android.view.ViewGroup>(android.R.id.content)
        val v = layoutInflater.inflate(R.layout.layout_connecting, root, false)
        ceremonyView = v
        root.addView(v)
        v.findViewById<View>(R.id.ceremonyCancel).setOnClickListener { cancelDirectConnect() }

        fillCodeCells(v.findViewById(R.id.codeCells), pairingCode)
        setStep(v.findViewById(R.id.stepFound), R.string.connecting_step_found, R.string.connecting_step_found_sub, StepState.DONE)
        setStep(v.findViewById(R.id.stepSecure), R.string.connecting_step_secure, R.string.connecting_step_secure_sub, StepState.ACTIVE)
        setStep(v.findViewById(R.id.stepLink), R.string.connecting_step_link, R.string.connecting_step_link_sub, StepState.PENDING)

        // Safety: never leave a live-looking full-screen overlay after every underlying operation
        // has timed out. Return to radar so Presence advertising is restored and retry is possible.
        v.postDelayed(
            { if (ceremonyView === v && !launchedChat) directFailed() },
            CONNECTING_OVERLAY_TIMEOUT_MS,
        )
    }

    private fun fillCodeCells(cells: android.widget.LinearLayout, pairingCode: String?) {
        cells.removeAllViews()
        val code = (pairingCode ?: "------").padEnd(6, '-').take(6)
        val d = resources.displayMetrics.density
        for (c in code) {
            val cell = android.widget.TextView(this).apply {
                text = c.toString()
                gravity = android.view.Gravity.CENTER
                textSize = 26f
                setTypeface(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD)
                setTextColor(getColor(R.color.white_2))
                setBackgroundResource(R.drawable.bg_code_cell)
            }
            val lp = android.widget.LinearLayout.LayoutParams((44 * d).toInt(), (58 * d).toInt())
            lp.marginEnd = (6 * d).toInt()
            cells.addView(cell, lp)
        }
    }

    /** The direct flow shows the ceremony before credentials exist — fill the code in when known. */
    private fun updateCeremonyCode(pairingCode: String?) {
        val v = ceremonyView ?: return
        if (pairingCode.isNullOrBlank()) return
        fillCodeCells(v.findViewById(R.id.codeCells), pairingCode)
    }

    private fun setStep(row: View, titleRes: Int, subRes: Int, state: StepState) {
        row.findViewById<android.widget.TextView>(R.id.stepTitle).setText(titleRes)
        row.findViewById<android.widget.TextView>(R.id.stepSub).setText(subRes)
        val colorRes = when (state) {
            StepState.DONE -> R.color.status_success
            StepState.ACTIVE -> R.color.violet_2
            StepState.PENDING -> R.color.grey_3
        }
        row.findViewById<View>(R.id.stepDot).backgroundTintList =
            android.content.res.ColorStateList.valueOf(getColor(colorRes))
    }

    private fun advanceCeremonyToLink() {
        val v = ceremonyView ?: return
        setStep(v.findViewById(R.id.stepSecure), R.string.connecting_step_secure, R.string.connecting_step_secure_sub, StepState.DONE)
        setStep(v.findViewById(R.id.stepLink), R.string.connecting_step_link, R.string.connecting_step_link_sub, StepState.ACTIVE)
    }

    private fun hideCeremony() {
        ceremonyView?.let { (it.parent as? android.view.ViewGroup)?.removeView(it) }
        ceremonyView = null
    }

    private fun showProfilePreview(
        host: BleScanner.NearbyHost,
        info: BleScanner.HostInfo,
        profile: com.localconnect.speedtest.model.UserProfile,
    ) {
        // Privacy: pre-match, never show RSSI/dBm in the clean flow. Diagnostics still may.
        val meta = listOfNotNull(
            if (!cleanMode) getString(R.string.client_signal_meta, host.rssi) else null,
            info.pairingCode?.let { getString(R.string.client_pairing_code, it) },
        ).joinToString(" · ")
        pendingHostInfo = info
        peerDetailLauncher.launch(
            android.content.Intent(this, PeerDetailActivity::class.java)
                .putExtra(PeerDetailActivity.EXTRA_PROFILE_JSON, info.profileJson)
                .putExtra(PeerDetailActivity.EXTRA_META, meta),
        )
    }

    private fun joinWithCredentials(ssid: String, pass: String, hostIp: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            binding.textConnStatus.text = getString(R.string.client_android_q_required)
            return
        }
        // Role is now fixed (we are the client): stop advertising presence for the session so we
        // don't keep attracting connection requests mid-join/chat. The radar restores it on return.
        com.localconnect.speedtest.PresenceService.stop(this)
        wifiDirect?.stop()
        wifiDirect = null
        val joiner = groupJoiner ?: GroupJoiner(this).also { groupJoiner = it }
        setCeremonyStatus(getString(R.string.direct_status_joining_wifi))
        joiner.join(
            ssid = ssid,
            passphrase = pass,
            hostIp = hostIp,
            speedPort = sessionPorts.speedPort,
            onLog = { msg -> runOnUiThread { binding.textConnStatus.text = msg } },
            onReady = { ip -> runOnUiThread { onHostReady(ip) } },
            onState = { state ->
                runOnUiThread {
                    when (state) {
                        GroupJoiner.JoinState.WAITING_FOR_SYSTEM -> {
                            logDirectState("waiting_for_system_join")
                            setCeremonyStatus(getString(R.string.direct_status_joining_wifi))
                        }
                        GroupJoiner.JoinState.VERIFYING_ROUTE -> {
                            logDirectState("verifying_route")
                            setCeremonyStatus(getString(R.string.direct_status_verifying_route))
                        }
                        GroupJoiner.JoinState.UNAVAILABLE,
                        GroupJoiner.JoinState.LOST,
                        -> {
                            logDirectState(
                                if (state == GroupJoiner.JoinState.LOST) "network_lost" else "join_unavailable",
                            )
                            setCeremonyStatus(getString(R.string.direct_status_join_failed))
                            binding.root.postDelayed({ if (!launchedChat) directFailed() }, 700)
                        }
                    }
                }
            },
        )
    }

    private fun enterChat() {
        val ip = binding.editIp.text.toString().trim()
        if (ip.isEmpty() || ip.startsWith("Nearby")) {
            Toast.makeText(this, R.string.client_enter_chat_need_host, Toast.LENGTH_SHORT).show()
            return
        }
        hideCeremony()
        com.localconnect.speedtest.ble.HostRequestRouter.unregister(crossedRequestHandler)
        launchedChat = true
        signalChannel?.sendEnterChat()
        inviteShown = false
        startActivity(
            Intent(this, ChatActivity::class.java)
                .putExtra(ChatActivity.EXTRA_MODE, "client")
                .putExtra(ChatActivity.EXTRA_HOST_IP, ip)
                .putExtra(ChatActivity.EXTRA_CHAT_PORT, sessionPorts.chatPort)
                .putExtra(ChatActivity.EXTRA_AUDIO_PORT, sessionPorts.audioPort)
                .putExtra(ChatActivity.EXTRA_VIDEO_PORT, sessionPorts.videoPort)
        )
    }

    private fun requestPermissionsIfNeeded() {
        val missing = missingPermissions()
        if (missing.isNotEmpty()) permissionLauncher.launch(missing.toTypedArray())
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
        return wanted.filter {
            checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
        }
    }

    private fun renderSignal(sig: WifiSignalMonitor.Signal?) {
        if (sig == null) {
            binding.textRssi.text = getString(R.string.placeholder_value)
            binding.textRssi.setTextColor(Color.parseColor("#94A3B8"))
            binding.textLevel.text = getString(R.string.client_not_connected)
            binding.textLink.text = getString(R.string.placeholder_value)
            binding.textFreq.text = getString(R.string.placeholder_value)
            return
        }
        binding.textRssi.text = getString(R.string.client_signal_dbm, sig.rssiDbm)
        binding.textRssi.setTextColor(rssiColor(sig.rssiDbm))
        val filled = if (sig.maxLevel <= 0) 0
        else ((sig.level.toDouble() / sig.maxLevel) * 4).roundToInt().coerceIn(0, 4) + 1
        binding.textLevel.text = getString(
            R.string.client_signal_bars,
            "#".repeat(filled),
            "-".repeat(5 - filled),
        )
        binding.textLink.text = getString(R.string.client_signal_mbps, sig.linkSpeedMbps)
        binding.textFreq.text = when {
            sig.freqMhz in 2400..2500 -> "2.4 GHz"
            sig.freqMhz in 4900..5925 -> "5 GHz"
            sig.freqMhz > 5925 -> "6 GHz"
            else -> "${sig.freqMhz} MHz"
        }
    }

    private fun rssiColor(rssi: Int): Int = Color.parseColor(
        when {
            rssi >= -55 -> "#22C55E"
            rssi >= -67 -> "#84CC16"
            rssi >= -75 -> "#EAB308"
            rssi >= -82 -> "#F97316"
            else -> "#EF4444"
        }
    )

    private fun discover() {
        if (testing) return
        val missing = missingPermissions()
        if (missing.isNotEmpty()) {
            binding.textConnStatus.text =
                getString(R.string.client_wait_permissions_discover)
            permissionLauncher.launch(missing.toTypedArray())
            return
        }
        binding.buttonDiscover.isEnabled = false
        when (selectedMode()) {
            TransportMode.WIFI_DIRECT -> discoverWifiDirect()
            TransportMode.GOOGLE_NEARBY -> discoverNearby()
        }
    }

    private fun discoverWifiDirect() {
        binding.textConnStatus.text = getString(R.string.client_search_wifi_direct)
        wifiDirect?.stop()
        portsJob?.cancel()
        discoverFallbackJob?.cancel()
        sessionPorts = SessionPorts()
        wifiDirect = WifiDirectTransport(
            context = this,
            onLog = { msg -> runOnUiThread { binding.textConnStatus.text = msg } },
            onGroupOwnerIp = { ip ->
                portsJob = lifecycleScope.launch {
                    runOnUiThread {
                        binding.textConnStatus.text = getString(R.string.client_wifi_detecting_ports)
                    }
                    val endpoint = NetUtils.discoverHostEndpoint(this@ClientActivity, timeoutMs = 1800)
                        ?: NetUtils.discoverHostEndpoint(this@ClientActivity, timeoutMs = 2600)
                    val readyIp = endpoint?.ip ?: ip
                    sessionPorts = endpoint?.ports ?: SessionPorts()
                    runOnUiThread {
                        onHostReady(readyIp)
                        binding.textConnStatus.text = if (endpoint == null) {
                            getString(R.string.client_wifi_ports_failed, readyIp)
                        } else {
                            getString(R.string.client_wifi_ready, readyIp)
                        }
                        binding.buttonDiscover.isEnabled = true
                    }
                }
            },
        ).also { it.discoverAndConnect() }
        // Fallback re-enable in case the Wi-Fi Direct connect itself never reaches
        // onGroupOwnerIp (e.g. no peer found). Long enough to not race the up-to-4.4s
        // port negotiation above, and skipped entirely while that negotiation is running —
        // otherwise this used to fire mid-negotiation and let the user trigger a second,
        // overlapping discoverWifiDirect() that could clobber sessionPorts with stale data.
        discoverFallbackJob = lifecycleScope.launch {
            delay(6000)
            if (portsJob?.isActive != true) {
                binding.buttonDiscover.isEnabled = true
            }
        }
    }

    private fun discoverNearby() {
        binding.textConnStatus.text = getString(R.string.client_search_nearby)
        NearbyTransport.discoverAndConnect(
            context = this,
            name = localEndpointName(),
            log = { msg -> runOnUiThread { binding.textConnStatus.text = msg } },
            onConnected = { host ->
                runOnUiThread {
                    binding.editIp.setText(getString(R.string.client_nearby_endpoint, host))
                    binding.textConnStatus.text = getString(R.string.client_nearby_requested, host)
                    binding.buttonDiscover.isEnabled = true
                }
            },
        )
        lifecycleScope.launch {
            delay(8000)
            binding.buttonDiscover.isEnabled = true
            if (!NearbyTransport.isConnected()) {
                binding.textConnStatus.text = getString(R.string.client_no_nearby)
            }
        }
    }

    private fun launchTest(block: suspend (String) -> Unit) {
        if (testing) return
        val endpoint = if (selectedMode() == TransportMode.GOOGLE_NEARBY) {
            if (!NearbyTransport.isConnected()) {
                Toast.makeText(this, R.string.client_discover_nearby_first, Toast.LENGTH_SHORT).show()
                return
            }
            "nearby"
        } else {
            val ip = binding.editIp.text.toString().trim()
            if (ip.isEmpty()) {
                Toast.makeText(this, R.string.client_discover_wifi_first, Toast.LENGTH_SHORT).show()
                return
            }
            ip
        }
        setTesting(true)
        lifecycleScope.launch {
            try {
                block(endpoint)
            } catch (e: Exception) {
                binding.textConnStatus.text =
                    getString(R.string.client_test_failed, e.message ?: e.javaClass.simpleName)
            } finally {
                setTesting(false)
            }
        }
    }

    private fun setTesting(t: Boolean) {
        testing = t
        listOf(
            binding.buttonPing, binding.buttonDownload,
            binding.buttonUpload, binding.buttonFull, binding.buttonDiscover,
        ).forEach { it.isEnabled = !t }
    }

    private suspend fun doPing(endpoint: String) {
        binding.textConnStatus.text = getString(R.string.client_running_latency)
        val stats = if (selectedMode() == TransportMode.GOOGLE_NEARBY) {
            NearbyTransport.ping()
        } else {
            SpeedTestClient(endpoint, sessionPorts.speedPort).ping()
        }
        lastPing = stats
        binding.textPingResult.text =
            getString(
                R.string.client_latency_result,
                fmt1(stats.avgMs),
                fmt1(stats.minMs),
                fmt1(stats.maxMs),
                fmt1(stats.jitterMs),
            )
        binding.textConnStatus.text = getString(R.string.client_latency_complete)
    }

    private suspend fun doThroughput(endpoint: String, isDownload: Boolean) {
        val duration = selectedDuration()
        val direction = if (isDownload) getString(R.string.client_download) else getString(R.string.client_upload)
        val ticks = mutableListOf<Double>()
        val rssiStart = currentSignal?.rssiDbm

        binding.chart.reset(duration * 5)
        binding.textConnStatus.text = getString(R.string.client_test_running, direction, duration)
        binding.textStats.text = ""

        val onTick = { mbps: Double, _: Long, elapsed: Double ->
            ticks.add(mbps)
            runOnUiThread {
                binding.chart.addSample(mbps.toFloat())
                binding.textStats.text =
                    getString(R.string.client_stats_running, direction, fmt1(elapsed), duration, fmt1(mbps))
            }
        }

        val avg = if (selectedMode() == TransportMode.GOOGLE_NEARBY) {
            if (isDownload) NearbyTransport.download(duration, onTick)
            else NearbyTransport.upload(duration, onTick)
        } else {
            val client = SpeedTestClient(endpoint, sessionPorts.speedPort)
            if (isDownload) client.download(duration, onTick)
            else client.upload(duration, onTick)
        }

        val p10 = percentile(ticks, 10.0)
        val maxV = ticks.maxOrNull() ?: avg
        val sig = currentSignal
        val record = TestRecord(
            time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date()),
            direction = "${selectedModeLabel()} $direction",
            durationS = duration,
            avgMbps = avg,
            p10Mbps = p10,
            maxMbps = maxV,
            rttAvgMs = lastPing?.avgMs,
            rssiStartDbm = rssiStart,
            rssiEndDbm = sig?.rssiDbm,
            linkSpeedMbps = sig?.linkSpeedMbps,
            freqMhz = sig?.freqMhz,
            note = binding.editNote.text.toString().trim(),
        )
        records.add(0, record)
        DiagnosticsRecordStore.replace(this, records)
        renderRecords()

        binding.textStats.text =
            getString(R.string.client_test_complete_stats, direction, fmt1(avg), fmt1(p10), fmt1(maxV))
        binding.textConnStatus.text = getString(R.string.client_test_complete, direction)
        if (isDownload) renderAssessment(avg, p10)
    }

    private fun selectedDuration(): Int = when (binding.radioGroupDuration.checkedRadioButtonId) {
        binding.radio5.id -> 5
        binding.radio20.id -> 20
        else -> 10
    }

    private fun renderAssessment(avg: Double, p10: Double) {
        val items = CapabilityAssessor.assess(this, avg, p10, lastPing?.avgMs)
        binding.textAssessment.text = items.joinToString("\n") {
            (if (it.ok) "OK " else "NO ") + it.name + "\n      " + it.note
        }
    }

    private fun renderRecords() {
        binding.textRecords.text =
            if (records.isEmpty()) getString(R.string.client_no_records)
            else records.joinToString("\n") { it.summaryLine(this) }
        binding.buttonExport.isEnabled = records.isNotEmpty()
    }

    private fun exportCsv() {
        if (records.isEmpty()) return
        val csv = TestRecord.CSV_HEADER + "\n" +
            records.reversed().joinToString("\n") { it.csvRow() }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "LocalConnect V3 speed records")
            putExtra(Intent.EXTRA_TEXT, csv)
        }
        startActivity(Intent.createChooser(intent, getString(R.string.export_csv_title)))
    }

    private fun selectedMode(): TransportMode =
        if (binding.radioGoogleNearby.isChecked) TransportMode.GOOGLE_NEARBY else TransportMode.WIFI_DIRECT

    private fun selectedModeLabel(): String =
        if (selectedMode() == TransportMode.GOOGLE_NEARBY) "Google Nearby" else "Wi-Fi Direct"

    private fun localEndpointName(): String =
        "${Build.MODEL ?: "Android"}-${Build.MANUFACTURER ?: "Device"}"

    private fun percentile(values: List<Double>, p: Double): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.sorted()
        val idx = ((p / 100.0) * (sorted.size - 1)).roundToInt().coerceIn(0, sorted.size - 1)
        return sorted[idx]
    }

    private fun fmt1(v: Double) = String.format(Locale.US, "%.1f", v)

    companion object {
        /** true = clean "discover nearby" UI; false (default) = full diagnostics console. */
        const val EXTRA_CLEAN = "clean"

        /** Radar → direct connect: BLE address + display name of the peer to join. */
        const val EXTRA_TARGET_ADDR = "targetAddr"
        const val EXTRA_TARGET_NAME = "targetName"

        /** Stable peerId of the target — all matching uses this; the name is display-only. */
        const val EXTRA_TARGET_ID = "targetId"

        /** Transport preselected by the unified debug-only diagnostics console. */
        const val EXTRA_DIAGNOSTICS_TRANSPORT = "diagnosticsTransport"
    }
}

private const val PROFILE_FETCH_TIMEOUT_MS = 25_000L
private const val PROXIMITY_ALPHA = 0.35

/** Direct-connect polling: total budget covers the peer reading + accepting the request. */
private const val DIRECT_TOTAL_BUDGET_MS = 45_000L
private const val DIRECT_RETRY_MS = 800L
private const val DIRECT_RESCAN_MS = 3_000L
private const val DIRECT_RESCAN_IDLE_MS = 400L
private const val DIRECT_POST_REQUEST_MS = 400L
private const val DIRECT_OP_TIMEOUT_MS = 8_000L
private const val DIRECT_FETCH_TIMEOUT_MS = 10_000L
private const val DIRECT_REQUEST_MAX_BYTES = 440
private const val CONNECTING_OVERLAY_TIMEOUT_MS = 75_000L
private const val DIRECT_TAG = "LocalConnect.Direct"
