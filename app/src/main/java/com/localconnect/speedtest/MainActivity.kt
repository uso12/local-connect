package com.localconnect.speedtest

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import com.localconnect.speedtest.ble.BleScanner
import com.localconnect.speedtest.ble.PeerIdentity
import com.localconnect.speedtest.client.ClientActivity
import com.localconnect.speedtest.databinding.ActivityMainBinding
import com.localconnect.speedtest.host.HostActivity
import com.localconnect.speedtest.i18n.LocalizedActivity
import com.localconnect.speedtest.model.ProfileStore
import com.localconnect.speedtest.model.UserProfile
import com.localconnect.speedtest.ui.RadarView
import com.localconnect.speedtest.wifidirect.WifiRestoreHelper
import java.util.UUID

/**
 * Discover home: a live proximity radar. Presence advertising (being discoverable) is decoupled from
 * Wi-Fi group creation, so this screen can broadcast "I'm here" AND scan for others at the same time.
 * A real connection is negotiated on demand: tapping a peer asks them to host (via the presence
 * GATT), then we join; conversely, receiving a host request makes us spin up the host flow.
 */
class MainActivity : LocalizedActivity() {

    private lateinit var binding: ActivityMainBinding
    private var scanner: BleScanner? = null
    private var discoverable = false
    private var resumed = false
    private var fetching = false
    private var consentActive = false
    private var pendingConnectAddress: String? = null
    private var selectedPeerKey: String? = null

    /** Nonce from the request under review — handed to HostActivity as the credential grant. */
    private var pendingGrantNonce: String? = null

    /**
     * Set when handing off to the host flow: MainActivity briefly RESUMES between the consent page
     * closing and HostActivity appearing, and that resume must NOT restart presence — otherwise the
     * phone advertises presence (profile, NO credentials) alongside the host advertisement, and the
     * joining side keeps resolving the credential-less one forever.
     */
    private var suppressPresenceOnce = false

    private class Nearby(
        /** Map key: the stable peerId when advertised, else the (rotating) BLE address. */
        val key: String,
        var name: String,
        /** Name as advertised over BLE — [name] gets replaced by the profile name after fetch. */
        val advName: String,
        val peerId: String,
        var device: BluetoothDevice,
        var avatar: Bitmap? = null,
        var previewJson: String? = null,
        var lastSeen: Long = System.currentTimeMillis(),
        // Concurrent GATT (both phones fetching each other) fails often — retry with backoff.
        var fetchAttempts: Int = 0,
        var nextRetryAt: Long = 0L,
    )

    private val peers = LinkedHashMap<String, Nearby>()

