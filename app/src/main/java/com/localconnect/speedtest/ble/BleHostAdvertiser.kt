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
import com.localconnect.speedtest.R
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

    @SuppressLint("MissingPermission")
    fun start(
        displayName: String,
        ssid: String,
        passphrase: String,
        hostIp: String,
        previewJson: String,
    ) {
        stop()
        val adapter = btManager.adapter
        if (adapter == null || !adapter.isEnabled) {
            onLog(context.getString(R.string.ble_bluetooth_off_advertise))
            return
        }
        credentialsJson = JSONObject().apply {
            put("ssid", ssid)
            put("pass", passphrase)
            put("ip", hostIp)
            put("name", displayName)
        }.toString().toByteArray(Charsets.UTF_8)
        profileJson = previewJson.toByteArray(Charsets.UTF_8)
        legacyProfileJson = runCatching {
            JSONObject(previewJson).apply { remove("avatar") }.toString().toByteArray(Charsets.UTF_8)
        }.getOrDefault(profileJson)
        keyPair = BleCrypto.newKeyPair()
        sessionKeys.clear()
        profileOffsets.clear()
        onLog(context.getString(R.string.ble_payload_ready, profileJson.size, credentialsJson.size))

        try {
            gattServer = btManager.openGattServer(context.applicationContext, gattCallback)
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
            gattServer?.addService(service)

            val leAdvertiser = adapter.bluetoothLeAdvertiser
            if (leAdvertiser == null) {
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
                .setIncludeDeviceName(false)
                .build()
            val scanResponse = AdvertiseData.Builder()
                .addServiceData(ParcelUuid(BleConstants.SERVICE_UUID), truncateName(displayName))
                .build()
            val cb = object : AdvertiseCallback() {
                override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
                    onLog(context.getString(R.string.ble_advertising))
                }

                override fun onStartFailure(errorCode: Int) {
                    onLog(context.getString(R.string.ble_advertise_failed, errorCode))
                }
            }
            advertiseCallback = cb
            leAdvertiser.startAdvertising(settings, data, scanResponse, cb)
        } catch (e: SecurityException) {
            onLog(context.getString(R.string.ble_advertise_permission_missing, e.message ?: e.javaClass.simpleName))
        }
    }

    @SuppressLint("MissingPermission")
    fun stop() {
        try {
            advertiseCallback?.let { advertiser?.stopAdvertising(it) }
        } catch (_: Exception) {
        }
        advertiseCallback = null
        try {
            gattServer?.close()
        } catch (_: Exception) {
        }
        gattServer = null
        keyPair = null
        sessionKeys.clear()
        profileOffsets.clear()
    }

    private val gattCallback = object : BluetoothGattServerCallback() {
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
            } catch (_: SecurityException) {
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
            val local = keyPair
            val ok = try {
                if (local == null) false
                else {
                    val aesKey = BleCrypto.deriveAesKey(local, value)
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
        }
    }

    /** UTF-8 安全截断：中文昵称不会被截出半个字符 */
    private fun truncateName(name: String): ByteArray {
        var s = name
        while (s.isNotEmpty() && s.toByteArray(Charsets.UTF_8).size > BleConstants.MAX_NAME_BYTES) {
            s = s.dropLast(1)
        }
        return s.ifBlank { "?" }.toByteArray(Charsets.UTF_8)
    }
}
