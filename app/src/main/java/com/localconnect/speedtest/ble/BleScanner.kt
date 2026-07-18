package com.localconnect.speedtest.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.SystemClock
import android.util.Log
import com.localconnect.speedtest.R
import com.localconnect.speedtest.chat.ChatProtocol
import com.localconnect.speedtest.model.ProfileJsonValidator
import com.localconnect.speedtest.transport.SessionPorts
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.security.KeyPair

/**
 * 客户端 BLE：扫描"附近的人"（按 SERVICE_UUID 过滤），
 * 点选后 GATT 一次连接读取对方资料预览 + 入群凭据。
 */
class BleScanner(
    private val context: Context,
    private val onLog: (String) -> Unit,
) {
    /** [peerId]: stable install id from the advertisement ("" for legacy peers). */
    data class NearbyHost(
        val name: String,
        val peerId: String,
        val role: PeerIdentity.Role,
        val rssi: Int,
        val device: BluetoothDevice,
    )

    /** 一次 GATT 会话读回的完整信息，任一字段可能为 null（对方版本旧或读取失败）。 */
    data class HostInfo(
        val profileJson: String?,
        val ssid: String?,
        val pass: String?,
        val ip: String?,
        val ports: SessionPorts,
        val pairingCode: String?,
    )

    private val btManager =
        context.applicationContext.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val handler = Handler(Looper.getMainLooper())
    private var scanner: BluetoothLeScanner? = null
    private var scanCallback: ScanCallback? = null
    private val scanOwner = Any()
    private var scanOnDone: (() -> Unit)? = null
    private var gatt: BluetoothGatt? = null

    private var scanAutoStop: Runnable? = null

    @SuppressLint("MissingPermission")
    fun scan(durationMs: Long, onFound: (NearbyHost) -> Unit, onDone: () -> Unit) {
        if (!startScan(onFound, onDone)) {
            onDone()
            return
        }
        onLog(context.getString(R.string.ble_scanning, durationMs / 1000))
        val auto = Runnable {
            stopScanInternal(notifyDone = true)
        }
        scanAutoStop = auto
        handler.postDelayed(auto, durationMs)
    }

    /**
     * Continuous scan (no auto-stop) for the proximity meter — SCAN_MODE_LOW_LATENCY re-reports
     * each device's fresh RSSI as it re-advertises, so RSSI tracks distance in near real time.
     * Caller stops via [stopScan]. Returns false if BLE is unavailable.
     */
    @SuppressLint("MissingPermission")
    fun scanLive(onFound: (NearbyHost) -> Unit): Boolean = startScan(onFound, onDone = null)

    @SuppressLint("MissingPermission")
    private fun startScan(onFound: (NearbyHost) -> Unit, onDone: (() -> Unit)?): Boolean {
        stopScan()
        val adapter = btManager.adapter
        if (adapter == null || !adapter.isEnabled) {
            onLog(context.getString(R.string.ble_bluetooth_off_scan))
            return false
        }
        val leScanner = adapter.bluetoothLeScanner
        if (leScanner == null) {
            onLog(context.getString(R.string.ble_scanner_unavailable))
            return false
        }
        scanner = leScanner
        scanOnDone = onDone
        val filter = ScanFilter.Builder()
            .setServiceUuid(ParcelUuid(BleConstants.SERVICE_UUID))
            .build()
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
            .build()
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                // Scan responses (which carry id+name) are occasionally missed — report empty
                // fields then, never a placeholder: fabricated names used to clone radar entries.
                val record = result.scanRecord
                val fullIdentity = record?.getManufacturerSpecificData(BleConstants.IDENTITY_MANUFACTURER_ID)
                    ?: record?.getServiceData(ParcelUuid(BleConstants.SERVICE_UUID))
                val info = if (fullIdentity != null) {
                    PeerIdentity.unpack(fullIdentity)
                } else {
                    PeerIdentity.unpackRouting(
                        record?.getManufacturerSpecificData(BleConstants.ROUTING_MANUFACTURER_ID),
                    )
                }
                onFound(NearbyHost(info.name, info.peerId, info.role, result.rssi, result.device))
            }

            override fun onScanFailed(errorCode: Int) {
                Log.e(TAG, "scanner state=failed errorCode=$errorCode")
                onLog(context.getString(R.string.ble_scan_failed, errorCode))
                stopScanInternal(notifyDone = true)
            }
        }
        scanCallback = cb
        ScanCoordinator.acquire(scanOwner) {
            Log.i(TAG, "scanner state=revoked reason=new_owner")
            stopScanInternal(notifyDone = true, releaseLease = false)
        }
        return try {
            leScanner.startScan(listOf(filter), settings, cb)
            Log.i(TAG, "scanner state=started mode=low_latency")
            true
        } catch (e: SecurityException) {
            Log.e(TAG, "scanner state=start_failed reason=permission")
            onLog(context.getString(R.string.ble_scan_permission_missing, e.message ?: e.javaClass.simpleName))
            stopScanInternal(notifyDone = false)
            false
        }
    }

    @SuppressLint("MissingPermission")
    fun stopScan() {
        stopScanInternal(notifyDone = false)
    }

    @SuppressLint("MissingPermission")
    private fun stopScanInternal(notifyDone: Boolean, releaseLease: Boolean = true) {
        // Remove only the scan's own auto-stop — removeCallbacksAndMessages(null) used to nuke the
        // GATT operation watchdogs too, letting a dead-address connect hang unguarded.
        scanAutoStop?.let { handler.removeCallbacks(it) }
        scanAutoStop = null
        val wasStarted = scanCallback != null
        try {
            scanCallback?.let { scanner?.stopScan(it) }
        } catch (_: Exception) {
        }
        scanCallback = null
        scanner = null
        if (releaseLease) ScanCoordinator.release(scanOwner)
        val done = scanOnDone
        scanOnDone = null
        if (notifyDone) done?.invoke()
        if (wasStarted) Log.i(TAG, "scanner state=stopped")
    }

    // ---------- 单次 GATT 会话：先读资料预览，再读入群凭据 ----------

    private var finished = false
    private var pendingProfile: String? = null
    private var pendingProfileBytes = ByteArrayOutputStream()
    private var pendingProfileOffset = 0
    private var nextProfileProgressLog = PROFILE_PROGRESS_STEP
    private var profileReadStartedAtMs = 0L
    private var profileChunkCount = 0
    private var profileReadMode = "none"
    private var pendingKeyPair: KeyPair? = null
    private var pendingAesKey: ByteArray? = null
    private var pendingPairingCode: String? = null
    private var onInfo: ((HostInfo) -> Unit)? = null
    private var onProfileProgress: ((Int) -> Unit)? = null

    // Alternate short GATT sessions used by the radar / on-demand connect flow.
    private var profileOnly = false
    private var onProfileOnly: ((String?) -> Unit)? = null
    private var hostRequestMode = false
    private var hostRequestPayload: ByteArray = byteArrayOf(1)
    private var hostRequestFellBack = false
    private var onHostRequestDone: ((Boolean) -> Unit)? = null
    private var skipProfile = false
    private var sessionNonce: String? = null
    private var opWatchdog: Runnable? = null

    /**
     * connectGatt to an address that stopped advertising doesn't fail fast — some stacks sit for
     * 30+ seconds before reporting DISCONNECTED, which starves every queue behind it. Watchdog
     * force-closes the session and reports failure so callers keep moving.
     */
    private fun armWatchdog(timeoutMs: Long, onTimeout: () -> Unit) {
        opWatchdog?.let { handler.removeCallbacks(it) }
        val r = Runnable {
            if (!finished) {
                runCatching { closeGatt() }
                onTimeout()
            }
        }
        opWatchdog = r
        handler.postDelayed(r, timeoutMs)
    }

    private fun clearWatchdog() {
        opWatchdog?.let { handler.removeCallbacks(it) }
        opWatchdog = null
    }

    /**
     * Read only the profile preview (avatar thumbnail) and disconnect — no ECDH / credentials.
     * Used to paint nearby people on the radar before any connection is made.
     */
    @SuppressLint("MissingPermission")
    fun fetchProfileOnly(device: BluetoothDevice, onResult: (String?) -> Unit) {
        closeGatt()
        resetSession()
        profileOnly = true
        onProfileOnly = onResult
        beginProfileRead("preview")
        armWatchdog(PROFILE_ONLY_TIMEOUT_MS) {
            Log.w(
                TAG,
                "profile_read state=timeout mode=$profileReadMode bytes=$pendingProfileOffset " +
                    "chunks=$profileChunkCount elapsedMs=${profileElapsedMs()}",
            )
            finishProfileOnly(null)
        }
        try {
            gatt = device.connectGatt(context.applicationContext, false, gattCallback)
        } catch (e: SecurityException) {
            Log.e(TAG, "profile_read state=connect_failed mode=$profileReadMode reason=permission")
            finishProfileOnly(null)
        }
    }

    /**
     * Credentials-only session: skips the (multi-KB, chunked) profile read and goes straight to the
     * ECDH handshake + credential read. The direct-connect flow polls repeatedly and already has
     * the peer's profile — re-reading it every poll made each round 5-8s instead of ~2s.
     * [grantNonce] (hex) is presented with the key exchange to claim the host's one-shot grant.
     */
    @SuppressLint("MissingPermission")
    fun fetchCredentialsOnly(device: BluetoothDevice, grantNonce: String? = null, onResult: (HostInfo) -> Unit) {
        closeGatt()
        resetSession()
        skipProfile = true
        sessionNonce = grantNonce
        onInfo = onResult
        try {
            gatt = device.connectGatt(context.applicationContext, false, gattCallback)
        } catch (e: SecurityException) {
            finish(null, null, null)
        }
    }

    /**
     * Write the "please host" request to a presence advertiser so it spins up a Wi-Fi group on
     * demand. [payload] carries the requester's stripped profile JSON (≤ ~460B) so the receiver can
     * show who is asking before accepting; falls back to a 1-byte write if the payload write fails.
     */
    @SuppressLint("MissingPermission")
    fun requestHost(device: BluetoothDevice, payload: ByteArray = byteArrayOf(1), onDone: (Boolean) -> Unit) {
        closeGatt()
        resetSession()
        hostRequestMode = true
        hostRequestPayload = payload
        hostRequestFellBack = false
        onHostRequestDone = onDone
        armWatchdog(HOST_REQUEST_TIMEOUT_MS) { finishHostRequest(false) }
        try {
            gatt = device.connectGatt(context.applicationContext, false, gattCallback)
        } catch (e: SecurityException) {
            finishHostRequest(false)
        }
    }

    private fun resetSession() {
        finished = false
        pendingProfile = null
        pendingProfileBytes = ByteArrayOutputStream()
        pendingProfileOffset = 0
        nextProfileProgressLog = PROFILE_PROGRESS_STEP
        profileReadStartedAtMs = 0L
        profileChunkCount = 0
        profileReadMode = "none"
        pendingKeyPair = null
        pendingAesKey = null
        pendingPairingCode = null
        profileOnly = false
        onProfileOnly = null
        onProfileProgress = null
        hostRequestMode = false
        onHostRequestDone = null
        skipProfile = false
        sessionNonce = null
        onInfo = null
    }

    private fun finishProfileOnly(profile: String?) {
        if (finished) return
        finished = true
        clearWatchdog()
        val cb = onProfileOnly
        onProfileOnly = null
        val validated = validatedProfileOrNull(profile)
        logProfileReadFinished(validated != null)
        cb?.invoke(validated)
    }

    private fun finishHostRequest(ok: Boolean) {
        if (finished) return
        finished = true
        clearWatchdog()
        val cb = onHostRequestDone
        onHostRequestDone = null
        cb?.invoke(ok)
    }

    /**
     * GATT 连接主机并依次读取资料预览、入群凭据。回调在 binder 线程触发。
     * 任一读取失败不影响另一个：拿不到资料仍会尝试给出凭据，反之亦然。
     */
    @SuppressLint("MissingPermission")
    fun fetchHost(
        device: BluetoothDevice,
        onProgress: ((Int) -> Unit)? = null,
        onResult: (HostInfo) -> Unit,
    ) {
        closeGatt()
        finished = false
        pendingProfile = null
        pendingProfileBytes = ByteArrayOutputStream()
        pendingProfileOffset = 0
        nextProfileProgressLog = PROFILE_PROGRESS_STEP
        beginProfileRead("host")
        pendingKeyPair = null
        pendingAesKey = null
        pendingPairingCode = null
        profileOnly = false
        hostRequestMode = false
        onInfo = onResult
        onProfileProgress = onProgress
        onLog(context.getString(R.string.ble_fetching_profile))
        try {
            gatt = device.connectGatt(context.applicationContext, false, gattCallback)
        } catch (e: SecurityException) {
            onLog(context.getString(R.string.ble_connect_permission_missing, e.message ?: e.javaClass.simpleName))
            finish(null, null, null)
        }
    }

    private fun finish(ssid: String?, pass: String?, ip: String?, ports: SessionPorts = SessionPorts()) {
        if (finished) return
        finished = true
        clearWatchdog()
        val validatedProfile = validatedProfileOrNull(pendingProfile)
        logProfileReadFinished(validatedProfile != null)
        onInfo?.invoke(
            HostInfo(validatedProfile, ssid, pass, ip, ports, pendingPairingCode),
        )
    }

    private fun validatedProfileOrNull(profile: String?): String? {
        if (profile == null) return null
        return runCatching {
            ProfileJsonValidator.requireValid(profile)
            profile
        }.onFailure {
            Log.w(TAG, "profile_read state=rejected reason=schema")
            onLog(context.getString(R.string.ble_profile_rejected, it.message ?: "invalid"))
        }.getOrNull()
    }

    private fun beginProfileRead(mode: String) {
        profileReadMode = mode
        profileReadStartedAtMs = SystemClock.elapsedRealtime()
        profileChunkCount = 0
        Log.i(TAG, "profile_read state=started mode=$mode")
    }

    private fun profileElapsedMs(): Long =
        if (profileReadStartedAtMs == 0L) 0L else SystemClock.elapsedRealtime() - profileReadStartedAtMs

    private fun logProfileReadFinished(accepted: Boolean) {
        if (profileReadStartedAtMs == 0L) return
        Log.i(
            TAG,
            "profile_read state=finished mode=$profileReadMode accepted=$accepted " +
                "bytes=$pendingProfileOffset chunks=$profileChunkCount elapsedMs=${profileElapsedMs()}",
        )
        profileReadStartedAtMs = 0L
    }

    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            // A late callback from a superseded session must not touch current-session state.
            if (g !== gatt) {
                runCatching { g.close() }
                return
            }
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                if (profileReadStartedAtMs != 0L) {
                    Log.i(TAG, "profile_read state=connected mode=$profileReadMode status=$status")
                }
                g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
                // 默认 MTU 23 装不下资料/凭据 JSON，先协商到最大以减少 read-long 轮数
                if (!g.requestMtu(517)) g.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                if (profileReadStartedAtMs != 0L) {
                    Log.i(TAG, "profile_read state=disconnected mode=$profileReadMode status=$status")
                }
                when {
                    hostRequestMode -> finishHostRequest(false)
                    profileOnly -> finishProfileOnly(pendingProfile)
                    else -> finish(null, null, null)
                }
                g.close()
            }
        }

        @SuppressLint("MissingPermission")
        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            if (g !== gatt) return
            g.discoverServices()
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (g !== gatt) return
            val hasService = g.services.any { it.uuid == BleConstants.SERVICE_UUID }
            if (profileReadStartedAtMs != 0L) {
                Log.i(
                    TAG,
                    "profile_read state=services mode=$profileReadMode status=$status available=$hasService",
                )
            }
            if (!hasService) {
                onLog(context.getString(R.string.ble_no_service))
                if (hostRequestMode) finishHostRequest(false)
                else if (profileOnly) finishProfileOnly(null)
                else finish(null, null, null)
                g.disconnect()
                return
            }
            if (hostRequestMode) {
                writeHostRequest(g)
                return
            }
            if (skipProfile) {
                readHostKey(g)
                return
            }
            val profChar = characteristicOn(g, BleConstants.PROFILE_CHAR_UUID)
            val chunkChar = characteristicOn(g, BleConstants.PROFILE_CHUNK_CHAR_UUID)
            val offsetChar = characteristicOn(g, BleConstants.PROFILE_CHUNK_OFFSET_CHAR_UUID)
            if (chunkChar != null && offsetChar != null) {
                writeProfileChunkOffset(g, 0)
            } else if (profChar != null) {
                @Suppress("DEPRECATION")
                g.readCharacteristic(profChar)
            } else if (profileOnly) {
                finishProfileOnly(null)
                g.disconnect()
            } else {
                readHostKey(g)
            }
        }

        @SuppressLint("MissingPermission")
        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        override fun onCharacteristicRead(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            if (g !== gatt) return
            when (characteristic.uuid) {
                BleConstants.PROFILE_CHAR_UUID -> {
                    if (status == BluetoothGatt.GATT_SUCCESS) {
                        @Suppress("DEPRECATION")
                        val raw = characteristic.value ?: ByteArray(0)
                        pendingProfile = String(raw, Charsets.UTF_8)
                        pendingProfileOffset = raw.size
                        profileChunkCount = if (raw.isEmpty()) 0 else 1
                        onLog(context.getString(R.string.ble_profile_received, raw.size))
                    } else {
                        onLog(context.getString(R.string.ble_profile_read_failed, status))
                    }
                    if (profileOnly) { finishProfileOnly(pendingProfile); g.disconnect() } else readHostKey(g)
                }

                BleConstants.PROFILE_CHUNK_CHAR_UUID -> {
                    if (status == BluetoothGatt.GATT_SUCCESS) {
                        @Suppress("DEPRECATION")
                        val raw = characteristic.value ?: ByteArray(0)
                        if (raw.isNotEmpty()) {
                            if (pendingProfileOffset > ChatProtocol.MAX_PROFILE_PAYLOAD - raw.size) {
                                pendingProfile = null
                                pendingProfileBytes.reset()
                                onLog(context.getString(R.string.ble_profile_rejected, "too large"))
                                if (profileOnly) {
                                    finishProfileOnly(null)
                                    g.disconnect()
                                } else {
                                    readHostKey(g)
                                }
                                return
                            }
                            pendingProfileBytes.write(raw)
                            pendingProfileOffset += raw.size
                            profileChunkCount++
                            onProfileProgress?.invoke(pendingProfileOffset)
                            if (pendingProfileOffset >= nextProfileProgressLog) {
                                Log.d(
                                    TAG,
                                    "profile_read state=progress mode=$profileReadMode " +
                                        "bytes=$pendingProfileOffset chunks=$profileChunkCount",
                                )
                                onLog(context.getString(R.string.ble_profile_progress, pendingProfileOffset))
                                nextProfileProgressLog += PROFILE_PROGRESS_STEP
                            }
                        }
                        if (raw.size == BleConstants.PROFILE_CHUNK_BYTES) {
                            writeProfileChunkOffset(g, pendingProfileOffset)
                        } else {
                            pendingProfile = String(pendingProfileBytes.toByteArray(), Charsets.UTF_8)
                            Log.i(
                                TAG,
                                "profile_read state=payload_complete mode=$profileReadMode " +
                                    "bytes=$pendingProfileOffset chunks=$profileChunkCount",
                            )
                            onLog(
                                context.getString(
                                    R.string.ble_profile_with_avatar_received,
                                    pendingProfileBytes.size(),
                                ),
                            )
                            if (profileOnly) { finishProfileOnly(pendingProfile); g.disconnect() } else readHostKey(g)
                        }
                    } else {
                        Log.w(TAG, "profile_read state=chunk_failed mode=$profileReadMode status=$status")
                        onLog(context.getString(R.string.ble_profile_chunk_failed, status))
                        if (profileOnly) { finishProfileOnly(pendingProfile); g.disconnect() } else readHostKey(g)
                    }
                }

                BleConstants.HOST_KEY_CHAR_UUID -> {
                    if (status == BluetoothGatt.GATT_SUCCESS) {
                        try {
                            @Suppress("DEPRECATION")
                            val hostPublic = characteristic.value ?: ByteArray(0)
                            val kp = BleCrypto.newKeyPair()
                            val aesKey = BleCrypto.deriveAesKey(kp, hostPublic)
                            pendingKeyPair = kp
                            pendingAesKey = aesKey
                            pendingPairingCode = BleCrypto.pairingCode(aesKey)
                            writeClientKey(g)
                        } catch (e: Exception) {
                            onLog(
                                context.getString(
                                    R.string.ble_secure_handshake_failed,
                                    e.message ?: e.javaClass.simpleName,
                                ),
                            )
                            readCred(g)
                        }
                    } else {
                        readCred(g)
                    }
                }

                BleConstants.SECURE_CRED_CHAR_UUID -> {
                    if (status == BluetoothGatt.GATT_SUCCESS) {
                        try {
                            val aesKey = pendingAesKey ?: error("missing session key")
                            @Suppress("DEPRECATION")
                            val plain = BleCrypto.decryptJson(
                                aesKey,
                                characteristic.value ?: ByteArray(0),
                            )
                            val json = JSONObject(plain)
                            finish(
                                json.optString("ssid").ifBlank { null },
                                json.optString("pass").ifBlank { null },
                                json.optString("ip").ifBlank { null },
                                SessionPorts.fromJson(json),
                            )
                        } catch (e: Exception) {
                            onLog(
                                context.getString(
                                    R.string.ble_secure_cred_parse_failed,
                                    e.message ?: e.javaClass.simpleName,
                                ),
                            )
                            finish(null, null, null)
                        }
                    } else {
                        onLog(context.getString(R.string.ble_secure_cred_read_failed, status))
                        finish(null, null, null)
                    }
                    g.disconnect()
                }

                BleConstants.CRED_CHAR_UUID -> {
                    if (status == BluetoothGatt.GATT_SUCCESS) {
                        try {
                            @Suppress("DEPRECATION")
                            val json = JSONObject(String(characteristic.value ?: ByteArray(0), Charsets.UTF_8))
                            finish(
                                json.optString("ssid").ifBlank { null },
                                json.optString("pass").ifBlank { null },
                                json.optString("ip").ifBlank { null },
                                SessionPorts.fromJson(json),
                            )
                        } catch (_: Exception) {
                            onLog(context.getString(R.string.ble_cred_parse_failed))
                            finish(null, null, null)
                        }
                    } else {
                        finish(null, null, null)
                    }
                    g.disconnect()
                }
            }
        }

        @SuppressLint("MissingPermission")
        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        override fun onCharacteristicWrite(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            if (g !== gatt) return
            if (characteristic.uuid == BleConstants.HOST_REQUEST_CHAR_UUID) {
                if (status != BluetoothGatt.GATT_SUCCESS && hostRequestPayload.size > 1 && !hostRequestFellBack) {
                    // Profile payload write rejected (small MTU / stack quirk) — the request itself
                    // matters more than the intro card, retry with the minimal 1-byte write.
                    hostRequestFellBack = true
                    hostRequestPayload = byteArrayOf(1)
                    writeHostRequest(g)
                    return
                }
                finishHostRequest(status == BluetoothGatt.GATT_SUCCESS)
                g.disconnect()
                return
            }
            if (characteristic.uuid == BleConstants.PROFILE_CHUNK_OFFSET_CHAR_UUID) {
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    readProfileChunk(g)
                } else {
                    onLog(context.getString(R.string.ble_profile_offset_write_failed, status))
                    if (profileOnly) { finishProfileOnly(pendingProfile); g.disconnect() } else readHostKey(g)
                }
                return
            }
            if (characteristic.uuid != BleConstants.CLIENT_KEY_CHAR_UUID) return
            if (status == BluetoothGatt.GATT_SUCCESS) {
                pendingPairingCode?.let { onLog(context.getString(R.string.ble_pairing_code_client, it)) }
                readSecureCred(g)
            } else {
                onLog(context.getString(R.string.ble_client_key_write_failed, status))
                readCred(g)
            }
        }
    }

    /**
     * The presence server and the direct-connect host server both register [BleConstants.SERVICE_UUID]
     * in the peer's device-wide GATT database, and `getService()` returns whichever instance was
     * registered first — an ordering that differs across Android versions/OEMs (Mi 10 hosting
     * consistently listed the presence instance first, so credential reads always missed). Always
     * pick the service instance that actually carries the characteristic this step needs.
     */
    private fun characteristicOn(
        g: BluetoothGatt,
        charUuid: java.util.UUID,
    ): BluetoothGattCharacteristic? =
        g.services.asSequence()
            .filter { it.uuid == BleConstants.SERVICE_UUID }
            .mapNotNull { it.getCharacteristic(charUuid) }
            .firstOrNull()

    @SuppressLint("MissingPermission")
    private fun writeHostRequest(g: BluetoothGatt) {
        val reqChar = characteristicOn(g, BleConstants.HOST_REQUEST_CHAR_UUID)
        if (reqChar == null) {
            finishHostRequest(false)
            g.disconnect()
            return
        }
        @Suppress("DEPRECATION")
        reqChar.value = hostRequestPayload
        @Suppress("DEPRECATION")
        if (!g.writeCharacteristic(reqChar)) {
            if (hostRequestPayload.size > 1 && !hostRequestFellBack) {
                hostRequestFellBack = true
                hostRequestPayload = byteArrayOf(1)
                @Suppress("DEPRECATION")
                reqChar.value = hostRequestPayload
                @Suppress("DEPRECATION")
                if (g.writeCharacteristic(reqChar)) return
            }
            finishHostRequest(false)
            g.disconnect()
        }
    }

    @SuppressLint("MissingPermission")
    private fun readHostKey(g: BluetoothGatt) {
        val hostKey = characteristicOn(g, BleConstants.HOST_KEY_CHAR_UUID)
        if (hostKey == null) {
            readCred(g)
        } else {
            @Suppress("DEPRECATION")
            g.readCharacteristic(hostKey)
        }
    }

    @SuppressLint("MissingPermission")
    private fun writeProfileChunkOffset(g: BluetoothGatt, offset: Int) {
        val offsetChar = characteristicOn(g, BleConstants.PROFILE_CHUNK_OFFSET_CHAR_UUID)
        if (offsetChar == null) {
            readHostKey(g)
            return
        }
        val value = byteArrayOf(
            ((offset ushr 24) and 0xff).toByte(),
            ((offset ushr 16) and 0xff).toByte(),
            ((offset ushr 8) and 0xff).toByte(),
            (offset and 0xff).toByte(),
        )
        @Suppress("DEPRECATION")
        offsetChar.value = value
        @Suppress("DEPRECATION")
        if (!g.writeCharacteristic(offsetChar)) {
            onLog(context.getString(R.string.ble_profile_offset_not_started))
            readHostKey(g)
        }
    }

    @SuppressLint("MissingPermission")
    private fun readProfileChunk(g: BluetoothGatt) {
        val chunk = characteristicOn(g, BleConstants.PROFILE_CHUNK_CHAR_UUID)
        if (chunk == null) {
            readHostKey(g)
            return
        }
        @Suppress("DEPRECATION")
        if (!g.readCharacteristic(chunk)) {
            onLog(context.getString(R.string.ble_profile_chunk_not_started))
            readHostKey(g)
        }
    }

    @SuppressLint("MissingPermission")
    private fun writeClientKey(g: BluetoothGatt) {
        val clientKey = characteristicOn(g, BleConstants.CLIENT_KEY_CHAR_UUID)
        val publicKey = pendingKeyPair?.public?.encoded
        if (clientKey == null || publicKey == null) {
            readCred(g)
            return
        }
        // Present the grant nonce with the key so the host can bind credentials to OUR consented
        // request (v2 layout). Without a nonce, send the legacy raw key (diagnostics hosts).
        val payload = sessionNonce?.let { nonceHex ->
            byteArrayOf(BleConstants.CLIENT_KEY_VERSION) + PeerIdentity.hexToBytes(nonceHex) + publicKey
        } ?: publicKey
        @Suppress("DEPRECATION")
        clientKey.value = payload
        @Suppress("DEPRECATION")
        if (!g.writeCharacteristic(clientKey)) {
            onLog(context.getString(R.string.ble_client_key_not_started))
            readCred(g)
        }
    }

    @SuppressLint("MissingPermission")
    private fun readSecureCred(g: BluetoothGatt) {
        val secureCred = characteristicOn(g, BleConstants.SECURE_CRED_CHAR_UUID)
        if (secureCred == null) {
            readCred(g)
        } else {
            @Suppress("DEPRECATION")
            g.readCharacteristic(secureCred)
        }
    }

    @SuppressLint("MissingPermission")
    private fun readCred(g: BluetoothGatt) {
        val cred = characteristicOn(g, BleConstants.CRED_CHAR_UUID)
        if (cred == null) {
            onLog(context.getString(R.string.ble_no_credential_service))
            finish(null, null, null)
            g.disconnect()
        } else {
            @Suppress("DEPRECATION")
            g.readCharacteristic(cred)
        }
    }

    @SuppressLint("MissingPermission")
    fun closeGatt() {
        try {
            gatt?.close()
        } catch (_: Exception) {
        }
        gatt = null
    }

    fun release() {
        stopScan()
        closeGatt()
    }

    companion object {
        private const val TAG = "LocalConnect.BLE"
        private const val PROFILE_PROGRESS_STEP = 4 * 1024
        private const val PROFILE_ONLY_TIMEOUT_MS = 12_000L
        private const val HOST_REQUEST_TIMEOUT_MS = 10_000L
    }
}