    /** Fetched profiles keyed by advertised name — evicted peers reappear with their photo instantly. */
    private class CachedProfile(val name: String, val previewJson: String, val avatar: Bitmap?)
    private val profileCache = HashMap<String, CachedProfile>()

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (resumed && missingPermissions().isEmpty()) startDiscovery()
        }

    private val notifPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val peerDetailLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val address = pendingConnectAddress
            pendingConnectAddress = null
            if (result.resultCode == RESULT_OK && address != null) connectToPeer(address)
        }

    /** Consent gate for an incoming connection request: accept → become the on-demand host. */
    private val peerAcceptLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            consentActive = false
            val grantNonce = pendingGrantNonce
            pendingGrantNonce = null
            // The consent screen may be displaying while its avatar preview is still arriving.
            // Whichever action the user chose, that read no longer has a consumer.
            scanner?.closeGatt()
            if (result.resultCode == RESULT_OK) {
                PresenceService.stop(this)
                suppressPresenceOnce = true
                stopScan()
                startActivity(
                    Intent(this, HostActivity::class.java)
                        .putExtra(HostActivity.EXTRA_CLEAN, true)
                        .putExtra(HostActivity.EXTRA_AUTO_HOST, true)
                        .putExtra(HostActivity.EXTRA_GRANT_NONCE, grantNonce)
                )
            } else if (resumed) {
                startDiscovery()   // declined — go back to being visible/scanning
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // First launch → permission walkthrough (bitchat-style); the radar can't work silently.
        val onboarded = getSharedPreferences(OnboardingActivity.PREFS, MODE_PRIVATE)
            .getBoolean(OnboardingActivity.PREF_DONE, false)
        if (!onboarded) {
            startActivity(Intent(this, OnboardingActivity::class.java))
            finish()
            return
        }

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // The toggle survives app restarts — a phone the user made discoverable stays discoverable,
        // otherwise every relaunch silently turns it off and peers end up tapping ghost bubbles.
        discoverable = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(PREF_DISCOVERABLE, false)

        binding.tabMe.setOnClickListener { startActivity(Intent(this, ProfileActivity::class.java)) }
        binding.buttonSettings.setOnClickListener {
            SettingsSheet().show(supportFragmentManager, SettingsSheet.TAG)
        }
        binding.chipDiscoverable.setOnClickListener { toggleDiscoverable() }
        binding.imageSelectedPeer.clipToOutline = true
        binding.radar.onBubbleTap = { selectPeer(it.address) }
        binding.selectedPeerCard.setOnClickListener {
            selectedPeerKey?.let(::openPeerDetail)
        }
        binding.buttonSelectedSayHi.setOnClickListener {
            selectedPeerKey?.let(::connectToPeer)
        }
        binding.buttonSelectedRetry.setOnClickListener {
            selectedPeerKey?.let { key ->
                peers[key]?.let { peer ->
                    peer.fetchAttempts = 0
                    peer.nextRetryAt = 0L
                    renderSelectedPeer()
                    pumpAvatarFetch()
                }
            }
        }
        // Airplane mode / Bluetooth off used to fail silently — the status line now says so and
        // tapping it fires the system enable dialog.
        binding.textRadarStatus.setOnClickListener {
            val canRequest = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
            if (!bluetoothEnabled() && canRequest) {
                runCatching { startActivity(Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_ENABLE)) }
            }
        }
        updateChip()
        handleConsentIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleConsentIntent(intent)
    }

    /** Consent-request notification tapped (app was backgrounded) → surface the consent page. */
    private fun handleConsentIntent(intent: Intent?) {
        val json = intent?.getStringExtra(EXTRA_CONSENT_JSON) ?: return
        intent.removeExtra(EXTRA_CONSENT_JSON)
        binding.radar.post { onHostRequested("", json) }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        // The notification's Stop action can flip the persisted toggle while we're away.
        discoverable = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(PREF_DISCOVERABLE, false)
        updateChip()
        WifiRestoreHelper.releaseProcessBindingAndReconnect(this)
        // The peers map froze while this screen was away (sweep paused, nothing re-seen): a chat
        // session leaves behind minutes-old entries plus the peer's transitional addresses, which
        // rendered as 2-3 clones of the same person. Purge anything not seen in the last couple of
        // seconds — live peers re-appear from the scan within ~1s, photos restored from the cache.
        val now = System.currentTimeMillis()
        peers.values.filter { now - it.lastSeen > RESUME_PURGE_MS }
            .forEach { peers.remove(it.key) }
        binding.radar.setSelf(ProfileStore.load(this).avatarBitmap())
        refreshRadar()   // show the self bubble immediately, even before any peers appear
        androidx.core.content.ContextCompat.registerReceiver(
            this,
            btStateReceiver,
            android.content.IntentFilter(android.bluetooth.BluetoothAdapter.ACTION_STATE_CHANGED),
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        if (missingPermissions().isEmpty()) startDiscovery()
        else permissionLauncher.launch(missingPermissions().toTypedArray())
        binding.radar.removeCallbacks(staleSweep)
        binding.radar.postDelayed(staleSweep, 3_000)
    }

    override fun onPause() {
        super.onPause()
        resumed = false
        suppressPresenceOnce = false   // handoff window over; next resume may restart presence
        runCatching { unregisterReceiver(btStateReceiver) }
        binding.radar.removeCallbacks(staleSweep)
        // Scanning needs the screen; presence does NOT stop here — being discoverable must survive
        // opening the profile editor / a consent page / settings, or peers see a ghost that dies
        // the moment we look away. It stops only when we actually become a Wi-Fi host/client,
        // the user toggles it off, or the activity is destroyed.
        stopScan()
    }

    // ---------- discoverable toggle ----------

    private fun toggleDiscoverable() = setDiscoverable(!discoverable)

    fun isDiscoverable(): Boolean = discoverable

    /** Also driven by the Settings sheet's "Let others discover me" switch. */
    fun setDiscoverable(on: Boolean) {
        discoverable = on
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(PREF_DISCOVERABLE, on).apply()
        updateChip()
        if (on) {
            // Being discoverable means requests can arrive while backgrounded/locked — that path is
            // a notification, so make sure we can actually post one. (Users who onboarded before
            // the notification step existed never granted it otherwise.)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            startPresence()
        } else {
            PresenceService.stop(this)
        }
    }

    private fun updateChip() {
        binding.chipDiscoverable.text =
            getString(if (discoverable) R.string.home_discoverable_on else R.string.home_discoverable)
        binding.chipDiscoverable.alpha = if (discoverable) 1f else 0.7f
    }

    private fun startPresence() {
        if (!resumed || suppressPresenceOnce) return
        // Presence lives in a foreground service now — discoverable survives backgrounding the
        // app and locking the screen (requests then arrive as notifications).
        PresenceService.start(this)
    }

    /**
     * A peer asked us to host. Don't auto-connect — show who is asking (the request write carries
     * their stripped profile) and only spin up the host after the user explicitly accepts.
     */
    override fun onStart() {
        super.onStart()
        // The presence service asks us to raise consent while we're on screen; when we're not,
        // it falls back to a notification.
        com.localconnect.speedtest.ble.HostRequestRouter.consentHandler = consentGate
    }

    override fun onStop() {
        super.onStop()
        if (com.localconnect.speedtest.ble.HostRequestRouter.consentHandler === consentGate) {
            com.localconnect.speedtest.ble.HostRequestRouter.consentHandler = null
        }
    }

    private val consentGate: (String, String?) -> Boolean = { addr, json ->
        // Invoked on a binder thread — decide fast, then hop to the UI thread.
        if (consentActive || !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
            false
        } else {
            runOnUiThread { onHostRequested(addr, json) }
            true
        }
    }

    private fun onHostRequested(deviceAddress: String, requesterJson: String?) {
        runOnUiThread {
            // One consent at a time — retried requests must not stack more pages.
            if (consentActive) return@runOnUiThread
            // Presence stays up while we're paused behind another screen of this app (profile
            // editor, a peer detail, …) — consent can still be raised as long as we're STARTED.
            if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) return@runOnUiThread
            val requesterName = requesterJson
                ?.let { runCatching { UserProfile.fromJson(it).name }.getOrNull() }
            val requesterPid = requesterJson
                ?.let { runCatching { org.json.JSONObject(it).optString("pid") }.getOrNull() }
                ?.takeIf { it.isNotBlank() }
            // Accepting arms a ONE-SHOT credential grant bound to this request's nonce.
            pendingGrantNonce = requesterJson
                ?.let { runCatching { org.json.JSONObject(it).optString("nonce") }.getOrNull() }
                ?.takeIf { it.isNotBlank() }
            consentActive = true

            val requester = peers.values.firstOrNull {
                requesterPid != null && it.peerId == requesterPid ||
                    requesterPid == null && requesterName != null && it.name == requesterName
            }
            // Prefer a radar preview that already has the photo. Otherwise the request payload is
            // just text (name/age/bio) — fetch the requester's FULL profile over BLE first so the
            // consent card isn't a bare wall of text. Falls back to the stripped json on failure.
            val cachedFull = requester?.previewJson?.takeIf { it.isNotBlank() }
                ?: requesterPid?.let { profileCache[it]?.previewJson }
            // Fetch target: the radar device if we've seen them, else the address the request came
            // in on. The latter matters when the requester isn't visible on OUR radar (asymmetric
            // BLE reception) — we can still read their profile from the address they connected from.
            val fetchDevice = requester?.device ?: deviceAddress
                .takeIf { it.isNotBlank() && android.bluetooth.BluetoothAdapter.checkBluetoothAddress(it) }
                ?.let {
                    runCatching {
                        (getSystemService(BLUETOOTH_SERVICE) as android.bluetooth.BluetoothManager)
                            .adapter?.getRemoteDevice(it)
                    }.getOrNull()
                }
            if (cachedFull != null) {
                launchConsentPage(cachedFull, requesterName)
            } else if (fetchDevice != null) {
                fetchRequesterProfileThenConsent(fetchDevice, requester, requesterJson, requesterName)
            } else {
                launchConsentPage(requesterJson, requesterName)
            }
        }
    }

    /**
     * Open the consent page with the small request payload immediately, then upgrade that same
     * screen when the requester's avatar preview finishes reading over BLE.
     */
    private fun fetchRequesterProfileThenConsent(
        device: BluetoothDevice,
        requester: Nearby?,
        fallbackJson: String?,
        name: String?,
    ) {
        val s = scanner ?: run { launchConsentPage(fallbackJson, name); return }
        val requestId = UUID.randomUUID().toString()
        PeerProfileUpdateBus.begin(requestId, fallbackJson)
        s.fetchProfileOnly(device) { json ->
            runOnUiThread {
                if (!json.isNullOrBlank() && requester != null) {
                    requester.previewJson = json
                    runCatching { UserProfile.fromJson(json) }.getOrNull()?.let { requester.avatar = it.avatarBitmap() }
                }
                PeerProfileUpdateBus.complete(requestId, json)
            }
        }
        launchConsentPage(fallbackJson, name, requestId)
    }

    private fun launchConsentPage(json: String?, name: String?, profileUpdateId: String? = null) {
        if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
            consentActive = false
            return
        }
        val title = name ?: getString(R.string.peer_request_unknown)
        peerAcceptLauncher.launch(
            Intent(this, PeerDetailActivity::class.java)
                .putExtra(PeerDetailActivity.EXTRA_PROFILE_JSON, json)
                .putExtra(PeerDetailActivity.EXTRA_META, "$title · ${getString(R.string.peer_request_meta)}")
                .putExtra(PeerDetailActivity.EXTRA_ACCEPT, true)
                .putExtra(PeerDetailActivity.EXTRA_PROFILE_UPDATE_ID, profileUpdateId)
        )
    }

    // ---------- discovery ----------

    private fun bluetoothEnabled(): Boolean =
        (getSystemService(BLUETOOTH_SERVICE) as android.bluetooth.BluetoothManager).adapter?.isEnabled == true

    /** Restart discovery the moment Bluetooth comes back (and show the off-state immediately). */
    private val btStateReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: Intent?) {
            if (intent?.action != android.bluetooth.BluetoothAdapter.ACTION_STATE_CHANGED) return
            val state = intent.getIntExtra(android.bluetooth.BluetoothAdapter.EXTRA_STATE, -1)
            if (state == android.bluetooth.BluetoothAdapter.STATE_ON && resumed) startDiscovery()
            refreshRadar()
        }
    }

    private fun startDiscovery() {
        if (!bluetoothEnabled()) {
            refreshRadar()   // shows the tap-to-enable notice
            return
        }
        if (discoverable) startPresence()
        startScan()
    }

    private fun startScan() {
        val s = scanner ?: BleScanner(this) { }.also { scanner = it }
        s.scanLive { host -> runOnUiThread { onDeviceFound(host) } }
    }

    private fun stopScan() {
        scanner?.stopScan()
    }

    private fun onDeviceFound(host: BleScanner.NearbyHost) {
        val now = System.currentTimeMillis()
        // The radar is an invitation surface. A Host address serves one already-accepted request
        // and has no HOST_REQUEST characteristic, so showing it would create an unconnectable peer.
        if (host.role == PeerIdentity.Role.HOST) return
        // Nameless legacy results (missed scan response, no id) only keep an existing entry alive.
        // A v2 primary routing packet has a stable id even without the scan response, so it can
        // safely create one placeholder and immediately fetch the real profile/name.
        if (host.name.isBlank()) {
            val existing = host.peerId.takeIf { it.isNotBlank() }?.let(peers::get)
                ?: peers.values.firstOrNull { it.device.address == host.device.address }
            if (existing != null) {
                existing.lastSeen = now
                existing.device = host.device
            } else if (host.peerId.isNotBlank()) {
                val cached = profileCache[host.peerId]
                peers[host.peerId] = Nearby(
                    key = host.peerId,
                    name = cached?.name ?: getString(R.string.profile_unknown_user),
                    advName = "",
                    peerId = host.peerId,
                    device = host.device,
                    avatar = cached?.avatar,
                    previewJson = cached?.previewJson,
                )
                refreshRadar()
            }
            pumpAvatarFetch()
            return
        }
        // Keyed by the STABLE peerId when the peer advertises one: address rotation then lands on
        // the same entry by construction and clones are structurally impossible. The name-based
        // replace below only remains for legacy peers without an id.
        val key = host.peerId.ifBlank { host.device.address }
        val existing = peers[key]
        if (existing == null) {
            val stale = if (host.peerId.isBlank()) {
                peers.values.firstOrNull {
                    it.peerId.isBlank() && it.advName == host.name &&
                        now - it.lastSeen > SAME_NAME_REPLACE_MS
                }
            } else {
                null
            }
            val fresh = Nearby(key, host.name, host.name, host.peerId, host.device)
            if (stale != null) {
                fresh.name = stale.name
                fresh.avatar = stale.avatar
                fresh.previewJson = stale.previewJson
                peers.remove(stale.key)
            } else {
                // Seen before (evicted while we were away)? Restore the cached profile so the
                // bubble comes back with its photo instead of a slow re-fetch.
                profileCache[host.peerId.ifBlank { host.name }]?.let { cached ->
                    fresh.name = cached.name
                    fresh.previewJson = cached.previewJson
                    fresh.avatar = cached.avatar
                }
            }
            peers[key] = fresh
            refreshRadar()
        } else {
            existing.device = host.device
            existing.lastSeen = now
            if (host.name.isNotBlank() && host.name != existing.advName && host.name != existing.name) {
                existing.name = host.name
                refreshRadar()
            }
        }
        pumpAvatarFetch()
    }

    /** Heartbeat: drop peers whose advertisement went quiet (left / turned discoverable off). */
    private val staleSweep = object : Runnable {
        override fun run() {
            if (!resumed) return
            val now = System.currentTimeMillis()
            val removed = peers.values.filter { now - it.lastSeen > STALE_EVICT_MS }.toMutableList()
            // Same person under multiple rotated addresses: once a newer same-name entry is live,
            // its quiet siblings don't deserve the full eviction window — drop them fast.
            peers.values.groupBy { it.advName }.values.filter { it.size > 1 }.forEach { group ->
                val newest = group.maxByOrNull { it.lastSeen } ?: return@forEach
                group.forEach {
                    if (it !== newest && now - it.lastSeen > SAME_NAME_FAST_EVICT_MS) removed.add(it)
                }
            }
            if (removed.isNotEmpty()) {
                removed.forEach { peers.remove(it.key) }
                selectedPeerKey?.let { if (it !in peers) selectedPeerKey = null }
                refreshRadar()
            }
            // Exhausted avatar fetches get another round periodically — the peer may have been
            // busy (in their own connect flow) when the first attempts ran.
            var retryArmed = false
            peers.values.forEach {
                if (it.previewJson == null && it.fetchAttempts >= AVATAR_MAX_ATTEMPTS &&
                    now >= it.nextRetryAt + AVATAR_RETRY_REST_MS
                ) {
                    it.fetchAttempts = 0
                    retryArmed = true
                }
            }
            if (retryArmed) pumpAvatarFetch()
            binding.radar.postDelayed(this, 3_000)
        }
    }

    /**
     * Fetch avatars one GATT session at a time. The scan KEEPS RUNNING during fetches — pausing it
     * froze every peer's lastSeen, which broke stale eviction and let rotated-address "clones"
     * linger (a GATT connect to a dead address can hang ~30s before failing).
     */
    private fun pumpAvatarFetch() {
        if (fetching || !resumed) return
        val now = System.currentTimeMillis()
        val next = peers.values.firstOrNull {
            it.previewJson == null && it.fetchAttempts < AVATAR_MAX_ATTEMPTS && now >= it.nextRetryAt
        } ?: return
        fetching = true
        scanner?.fetchProfileOnly(next.device) { json ->
            runOnUiThread {
                if (!json.isNullOrBlank()) {
                    next.previewJson = json
                    runCatching { UserProfile.fromJson(json) }.getOrNull()?.let { p ->
                        if (p.name.isNotBlank()) next.name = p.name
                        next.avatar = p.avatarBitmap()
                    }
                    profileCache[next.peerId.ifBlank { next.advName }] =
                        CachedProfile(next.name, json, next.avatar)
                } else {
                    // Failed (usually a GATT collision with the peer fetching us at the same moment).
                    // Back off with growing + jittered delay so both sides desynchronize, then retry.
                    next.fetchAttempts++
                    next.nextRetryAt = System.currentTimeMillis() +
                        next.fetchAttempts * 2_000L + (0..1_500).random()
                }
                fetching = false
                refreshRadar()
                binding.radar.postDelayed({ pumpAvatarFetch() }, 400)
            }
        }
    }

    private fun refreshRadar() {
        binding.radar.submit(peers.values.map { RadarView.Peer(it.key, it.name, it.avatar) })
        binding.textRadarStatus.text = when {
            !bluetoothEnabled() -> getString(R.string.radar_bt_off)
            peers.isEmpty() && discoverable -> getString(R.string.radar_scanning)
            peers.isEmpty() -> getString(R.string.radar_hint_enable)
            else -> resources.getQuantityString(R.plurals.radar_status_count, peers.size, peers.size)
        }
        binding.textRadarStatus.setTextColor(
            getColor(if (bluetoothEnabled()) R.color.grey_1 else R.color.status_warning)
        )
        renderSelectedPeer()
    }

    private fun selectPeer(key: String) {
        if (key !in peers) return
        selectedPeerKey = key
        renderSelectedPeer()
    }

    private fun renderSelectedPeer() {
        val peer = selectedPeerKey?.let(peers::get)
        if (peer == null) {
            binding.selectedPeerCard.visibility = android.view.View.GONE
            return
        }
        binding.selectedPeerCard.visibility = android.view.View.VISIBLE
        val profile = peer.previewJson
            ?.let { runCatching { UserProfile.fromJson(it) }.getOrNull() }
        binding.textSelectedPeerName.text = when {
            (profile?.age ?: 0) > 0 -> getString(R.string.peer_name_age, peer.name, profile?.age ?: 0)
            else -> peer.name
        }
        if (peer.avatar != null) {
            binding.imageSelectedPeer.setImageBitmap(peer.avatar)
            binding.imageSelectedPeer.visibility = android.view.View.VISIBLE
            binding.textSelectedPeerEmoji.visibility = android.view.View.GONE
        } else {
            binding.imageSelectedPeer.setImageDrawable(null)
            binding.imageSelectedPeer.visibility = android.view.View.VISIBLE
            binding.textSelectedPeerEmoji.text = profile?.emoji?.ifBlank { null }
                ?: firstCodePoint(peer.name).ifBlank { getString(R.string.placeholder_unknown_emoji) }
            binding.textSelectedPeerEmoji.visibility = android.view.View.VISIBLE
        }
        val failed = peer.previewJson == null && peer.fetchAttempts >= AVATAR_MAX_ATTEMPTS
        val loading = peer.previewJson == null && !failed
        binding.textSelectedPeerStatus.text = when {
            failed -> getString(R.string.radar_profile_failed)
            loading -> getString(R.string.radar_peer_loading)
            !profile?.bio.isNullOrBlank() -> profile?.bio.orEmpty()
            else -> getString(R.string.radar_selected_hint)
        }
        binding.selectedPeerProgress.visibility =
            if (loading) android.view.View.VISIBLE else android.view.View.GONE
        binding.buttonSelectedRetry.visibility =
            if (failed) android.view.View.VISIBLE else android.view.View.GONE
    }

    private fun firstCodePoint(value: String): String {
        val trimmed = value.trim()
        if (trimmed.isEmpty()) return ""
        return String(Character.toChars(trimmed.codePointAt(0)))
    }

    private fun openPeerDetail(address: String) {
        val peer = peers[address] ?: return
        val json = peer.previewJson
        if (json.isNullOrBlank()) {
            Toast.makeText(this, R.string.radar_peer_loading, Toast.LENGTH_SHORT).show()
            // The user explicitly wants this peer — reset the backoff and fetch right away.
            peer.fetchAttempts = 0
            peer.nextRetryAt = 0L
            pumpAvatarFetch()
            return
        }
        pendingConnectAddress = address
        peerDetailLauncher.launch(
            Intent(this, PeerDetailActivity::class.java)
                .putExtra(PeerDetailActivity.EXTRA_PROFILE_JSON, json)
        )
    }

    private fun connectToPeer(key: String) {
        val peer = peers[key] ?: return
        // Presence stays ON while we connect: if the peer taps us at the same moment, their
        // request must still reach this phone so the crossed-request arbitration can run.
        stopScan()
        startActivity(
            Intent(this, ClientActivity::class.java)
                .putExtra(ClientActivity.EXTRA_CLEAN, true)
                .putExtra(ClientActivity.EXTRA_TARGET_ADDR, peer.device.address)
                .putExtra(ClientActivity.EXTRA_TARGET_ID, peer.peerId)
                .putExtra(ClientActivity.EXTRA_TARGET_NAME, peer.name)
        )
    }

    // ---------- permissions ----------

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

    override fun onDestroy() {
        // The presence SERVICE deliberately keeps running — discoverable survives app exit.
        scanner?.release()
        super.onDestroy()
    }

    companion object {
        const val PREFS = "radar"
        const val PREF_DISCOVERABLE = "discoverable"

        /** Requester profile JSON attached by the consent notification. */
        const val EXTRA_CONSENT_JSON = "consentJson"
        private const val AVATAR_MAX_ATTEMPTS = 6

        /** Rest period before an exhausted avatar fetch gets a fresh round of attempts. */
        private const val AVATAR_RETRY_REST_MS = 20_000L

        /** Unseen this long → advertisement is gone, drop from the radar. */
        private const val STALE_EVICT_MS = 10_000L

        /** Same advertised name, old address quiet this long → treat as a rotated-address rebirth. */
        private const val SAME_NAME_REPLACE_MS = 2_500L

        /** Returning to the radar: drop everything not seen this recently (map was frozen away). */
        private const val RESUME_PURGE_MS = 3_000L

        /** A quiet same-name sibling of a live entry is a leftover rotation — evict quickly. */
        private const val SAME_NAME_FAST_EVICT_MS = 3_000L

    }
}
