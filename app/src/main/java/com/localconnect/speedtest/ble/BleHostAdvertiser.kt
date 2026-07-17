package com.localconnect.speedtest.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.Context
import android.os.ParcelUuid
import android.util.Log
import com.localconnect.speedtest.R
import com.localconnect.speedtest.transport.SessionPorts
import org.json.JSONObject
import java.security.KeyPair
import java.util.concurrent.ConcurrentHashMap

/**
 * 主机端 BLE：对外广播"我在这里"（SERVICE_UUID + 昵称），
 * 并通过 GATT 只读特征把 Wi-Fi Direct 入群凭据发给点选了自己的客户端。
 */
class BleHostAdvertiser(
    private val context: Context,
    private val onLog: (String) -> Unit,
) {
    private val btManager =
        context.applicationContext.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private var advertiser: BluetoothLeAdvertiser? = null
    private var advertiseCallback: AdvertiseCallback? = null
    private var gattServer: BluetoothGattServer? = null
    private var pendingDisplayName: String? = null

    @Volatile
    private var credentialsJson: ByteArray = ByteArray(0)

    @Volatile
    private var profileJson: ByteArray = ByteArray(0)

    @Volatile
    private var legacyProfileJson: ByteArray = ByteArray(0)

    @Volatile
    private var keyPair: KeyPair? = null
    private val sessionKeys = ConcurrentHashMap<String, ByteArray>()
    private val profileOffsets = ConcurrentHashMap<String, Int>()

    @Volatile
    private var allowedNonce: ByteArray? = null

    @Volatile
    private var allowanceArmedAt = 0L

    @Volatile
    private var allowanceConsumed = false

    @SuppressLint("MissingPermission")
    fun start(
        displayName: String,
        ssid: String,
        passphrase: String,
        hostIp: String,
        ports: SessionPorts,
        previewJson: String,
        /**
         * One-shot credential grant: when set, only the requester who presented this nonce in the
         * consent request can complete the key exchange and read the Wi-Fi credentials — and only
         * once, within [ALLOWANCE_TTL_MS]. Null = diagnostics mode (open, legacy behavior).
         */
        grantNonce: String? = null,
    ) {
        stop()
        allowedNonce = grantNonce?.let { runCatching { PeerIdentity.hexToBytes(it) }.getOrNull() }
        allowanceArmedAt = System.currentTimeMillis()
        allowanceConsumed = false
        val adapter = btManager.adapter
        if (adapter == null || !adapter.isEnabled) {
            Log.w(TAG, "advertiser role=host state=unavailable reason=bluetooth_off")
            onLog(context.getString(R.string.ble_bluetooth_off_advertise))
            return
        }
        credentialsJson = JSONObject().apply {
            put("ssid", ssid)
            put("pass", passphrase)
            put("ip", hostIp)
            put("name", displayName)
        }.also { ports.putInto(it) }.toString().toByteArray(Charsets.UTF_8)
        profileJson = previewJson.toByteArray(Charsets.UTF_8)
        legacyProfileJson = runCatching {
            stripLegacyProfile(previewJson).toByteArray(Charsets.UTF_8)
        }.getOrDefault(profileJson)
        keyPair = BleCrypto.newKeyPair()
        sessionKeys.clear()
        profileOffsets.clear()
        onLog(context.getString(R.string.ble_payload_ready, profileJson.size, credentialsJson.size))
        Log.i(
            TAG,
            "advertiser role=host state=start_requested profileBytes=${profileJson.size} " +
                "credentialBytes=${credentialsJson.size} grantBound=${allowedNonce != null}",
        )

        try {
            gattServer = btManager.openGattServer(context.applicationContext, gattCallback)
            if (gattServer == null) {
                failStart("gatt_open_failed")
                return
            }
            val service = BluetoothGattService(
                BleConstants.SERVICE_UUID,
                BluetoothGattService.SERVICE_TYPE_PRIMARY,
            )
            service.addCharacteristic(
                BluetoothGattCharacteristic(
                    BleConstants.CRED_CHAR_UUID,
                    BluetoothGattCharacteristic.PROPERTY_READ,
                    BluetoothGattCharacteristic.PERMISSION_READ,
                )
            )
            service.addCharacteristic(
                BluetoothGattCharacteristic(
                    BleConstants.HOST_KEY_CHAR_UUID,
                    BluetoothGattCharacteristic.PROPERTY_READ,
                    BluetoothGattCharacteristic.PERMISSION_READ,
                )
            )
            service.addCharacteristic(
                BluetoothGattCharacteristic(
                    BleConstants.CLIENT_KEY_CHAR_UUID,
                    BluetoothGattCharacteristic.PROPERTY_WRITE,
                    BluetoothGattCharacteristic.PERMISSION_WRITE,
                )
            )
            service.addCharacteristic(
                BluetoothGattCharacteristic(
                    BleConstants.SECURE_CRED_CHAR_UUID,
                    BluetoothGattCharacteristic.PROPERTY_READ,
                    BluetoothGattCharacteristic.PERMISSION_READ,
                )
            )
            service.addCharacteristic(
                BluetoothGattCharacteristic(
                    BleConstants.PROFILE_CHAR_UUID,
                    BluetoothGattCharacteristic.PROPERTY_READ,
                    BluetoothGattCharacteristic.PERMISSION_READ,
                )
            )
            service.addCharacteristic(
                BluetoothGattCharacteristic(
                    BleConstants.PROFILE_CHUNK_OFFSET_CHAR_UUID,
                    BluetoothGattCharacteristic.PROPERTY_WRITE,
                    BluetoothGattCharacteristic.PERMISSION_WRITE,
                )
            )
            service.addCharacteristic(
                BluetoothGattCharacteristic(
                    BleConstants.PROFILE_CHUNK_CHAR_UUID,
                    BluetoothGattCharacteristic.PROPERTY_READ,
                    BluetoothGattCharacteristic.PERMISSION_READ,
                )
            )
            // Do not expose a connectable address until every credential/profile characteristic
            // is registered. Some phones discover immediately and otherwise cache an empty service.
            pendingDisplayName = displayName
            if (!gattServer!!.addService(service)) {
                pendingDisplayName = null
                failStart("gatt_service_add_rejected")
            }
        } catch (e: SecurityException) {
            Log.e(TAG, "advertiser role=host state=start_failed reason=permission")
            onLog(context.getString(R.string.ble_advertise_permission_missing, e.message ?: e.javaClass.simpleName))
        }
    }

    @SuppressLint("MissingPermission")
    fun stop() {
        val wasStarted = advertiseCallback != null
        try {
            advertiseCallback?.let { advertiser?.stopAdvertising(it) }
        } catch (_: Exception) {
        }
        advertiseCallback = null
        pendingDisplayName = null
        try {
            gattServer?.close()
        } catch (_: Exception) {
        }
        gattServer = null
        keyPair = null
        sessionKeys.clear()
        profileOffsets.clear()
        if (wasStarted) Log.i(TAG, "advertiser role=host state=stopped")
    }

    private fun failStart(reason: String) {
        Log.e(TAG, "advertiser role=host state=start_failed reason=$reason")
        onLog(context.getString(R.string.ble_advertise_failed, -1))
    }

    @SuppressLint("MissingPermission")
    private fun startAdvertising(displayName: String) {
        val leAdvertiser = btManager.adapter?.bluetoothLeAdvertiser
        if (leAdvertiser == null) {
            Log.w(TAG, "advertiser role=host state=unavailable reason=no_peripheral_support")
            onLog(context.getString(R.string.ble_peripheral_unsupported))
            return
        }
        advertiser = leAdvertiser
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setConnectable(true)
            .build()
        val data = AdvertiseData.Builder()
            .addServiceUuid(ParcelUuid(BleConstants.SERVICE_UUID))
            .addManufacturerData(
                BleConstants.ROUTING_MANUFACTURER_ID,
                PeerIdentity.packRouting(context, PeerIdentity.Role.HOST),
            )
            .setIncludeDeviceName(false)
            .build()
        val identity = PeerIdentity.pack(context, displayName, PeerIdentity.Role.HOST)
        val scanResponse = AdvertiseData.Builder()
            .addManufacturerData(BleConstants.IDENTITY_MANUFACTURER_ID, identity)
            .build()
        val cb = object : AdvertiseCallback() {
            override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
                if (advertiseCallback !== this) return
                Log.i(TAG, "advertiser role=host state=started identityBytes=${identity.size}")
                onLog(context.getString(R.string.ble_advertising))
            }

            override fun onStartFailure(errorCode: Int) {
                if (advertiseCallback !== this) return
                Log.e(TAG, "advertiser role=host state=start_failed errorCode=$errorCode identityBytes=${identity.size}")
                onLog(context.getString(R.string.ble_advertise_failed, errorCode))
            }
        }
        advertiseCallback = cb
        leAdvertiser.startAdvertising(settings, data, scanResponse, cb)
    }

    private val gattCallback = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService) {
            if (service.uuid != BleConstants.SERVICE_UUID) return
            val displayName = pendingDisplayName ?: return
            pendingDisplayName = null
            Log.i(TAG, "gatt role=host state=service_added status=$status")
            if (status == BluetoothGatt.GATT_SUCCESS) startAdvertising(displayName)
            else failStart("gatt_service_add_$status")
        }

        @SuppressLint("MissingPermission")
        override fun onCharacteristicReadRequest(
            device: BluetoothDevice,
            requestId: Int,
            offset: Int,
            characteristic: BluetoothGattCharacteristic,
        ) {
            try {
                val source = when (characteristic.uuid) {
                    BleConstants.CRED_CHAR_UUID -> JSONObject()
                        .put("error", "secure_credentials_required")
                        .toString()
                        .toByteArray(Charsets.UTF_8)
                    BleConstants.PROFILE_CHAR_UUID -> legacyProfileJson
                    BleConstants.PROFILE_CHUNK_CHAR_UUID -> {
                        val start = profileOffsets[device.address] ?: 0
                        if (start >= profileJson.size) ByteArray(0)
                        else profileJson.copyOfRange(
                            start,
                            (start + BleConstants.PROFILE_CHUNK_BYTES).coerceAtMost(profileJson.size),
                        )
                    }
                    BleConstants.HOST_KEY_CHAR_UUID -> keyPair?.public?.encoded
                    BleConstants.SECURE_CRED_CHAR_UUID -> {
                        val key = sessionKeys[device.address]
                        if (key == null) null else BleCrypto.encryptJson(
                            key,
                            String(credentialsJson, Charsets.UTF_8),
                        )
                    }
                    else -> null
                }
                if (source == null) {
                    gattServer?.sendResponse(
                        device, requestId, BluetoothGatt.GATT_FAILURE, 0, ByteArray(0),
                    )
                    return
                }
                // 标准 read-long 模式：返回 offset 到末尾，协议栈按 MTU 截取并处理续读。
                // 载荷已保证 ≤512B（ATT 特征值硬上限），完整可读。
                val value = if (offset >= source.size) {
                    ByteArray(0)
                } else {
                    source.copyOfRange(offset, source.size)
                }
                gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value)
                // One-shot: the armed grant is spent on the first successful credential read;
                // no further key exchanges will be honored for this hosting session.
                if (characteristic.uuid == BleConstants.SECURE_CRED_CHAR_UUID && allowedNonce != null) {
                    allowanceConsumed = true
                }
                if (offset == 0) {
                    val what = when (characteristic.uuid) {
                        BleConstants.PROFILE_CHAR_UUID -> context.getString(R.string.ble_kind_profile)
                        BleConstants.PROFILE_CHUNK_CHAR_UUID -> context.getString(R.string.ble_kind_profile_chunk)
                        BleConstants.HOST_KEY_CHAR_UUID -> context.getString(R.string.ble_kind_host_key)
                        BleConstants.SECURE_CRED_CHAR_UUID -> context.getString(R.string.ble_kind_secure_cred)
                        else -> context.getString(R.string.ble_kind_legacy)
                    }
                    onLog(context.getString(R.string.ble_sent_payload, what, source.size, device.address))
                }
            } catch (_: Throwable) {
                runCatching {
                    gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_FAILURE, offset, ByteArray(0))
                }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray,
        ) {
            try {
                if (characteristic.uuid == BleConstants.PROFILE_CHUNK_OFFSET_CHAR_UUID) {
                    val nextOffset = if (value.size >= 4) {
                        ((value[0].toInt() and 0xff) shl 24) or
                            ((value[1].toInt() and 0xff) shl 16) or
                            ((value[2].toInt() and 0xff) shl 8) or
                            (value[3].toInt() and 0xff)
                    } else {
                        0
                    }
                    profileOffsets[device.address] = nextOffset.coerceAtLeast(0)
                    if (responseNeeded) {
                        gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, ByteArray(0))
                    }
                    return
                }
                if (characteristic.uuid != BleConstants.CLIENT_KEY_CHAR_UUID || offset != 0) {
                    if (responseNeeded) {
                        gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_FAILURE, offset, ByteArray(0))
                    }
                    return
                }
                // Credential grant gate: v2 payloads carry [0x02][8B nonce][public key]. When a
                // grant nonce is armed (on-demand host), the nonce must match the consented
                // request, be unconsumed, and be fresh — anyone else nearby gets GATT_FAILURE
                // instead of a key exchange. Legacy raw-key writes only pass in diagnostics mode.
                var keyBytes = value
                val gate = allowedNonce
                var nonceOk = gate == null
                if (value.isNotEmpty() && value[0] == BleConstants.CLIENT_KEY_VERSION && value.size > 1 + NONCE_BYTES) {
                    val nonce = value.copyOfRange(1, 1 + NONCE_BYTES)
                    keyBytes = value.copyOfRange(1 + NONCE_BYTES, value.size)
                    if (gate != null) nonceOk = nonce.contentEquals(gate)
                }
                val fresh = gate == null ||
                    (!allowanceConsumed && System.currentTimeMillis() - allowanceArmedAt < ALLOWANCE_TTL_MS)
                if (!nonceOk || !fresh) {
                    onLog(context.getString(R.string.ble_grant_rejected, device.address))
                    if (responseNeeded) {
                        gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_FAILURE, offset, ByteArray(0))
                    }
                    return
                }
                val local = keyPair
                val ok = try {
                    if (local == null) false
                    else {
                        val aesKey = BleCrypto.deriveAesKey(local, keyBytes)
                        sessionKeys[device.address] = aesKey
                        onLog(
                            context.getString(
                                R.string.ble_pairing_code_host,
                                BleCrypto.pairingCode(aesKey),
                                device.address,
                            ),
                        )
                        true
                    }
                } catch (e: Exception) {
                    onLog(context.getString(R.string.ble_ecdh_failed, e.message ?: e.javaClass.simpleName))
                    false
                }
                if (responseNeeded) {
                    gattServer?.sendResponse(
                        device,
                        requestId,
                        if (ok) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_FAILURE,
                        offset,
                        ByteArray(0),
                    )
                }
            } catch (_: Throwable) {
                if (responseNeeded) {
                    runCatching {
                        gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_FAILURE, offset, ByteArray(0))
                    }
                }
            }
        }
    }

    /**
     * toPreviewJson() 的字段截断是按 UTF-16 code unit 计数（.take(n)），不是按字节，
     * 所以一份填满的中文资料即便去掉所有媒体/prompt 音频，仍可能超过 ATT 512B 硬上限
     * （例如仅 1 条 prompt 回答就能实测超限）。这里在去媒体之后，按字节预算逐步丢弃
     * 次要文字字段，最后对 name 做硬性 UTF-8 字节截断兜底，保证结果始终 ≤ 预算。
     */
    private fun stripLegacyProfile(json: String): String {
        val obj = JSONObject(json)
        obj.remove("avatar")
        obj.remove("media")
        obj.remove("blocks")
        obj.remove("prompts")
        val optionalFields = arrayOf("bio", "interests", "school", "work", "lookingFor", "faith")
        for (field in optionalFields) {
            if (byteSize(obj) <= LEGACY_PROFILE_MAX_BYTES) break
            obj.remove(field)
        }
        if (byteSize(obj) > LEGACY_PROFILE_MAX_BYTES) {
            obj.put("name", truncateUtf8Bytes(obj.optString("name"), NAME_FALLBACK_MAX_BYTES))
        }
        return obj.toString()
    }

    private fun byteSize(obj: JSONObject): Int = obj.toString().toByteArray(Charsets.UTF_8).size

    /** UTF-8 安全截断，供任意字段的最后兜底使用 */
    private fun truncateUtf8Bytes(value: String, maxBytes: Int): String {
        var s = value
        while (s.isNotEmpty() && s.toByteArray(Charsets.UTF_8).size > maxBytes) {
            s = s.dropLast(1)
        }
        return s
    }

    companion object {
        private const val TAG = "LocalConnect.BLE"

        /** GATT 单次响应留出协议余量，避免撞上 ATT 512B 上限 */
        private const val LEGACY_PROFILE_MAX_BYTES = 480
        private const val NAME_FALLBACK_MAX_BYTES = 24
        private const val NONCE_BYTES = 8

        /** An armed credential grant expires if the requester doesn't claim it in time. */
        private const val ALLOWANCE_TTL_MS = 120_000L
    }
}
