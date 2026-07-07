package com.localconnect.speedtest.client

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.localconnect.speedtest.R
import com.localconnect.speedtest.databinding.ActivityClientBinding
import com.localconnect.speedtest.i18n.LocalizedActivity
import com.localconnect.speedtest.model.TestRecord
import com.localconnect.speedtest.ble.BleScanner
import com.localconnect.speedtest.chat.ChatActivity
import com.localconnect.speedtest.chat.SignalChannel
import com.localconnect.speedtest.nearby.NearbyTransport
import com.localconnect.speedtest.transport.TransportMode
import com.localconnect.speedtest.wifidirect.GroupJoiner
import com.localconnect.speedtest.wifidirect.WifiDirectTransport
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
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityClientBinding.inflate(layoutInflater)
        setContentView(binding.root)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        monitor = WifiSignalMonitor(this)
        requestPermissionsIfNeeded()

        binding.buttonDiscover.setOnClickListener { discover() }
        binding.buttonScanNearby.setOnClickListener { scanNearby() }
        binding.buttonJoinFallback.setOnClickListener { joinFallback() }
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
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        signalHandler.post(signalPoll)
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

    override fun onDestroy() {
        wifiDirect?.stop()
        groupJoiner?.release()
        bleScanner?.release()
        signalChannel?.stop()
        NearbyTransport.stop()
        super.onDestroy()
    }

    /** 加入主机成功后：填 IP、启动信令通道（用于进聊天互相通知）。 */
    private fun onHostReady(ip: String) {
        binding.editIp.setText(ip)
        if (ip.isBlank() || ip.startsWith("Nearby")) return
        signalChannel?.stop()
        signalChannel = SignalChannel(
            context = this,
            isHost = false,
            hostIp = ip,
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

    private fun scanNearby() {
        if (testing) return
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
        binding.buttonScanNearby.isEnabled = false
        scanner.scan(
            durationMs = 8000,
            onFound = { host -> runOnUiThread { addNearbyHost(host) } },
            onDone = {
                runOnUiThread {
                    binding.buttonScanNearby.isEnabled = true
                    if (nearbyHosts.isEmpty()) {
                        binding.textConnStatus.text =
                            getString(R.string.client_scan_none)
                    } else {
                        binding.textConnStatus.text = getString(R.string.client_scan_found, nearbyHosts.size)
                    }
                }
            },
        )
    }

    private fun addNearbyHost(host: BleScanner.NearbyHost) {
        val key = host.device.address ?: return
        nearbyHosts[key] = host
        renderNearbyHosts()
    }

    private fun renderNearbyHosts() {
        binding.listNearby.removeAllViews()
        nearbyHosts.values.sortedByDescending { it.rssi }.forEach { host ->
            val btn = com.google.android.material.button.MaterialButton(
                this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle,
            )
            btn.text = "${signalGlyph(host.rssi)} ${host.name}   ${host.rssi} dBm"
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
        binding.textConnStatus.text = getString(R.string.client_fetching_profile, host.name)
        bleScanner?.stopScan()
        bleScanner?.fetchHost(host.device) { info ->
            runOnUiThread {
                if (info.ssid == null || info.pass == null) {
                    binding.textConnStatus.text = getString(R.string.client_fetch_failed)
                    return@runOnUiThread
                }
                showProfilePreview(host, info)
            }
        }
    }

    /** 加入前弹出对方资料卡；确认后再用已取回的凭据入群。 */
    private fun showProfilePreview(host: BleScanner.NearbyHost, info: BleScanner.HostInfo) {
        val profile = info.profileJson
            ?.let { com.localconnect.speedtest.model.UserProfile.fromJson(it) }
            ?: com.localconnect.speedtest.model.UserProfile(name = host.name)
        val view = com.localconnect.speedtest.chat.ProfileCard.build(
            this,
            profile,
            listOfNotNull(
                getString(R.string.client_signal_meta, host.rssi),
                info.pairingCode?.let { getString(R.string.client_pairing_code, it) },
            ).joinToString(" · "),
        )
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setView(view)
            .setPositiveButton(R.string.client_join_and_chat) { _, _ ->
                joinWithCredentials(info.ssid!!, info.pass!!, info.ip ?: WifiDirectTransport.GROUP_OWNER_IP)
            }
            .setNegativeButton(R.string.cancel) { _, _ ->
                binding.textConnStatus.text = getString(R.string.client_cancelled)
            }
            .show()
    }

    private fun joinWithCredentials(ssid: String, pass: String, hostIp: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            binding.textConnStatus.text = getString(R.string.client_android_q_required)
            return
        }
        wifiDirect?.stop()
        wifiDirect = null
        val joiner = groupJoiner ?: GroupJoiner(this).also { groupJoiner = it }
        joiner.join(
            ssid = ssid,
            passphrase = pass,
            hostIp = hostIp,
            onLog = { msg -> runOnUiThread { binding.textConnStatus.text = msg } },
            onReady = { ip -> runOnUiThread { onHostReady(ip) } },
        )
    }

    private fun enterChat() {
        val ip = binding.editIp.text.toString().trim()
        if (ip.isEmpty() || ip.startsWith("Nearby")) {
            Toast.makeText(this, R.string.client_enter_chat_need_host, Toast.LENGTH_SHORT).show()
            return
        }
        launchedChat = true
        signalChannel?.sendEnterChat()
        inviteShown = false
        startActivity(
            Intent(this, ChatActivity::class.java)
                .putExtra(ChatActivity.EXTRA_MODE, "client")
                .putExtra(ChatActivity.EXTRA_HOST_IP, ip)
        )
    }

    /** P2P 发现/邀请握手失败时的兜底：以普通 WiFi 客户端身份加入主机群组。 */
    private fun joinFallback() {
        if (testing) return
        binding.textConnStatus.text =
            getString(R.string.client_fallback_removed)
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
            binding.textRssi.text = "--"
            binding.textRssi.setTextColor(Color.parseColor("#94A3B8"))
            binding.textLevel.text = getString(R.string.client_not_connected)
            binding.textLink.text = "--"
            binding.textFreq.text = "--"
            return
        }
        binding.textRssi.text = "${sig.rssiDbm} dBm"
        binding.textRssi.setTextColor(rssiColor(sig.rssiDbm))
        val filled = if (sig.maxLevel <= 0) 0
        else ((sig.level.toDouble() / sig.maxLevel) * 4).roundToInt().coerceIn(0, 4) + 1
        binding.textLevel.text = "#".repeat(filled) + "-".repeat(5 - filled)
        binding.textLink.text = "${sig.linkSpeedMbps} Mbps"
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
        wifiDirect = WifiDirectTransport(
            context = this,
            onLog = { msg -> runOnUiThread { binding.textConnStatus.text = msg } },
            onGroupOwnerIp = { ip ->
                runOnUiThread {
                    onHostReady(ip)
                    binding.textConnStatus.text = getString(R.string.client_wifi_ready, ip)
                    binding.buttonDiscover.isEnabled = true
                }
            },
        ).also { it.discoverAndConnect() }
        lifecycleScope.launch {
            delay(2500)
            binding.buttonDiscover.isEnabled = true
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
                    binding.editIp.setText("Nearby: $host")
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
            SpeedTestClient(endpoint).ping()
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
            val client = SpeedTestClient(endpoint)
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
}
