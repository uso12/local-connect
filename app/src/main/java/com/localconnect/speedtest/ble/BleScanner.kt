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
    data class NearbyHost(val name: String, val rssi: Int, val device: BluetoothDevice)

    /** 一次 GATT 会话读回的完整信息，任一字段可能为 null（对方版本旧或读取失败）。 */
    data class HostInfo(
        val profileJson: String?,
        val ssid: String?,
        val pass: String?,
        val ip: String?,
        val pairingCode: String?,
    )

    private val btManager =
        context.applicationContext.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val handler = Handler(Looper.getMainLooper())
    private var scanner: BluetoothLeScanner? = null
    private var scanCallback: ScanCallback? = null
    private var gatt: BluetoothGatt? = null

    @SuppressLint("MissingPermission")
    fun scan(durationMs: Long, onFound: (NearbyHost) -> Unit, onDone: () -> Unit) {
        stopScan()
        val adapter = btManager.adapter
        if (adapter == null || !adapter.isEnabled) {
            onLog("蓝牙未开启——打开蓝牙后再扫描")
            onDone()
            return
        }
        val leScanner = adapter.bluetoothLeScanner
        if (leScanner == null) {
            onLog("BLE 扫描器不可用")
            onDone()
            return
        }
        scanner = leScanner
        val filter = ScanFilter.Builder()
            .setServiceUuid(ParcelUuid(BleConstants.SERVICE_UUID))
            .build()
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val nameBytes = result.scanRecord
                    ?.getServiceData(ParcelUuid(BleConstants.SERVICE_UUID))
                val name = nameBytes?.toString(Charsets.UTF_8)?.ifBlank { null }
                    ?: "未知用户"
                onFound(NearbyHost(name, result.rssi, result.device))
            }

            override fun onScanFailed(errorCode: Int) {
                onLog("BLE 扫描失败 (code $errorCode)")
            }
        }
        scanCallback = cb
        try {
            leScanner.startScan(listOf(filter), settings, cb)
            onLog("正在扫描附近的人…（${durationMs / 1000}s）")
        } catch (e: SecurityException) {
            onLog("蓝牙扫描权限缺失: ${e.message}")
            onDone()
            return
        }
        handler.postDelayed({
            stopScan()
            onDone()
        }, durationMs)
    }

    @SuppressLint("MissingPermission")
    fun stopScan() {
        handler.removeCallbacksAndMessages(null)
        try {
            scanCallback?.let { scanner?.stopScan(it) }
        } catch (_: Exception) {
        }
        scanCallback = null
    }

    // ---------- 单次 GATT 会话：先读资料预览，再读入群凭据 ----------

    private var finished = false
    private var pendingProfile: String? = null
    private var pendingProfileBytes = ByteArrayOutputStream()
    private var pendingProfileOffset = 0
    private var pendingKeyPair: KeyPair? = null
    private var pendingAesKey: ByteArray? = null
    private var pendingPairingCode: String? = null
    private var onInfo: ((HostInfo) -> Unit)? = null

    /**
     * GATT 连接主机并依次读取资料预览、入群凭据。回调在 binder 线程触发。
     * 任一读取失败不影响另一个：拿不到资料仍会尝试给出凭据，反之亦然。
     */
    @SuppressLint("MissingPermission")
    fun fetchHost(device: BluetoothDevice, onResult: (HostInfo) -> Unit) {
        closeGatt()
        finished = false
        pendingProfile = null
        pendingProfileBytes = ByteArrayOutputStream()
        pendingProfileOffset = 0
        pendingKeyPair = null
        pendingAesKey = null
        pendingPairingCode = null
        onInfo = onResult
        onLog("正在获取对方资料…")
        try {
            gatt = device.connectGatt(context.applicationContext, false, gattCallback)
        } catch (e: SecurityException) {
            onLog("蓝牙连接权限缺失: ${e.message}")
            finish(null, null, null)
        }
    }

    private fun finish(ssid: String?, pass: String?, ip: String?) {
        if (finished) return
        finished = true
        onInfo?.invoke(HostInfo(pendingProfile, ssid, pass, ip, pendingPairingCode))
    }

    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                // 默认 MTU 23 装不下资料/凭据 JSON，先协商到最大以减少 read-long 轮数
                if (!g.requestMtu(517)) g.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                finish(null, null, null)
                g.close()
            }
        }

        @SuppressLint("MissingPermission")
        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            g.discoverServices()
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val svc = g.getService(BleConstants.SERVICE_UUID)
            if (svc == null) {
                onLog("对方没有提供服务（App 版本不一致？）")
                finish(null, null, null)
                g.disconnect()
                return
            }
            val profChar = svc.getCharacteristic(BleConstants.PROFILE_CHAR_UUID)
            val chunkChar = svc.getCharacteristic(BleConstants.PROFILE_CHUNK_CHAR_UUID)
            val offsetChar = svc.getCharacteristic(BleConstants.PROFILE_CHUNK_OFFSET_CHAR_UUID)
            if (chunkChar != null && offsetChar != null) {
                writeProfileChunkOffset(g, 0)
            } else if (profChar != null) {
                @Suppress("DEPRECATION")
                g.readCharacteristic(profChar)
            } else {
                readHostKey(g)
            }
        }

        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        override fun onCharacteristicRead(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            when (characteristic.uuid) {
                BleConstants.PROFILE_CHAR_UUID -> {
                    if (status == BluetoothGatt.GATT_SUCCESS) {
                        @Suppress("DEPRECATION")
                        val raw = characteristic.value ?: ByteArray(0)
                        pendingProfile = String(raw, Charsets.UTF_8)
                        onLog("已收到对方资料（${raw.size}B）")
                    } else {
                        onLog("资料读取失败 (status $status)")
                    }
                    readHostKey(g)
                }

                BleConstants.PROFILE_CHUNK_CHAR_UUID -> {
                    if (status == BluetoothGatt.GATT_SUCCESS) {
                        @Suppress("DEPRECATION")
                        val raw = characteristic.value ?: ByteArray(0)
                        if (raw.isNotEmpty()) {
                            pendingProfileBytes.write(raw)
                            pendingProfileOffset += raw.size
                        }
                        if (raw.size == BleConstants.PROFILE_CHUNK_BYTES) {
                            writeProfileChunkOffset(g, pendingProfileOffset)
                        } else {
                            pendingProfile = String(pendingProfileBytes.toByteArray(), Charsets.UTF_8)
                            onLog("已收到对方资料（${pendingProfileBytes.size()}B，含头像预览）")
                            readHostKey(g)
                        }
                    } else {
                        onLog("资料分片读取失败 (status $status)")
                        readHostKey(g)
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
                            onLog("安全握手失败：${e.message ?: e.javaClass.simpleName}")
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
                            )
                        } catch (e: Exception) {
                            onLog("加密凭据解析失败：${e.message ?: e.javaClass.simpleName}")
                            finish(null, null, null)
                        }
                    } else {
                        onLog("加密凭据读取失败 (status $status)")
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
                            )
                        } catch (_: Exception) {
                            onLog("凭据解析失败（可能被 MTU 截断）")
                            finish(null, null, null)
                        }
                    } else {
                        finish(null, null, null)
                    }
                    g.disconnect()
                }
            }
        }

        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        override fun onCharacteristicWrite(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            if (characteristic.uuid == BleConstants.PROFILE_CHUNK_OFFSET_CHAR_UUID) {
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    readProfileChunk(g)
                } else {
                    onLog("资料分片 offset 写入失败 (status $status)")
                    readHostKey(g)
                }
                return
            }
            if (characteristic.uuid != BleConstants.CLIENT_KEY_CHAR_UUID) return
            if (status == BluetoothGatt.GATT_SUCCESS) {
                pendingPairingCode?.let { onLog("BLE 配对确认码 $it，请与主机日志一致") }
                readSecureCred(g)
            } else {
                onLog("客户端公钥写入失败 (status $status)")
                readCred(g)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun readHostKey(g: BluetoothGatt) {
        val hostKey = g.getService(BleConstants.SERVICE_UUID)
            ?.getCharacteristic(BleConstants.HOST_KEY_CHAR_UUID)
        if (hostKey == null) {
            readCred(g)
        } else {
            @Suppress("DEPRECATION")
            g.readCharacteristic(hostKey)
        }
    }

    @SuppressLint("MissingPermission")
    private fun writeProfileChunkOffset(g: BluetoothGatt, offset: Int) {
        val offsetChar = g.getService(BleConstants.SERVICE_UUID)
            ?.getCharacteristic(BleConstants.PROFILE_CHUNK_OFFSET_CHAR_UUID)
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
            onLog("资料分片 offset 写入未启动")
            readHostKey(g)
        }
    }

    @SuppressLint("MissingPermission")
    private fun readProfileChunk(g: BluetoothGatt) {
        val chunk = g.getService(BleConstants.SERVICE_UUID)
            ?.getCharacteristic(BleConstants.PROFILE_CHUNK_CHAR_UUID)
        if (chunk == null) {
            readHostKey(g)
            return
        }
        @Suppress("DEPRECATION")
        if (!g.readCharacteristic(chunk)) {
            onLog("资料分片读取未启动")
            readHostKey(g)
        }
    }

    @SuppressLint("MissingPermission")
    private fun writeClientKey(g: BluetoothGatt) {
        val clientKey = g.getService(BleConstants.SERVICE_UUID)
            ?.getCharacteristic(BleConstants.CLIENT_KEY_CHAR_UUID)
        val publicKey = pendingKeyPair?.public?.encoded
        if (clientKey == null || publicKey == null) {
            readCred(g)
            return
        }
        @Suppress("DEPRECATION")
        clientKey.value = publicKey
        @Suppress("DEPRECATION")
        if (!g.writeCharacteristic(clientKey)) {
            onLog("客户端公钥写入未启动")
            readCred(g)
        }
    }

    @SuppressLint("MissingPermission")
    private fun readSecureCred(g: BluetoothGatt) {
        val secureCred = g.getService(BleConstants.SERVICE_UUID)
            ?.getCharacteristic(BleConstants.SECURE_CRED_CHAR_UUID)
        if (secureCred == null) {
            readCred(g)
        } else {
            @Suppress("DEPRECATION")
            g.readCharacteristic(secureCred)
        }
    }

    @SuppressLint("MissingPermission")
    private fun readCred(g: BluetoothGatt) {
        val cred = g.getService(BleConstants.SERVICE_UUID)
            ?.getCharacteristic(BleConstants.CRED_CHAR_UUID)
        if (cred == null) {
            onLog("对方没有提供凭据服务")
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
}
