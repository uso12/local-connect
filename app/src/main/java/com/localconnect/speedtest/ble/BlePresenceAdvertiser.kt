package com.localconnect.speedtest.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.Context
import android.os.ParcelUuid
import android.os.SystemClock
import android.util.Log
import com.localconnect.speedtest.R

/**
 * Lightweight "I'm here" presence advertiser: broadcasts the service UUID + nickname and serves the
 * profile preview (avatar thumbnail) over GATT — **without creating a Wi-Fi Direct group or handing
 * out credentials**. This is what lets a device be discoverable and scan for others at the same time
 * (Wi-Fi Direct's GO/client exclusivity only applies once a real group exists).
 *
 * When a peer commits to connecting it writes [BleConstants.HOST_REQUEST_CHAR_UUID]; we surface that
 * via [onHostRequested] so the host role can be spun up on demand (by launching the existing host
 * flow, which brings up its own credential-serving advertiser).
 */
class BlePresenceAdvertiser(
    private val context: Context,
    private val onLog: (String) -> Unit,
    /** [requesterJson]: stripped profile JSON of the requester carried in the write (null if absent). */
    private val onHostRequested: (deviceAddress: String, requesterJson: String?) -> Unit,
) {
    private val btManager =
        context.applicationContext.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private var advertiser: BluetoothLeAdvertiser? = null
    private var advertiseCallback: AdvertiseCallback? = null
    private var gattServer: BluetoothGattServer? = null
    private var pendingDisplayName: String? = null

    private val healthLock = Any()
    private var advertiserState = AdvertiserState.STOPPED
    private var stateChangedAtMs = SystemClock.elapsedRealtime()
    private var completedProfileGeneration = 0L
    private var lastProfileCompletedAtMs = 0L
    private var lastClientDisconnectedAtMs = 0L
    private val connectedClients = HashSet<String>()
    private val completedProfileClients = HashSet<String>()

    @Volatile
    private var profileJson: ByteArray = ByteArray(0)
    private val profileOffsets = HashMap<String, Int>()

    @SuppressLint("MissingPermission")
    fun start(displayName: String, previewJson: String) {
        stop()
        updateState(AdvertiserState.STARTING)
        val adapter = btManager.adapter
        if (adapter == null || !adapter.isEnabled) {
            updateState(AdvertiserState.FAILED)
            Log.w(TAG, "advertiser role=presence state=unavailable reason=bluetooth_off")
            onLog(context.getString(R.string.ble_bluetooth_off_advertise))
            return
        }
        profileJson = previewJson.toByteArray(Charsets.UTF_8)
        profileOffsets.clear()
        synchronized(healthLock) { completedProfileClients.clear() }
        Log.i(TAG, "advertiser role=presence state=start_requested profileBytes=${profileJson.size}")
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
            service.addCharacteristic(
                BluetoothGattCharacteristic(
                    BleConstants.HOST_REQUEST_CHAR_UUID,
                    BluetoothGattCharacteristic.PROPERTY_WRITE,
                    BluetoothGattCharacteristic.PERMISSION_WRITE,
                )
            )
            // addService is asynchronous. Advertising before onServiceAdded lets a scanner connect
            // to an address whose characteristics do not exist yet, producing a slow failed retry.
            pendingDisplayName = displayName
            if (!gattServer!!.addService(service)) {
                pendingDisplayName = null
                failStart("gatt_service_add_rejected")
            }
        } catch (e: SecurityException) {
            updateState(AdvertiserState.FAILED)
            Log.e(TAG, "advertiser role=presence state=start_failed reason=permission")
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
        profileOffsets.clear()
        synchronized(healthLock) {
            connectedClients.clear()
            completedProfileClients.clear()
        }
        updateState(AdvertiserState.STOPPED)
        if (wasStarted) Log.i(TAG, "advertiser role=presence state=stopped")
    }

    internal fun healthSnapshot(): AdvertiserHealthSnapshot = synchronized(healthLock) {
        AdvertiserHealthSnapshot(
            state = advertiserState,
            stateChangedAtMs = stateChangedAtMs,
            completedProfileGeneration = completedProfileGeneration,
            lastProfileCompletedAtMs = lastProfileCompletedAtMs,
            connectedClients = connectedClients.size,
            lastClientDisconnectedAtMs = lastClientDisconnectedAtMs,
        )
    }

    private fun updateState(state: AdvertiserState) {
        synchronized(healthLock) {
            advertiserState = state
            stateChangedAtMs = SystemClock.elapsedRealtime()
        }
    }

    private fun failStart(reason: String) {
        updateState(AdvertiserState.FAILED)
        Log.e(TAG, "advertiser role=presence state=start_failed reason=$reason")
        onLog(context.getString(R.string.ble_advertise_failed, -1))
    }

    @SuppressLint("MissingPermission")
    private fun startAdvertising(displayName: String) {
        val leAdvertiser = btManager.adapter?.bluetoothLeAdvertiser
        if (leAdvertiser == null) {
            updateState(AdvertiserState.FAILED)
            Log.w(TAG, "advertiser role=presence state=unavailable reason=no_peripheral_support")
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
                PeerIdentity.packRouting(context, PeerIdentity.Role.PRESENCE),
            )
            .setIncludeDeviceName(false)
            .build()
        val identity = PeerIdentity.pack(context, displayName, PeerIdentity.Role.PRESENCE)
        val scanResponse = AdvertiseData.Builder()
            .addManufacturerData(BleConstants.IDENTITY_MANUFACTURER_ID, identity)
            .build()
        val cb = object : AdvertiseCallback() {
            override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
                if (advertiseCallback !== this) return
                updateState(AdvertiserState.STARTED)
                Log.i(TAG, "advertiser role=presence state=started identityBytes=${identity.size}")
                onLog(context.getString(R.string.ble_advertising))
            }

            override fun onStartFailure(errorCode: Int) {
                if (advertiseCallback !== this) return
                updateState(AdvertiserState.FAILED)
                Log.e(TAG, "advertiser role=presence state=start_failed errorCode=$errorCode identityBytes=${identity.size}")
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
            Log.i(TAG, "gatt role=presence state=service_added status=$status")
            if (status == BluetoothGatt.GATT_SUCCESS) startAdvertising(displayName)
            else failStart("gatt_service_add_$status")
        }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            synchronized(healthLock) {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    connectedClients += device.address
                    completedProfileClients -= device.address
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    connectedClients -= device.address
                    completedProfileClients -= device.address
                    lastClientDisconnectedAtMs = SystemClock.elapsedRealtime()
                }
            }
            Log.i(
                TAG,
                "gatt role=presence state=${if (newState == BluetoothProfile.STATE_CONNECTED) "connected" else "disconnected"} " +
                    "status=$status clients=${healthSnapshot().connectedClients}",
            )
        }

        @SuppressLint("MissingPermission")
        override fun onCharacteristicReadRequest(
            device: BluetoothDevice,
            requestId: Int,
            offset: Int,
            characteristic: BluetoothGattCharacteristic,
        ) {
            try {
                if (characteristic.uuid != BleConstants.PROFILE_CHUNK_CHAR_UUID) {
                    gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_FAILURE, 0, ByteArray(0))
                    return
                }
                val start = profileOffsets[device.address] ?: 0
                val source = if (start >= profileJson.size) ByteArray(0) else profileJson.copyOfRange(
                    start,
                    (start + BleConstants.PROFILE_CHUNK_BYTES).coerceAtMost(profileJson.size),
                )
                val value = if (offset >= source.size) ByteArray(0) else source.copyOfRange(offset, source.size)
                gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value)
                if (start + source.size >= profileJson.size) markProfileCompleted(device.address)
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
                when (characteristic.uuid) {
                    BleConstants.PROFILE_CHUNK_OFFSET_CHAR_UUID -> {
                        val next = if (value.size >= 4) {
                            ((value[0].toInt() and 0xff) shl 24) or
                                ((value[1].toInt() and 0xff) shl 16) or
                                ((value[2].toInt() and 0xff) shl 8) or
                                (value[3].toInt() and 0xff)
                        } else 0
                        profileOffsets[device.address] = next.coerceAtLeast(0)
                        if (next <= 0) synchronized(healthLock) {
                            completedProfileClients -= device.address
                        }
                    }
                    BleConstants.HOST_REQUEST_CHAR_UUID -> {
                        Log.i(TAG, "host_request state=received payloadBytes=${value.size}")
                        onLog(context.getString(R.string.ble_host_requested, device.address))
                        val requesterJson = value.toString(Charsets.UTF_8)
                            .takeIf { it.startsWith("{") }   // legacy/minimal writes send a single byte
                        onHostRequested(device.address, requesterJson)
                    }
                }
                if (responseNeeded) {
                    gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, ByteArray(0))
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

    private fun markProfileCompleted(deviceAddress: String) {
        val generation = synchronized(healthLock) {
            if (!completedProfileClients.add(deviceAddress)) return
            completedProfileGeneration += 1
            lastProfileCompletedAtMs = SystemClock.elapsedRealtime()
            completedProfileGeneration
        }
        Log.i(TAG, "profile_serve state=complete generation=$generation bytes=${profileJson.size}")
    }

    companion object {
        private const val TAG = "LocalConnect.BLE"
    }

}
