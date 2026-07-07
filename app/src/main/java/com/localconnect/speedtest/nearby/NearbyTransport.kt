package com.localconnect.speedtest.nearby

import android.content.Context
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionsClient
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import com.localconnect.speedtest.client.SpeedTestClient
import com.localconnect.speedtest.net.Protocol
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

object NearbyTransport {
    private const val SERVICE_ID = "com.localconnect.speedtest.v3.nearby"
    private const val CHUNK = 24 * 1024

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var client: ConnectionsClient? = null
    private var connectedEndpointId: String? = null
    private var connectedEndpointName: String? = null
    private var onLog: ((String) -> Unit)? = null
    private var onHostSpeed: ((Double) -> Unit)? = null
    private var autoConnectName: String = "Android"
    private var isHost = false

    // Nearby callbacks arrive on a binder thread while tests run in coroutines.
    private val pings = ConcurrentHashMap<String, CompletableDeferred<Double>>()
    private val downloads = ConcurrentHashMap<String, TransferCounter>()
    private val uploads = ConcurrentHashMap<String, TransferCounter>()
    private val uploadResults = ConcurrentHashMap<String, CompletableDeferred<Long>>()

    data class Availability(val ok: Boolean, val message: String)

    fun availability(context: Context): Availability {
        val code = GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context)
        return if (code == ConnectionResult.SUCCESS) {
            Availability(true, "Google Play services available.")
        } else {
            Availability(false, "Google Nearby unavailable: Play services status $code.")
        }
    }

    fun init(context: Context, log: (String) -> Unit = {}) {
        client = Nearby.getConnectionsClient(context.applicationContext)
        onLog = log
    }

    fun isConnected(): Boolean = connectedEndpointId != null

    fun connectedName(): String? = connectedEndpointName

    fun startHost(context: Context, name: String, log: (String) -> Unit, speed: (Double) -> Unit) {
        init(context, log)
        isHost = true
        onHostSpeed = speed
        val available = availability(context)
        if (!available.ok) {
            log(available.message)
            return
        }
        log("Tip: Nearby needs Bluetooth ON; on Android 11 and below Location must also be ON.")
        client?.stopAdvertising()
        client?.startAdvertising(
            name,
            SERVICE_ID,
            lifecycleCallback,
            AdvertisingOptions.Builder().setStrategy(Strategy.P2P_STAR).build(),
        )?.addOnSuccessListener {
            log("Google Nearby host advertising: $name")
        }?.addOnFailureListener { e ->
            log("Google Nearby advertise failed: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    fun discoverAndConnect(
        context: Context,
        name: String,
        log: (String) -> Unit,
        onConnected: (String) -> Unit,
    ) {
        init(context, log)
        isHost = false
        autoConnectName = name
        val available = availability(context)
        if (!available.ok) {
            log(available.message)
            return
        }
        log("Tip: Nearby needs Bluetooth ON; on Android 11 and below Location must also be ON.")
        client?.stopDiscovery()
        client?.startDiscovery(
            SERVICE_ID,
            object : EndpointDiscoveryCallback() {
                override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
                    log("Found Nearby hoster: ${info.endpointName}; requesting connection.")
                    client?.requestConnection(autoConnectName, endpointId, lifecycleCallback)
                        ?.addOnFailureListener { e ->
                            log("Nearby connection request failed: " +
                                "${e.message ?: e.javaClass.simpleName}. Tap discover again.")
                        }
                    onConnected(info.endpointName)
                    client?.stopDiscovery()
                }

                override fun onEndpointLost(endpointId: String) {
                    log("Nearby hoster lost: $endpointId")
                }
            },
            DiscoveryOptions.Builder().setStrategy(Strategy.P2P_STAR).build(),
        )?.addOnSuccessListener {
            log("Google Nearby discovery started.")
        }?.addOnFailureListener { e ->
            log("Google Nearby discovery failed: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    fun stop() {
        client?.stopAdvertising()
        client?.stopDiscovery()
        client?.stopAllEndpoints()
        connectedEndpointId = null
        connectedEndpointName = null
        pings.clear()
        downloads.clear()
        uploads.clear()
        uploadResults.clear()
    }

    suspend fun ping(count: Int = Protocol.PING_COUNT): SpeedTestClient.PingStats =
        withContext(Dispatchers.Default) {
            val endpointId = connectedEndpointId ?: error("Nearby is not connected")
            val rtts = mutableListOf<Double>()
            repeat(count + 2) { index ->
                val id = UUID.randomUUID().toString()
                val deferred = CompletableDeferred<Double>()
                pings[id] = deferred
                val started = System.nanoTime()
                sendText(endpointId, "PING|$id|$started")
                val ms = try {
                    withTimeout(8000) { deferred.await() }
                } finally {
                    pings.remove(id)
                }
                if (index >= 2) rtts.add(ms)
                delay(80)
            }
            val jitter = if (rtts.size < 2) 0.0 else rtts.zipWithNext { a, b -> abs(b - a) }.average()
            SpeedTestClient.PingStats(rtts.min(), rtts.average(), rtts.max(), jitter)
        }

    suspend fun download(seconds: Int, onTick: (Double, Long, Double) -> Unit): Double =
        withContext(Dispatchers.Default) {
            val endpointId = connectedEndpointId ?: error("Nearby is not connected")
            val id = UUID.randomUUID().toString()
            val counter = TransferCounter(seconds, onTick)
            downloads[id] = counter
            sendText(endpointId, "DOWNLOAD|$id|$seconds")
            withTimeout((seconds + 10) * 1000L) { counter.done.await() }
        }

    suspend fun upload(seconds: Int, onTick: (Double, Long, Double) -> Unit): Double =
        withContext(Dispatchers.Default) {
            val endpointId = connectedEndpointId ?: error("Nearby is not connected")
            val id = UUID.randomUUID().toString()
            val result = CompletableDeferred<Long>()
            uploadResults[id] = result
            sendText(endpointId, "UPLOAD_BEGIN|$id|$seconds")
            val payload = ByteArray(CHUNK) { (it % 251).toByte() }
            var total = 0L
            var tickBytes = 0L
            val start = System.nanoTime()
            var lastTick = start
            val durationNs = seconds * 1_000_000_000L
            while (System.nanoTime() - start < durationNs) {
                sendBytes(endpointId, "UPLOAD_DATA|$id|", payload)
                total += payload.size
                tickBytes += payload.size
                val now = System.nanoTime()
                if (now - lastTick >= Protocol.TICK_NS) {
                    onTick(Protocol.mbps(tickBytes, now - lastTick), total, (now - start) / 1e9)
                    tickBytes = 0
                    lastTick = now
                }
                delay(8)
            }
            sendText(endpointId, "UPLOAD_END|$id")
            val hostBytes = withTimeout(8000) { result.await() }
            Protocol.mbps(hostBytes, System.nanoTime() - start)
        }

    private val lifecycleCallback = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            connectedEndpointName = info.endpointName
            onLog?.invoke("Nearby connection initiated with ${info.endpointName}; accepting.")
            client?.acceptConnection(endpointId, payloadCallback)
        }

        override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
            if (result.status.isSuccess) {
                connectedEndpointId = endpointId
                onLog?.invoke("Nearby connected: ${connectedEndpointName ?: endpointId.take(8)}")
            } else {
                val hint = if (isHost) "" else " Tap discover again."
                onLog?.invoke("Nearby connection failed: " +
                    "${result.status.statusMessage ?: result.status.statusCode}.$hint")
            }
        }

        override fun onDisconnected(endpointId: String) {
            connectedEndpointId = null
            connectedEndpointName = null
            onLog?.invoke("Nearby peer disconnected.")
        }
    }

    private val payloadCallback = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            val bytes = payload.asBytes() ?: return
            when {
                bytes.startsWith("PING|") -> {
                    sendText(endpointId, bytes.decodeToString().replaceFirst("PING|", "PONG|"))
                }
                bytes.startsWith("PONG|") -> {
                    val parts = bytes.decodeToString().split("|")
                    val id = parts.getOrNull(1) ?: return
                    val started = parts.getOrNull(2)?.toLongOrNull() ?: return
                    pings.remove(id)?.complete((System.nanoTime() - started) / 1e6)
                }
                bytes.startsWith("DOWNLOAD|") -> {
                    val parts = bytes.decodeToString().split("|")
                    val id = parts.getOrNull(1) ?: return
                    val seconds = parts.getOrNull(2)?.toIntOrNull() ?: return
                    startHostDownload(endpointId, id, seconds)
                }
                bytes.startsWith("DOWNLOAD_DATA|") -> {
                    val id = bytes.readIdAfter("DOWNLOAD_DATA|") ?: return
                    downloads[id]?.add(bytes.size)
                }
                bytes.startsWith("DOWNLOAD_END|") -> {
                    val id = bytes.decodeToString().split("|").getOrNull(1) ?: return
                    downloads.remove(id)?.finish()
                }
                bytes.startsWith("UPLOAD_BEGIN|") -> {
                    val id = bytes.decodeToString().split("|").getOrNull(1) ?: return
                    uploads[id] = TransferCounter(0) { mbps, _, _ -> onHostSpeed?.invoke(mbps) }
                }
                bytes.startsWith("UPLOAD_DATA|") -> {
                    val id = bytes.readIdAfter("UPLOAD_DATA|") ?: return
                    uploads[id]?.add(bytes.size)
                }
                bytes.startsWith("UPLOAD_END|") -> {
                    val id = bytes.decodeToString().split("|").getOrNull(1) ?: return
                    val total = uploads.remove(id)?.finishBytes() ?: 0L
                    sendText(endpointId, "UPLOAD_RESULT|$id|$total")
                    onHostSpeed?.invoke(0.0)
                }
                bytes.startsWith("UPLOAD_RESULT|") -> {
                    val parts = bytes.decodeToString().split("|")
                    val id = parts.getOrNull(1) ?: return
                    val total = parts.getOrNull(2)?.toLongOrNull() ?: return
                    uploadResults.remove(id)?.complete(total)
                }
            }
        }

        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) = Unit
    }

    private fun startHostDownload(endpointId: String, id: String, seconds: Int) {
        scope.launch {
            val payload = ByteArray(CHUNK) { (it % 251).toByte() }
            var tickBytes = 0L
            val start = System.nanoTime()
            var lastTick = start
            val durationNs = seconds * 1_000_000_000L
            while (System.nanoTime() - start < durationNs) {
                sendBytes(endpointId, "DOWNLOAD_DATA|$id|", payload)
                tickBytes += payload.size
                val now = System.nanoTime()
                if (now - lastTick >= Protocol.TICK_NS) {
                    onHostSpeed?.invoke(Protocol.mbps(tickBytes, now - lastTick))
                    tickBytes = 0
                    lastTick = now
                }
                delay(8)
            }
            sendText(endpointId, "DOWNLOAD_END|$id")
            onHostSpeed?.invoke(0.0)
        }
    }

    private fun sendText(endpointId: String, message: String) {
        client?.sendPayload(endpointId, Payload.fromBytes(message.toByteArray(StandardCharsets.UTF_8)))
    }

    private fun sendBytes(endpointId: String, prefix: String, payload: ByteArray) {
        val head = prefix.toByteArray(StandardCharsets.UTF_8)
        client?.sendPayload(endpointId, Payload.fromBytes(head + payload))
    }

    private fun ByteArray.startsWith(prefix: String): Boolean {
        val p = prefix.toByteArray(StandardCharsets.UTF_8)
        if (size < p.size) return false
        return p.indices.all { this[it] == p[it] }
    }

    private fun ByteArray.readIdAfter(prefix: String): String? {
        val text = decodeToString(0, minOf(size, prefix.length + 80))
        return text.removePrefix(prefix).substringBefore("|").ifBlank { null }
    }

    private class TransferCounter(
        private val seconds: Int,
        private val onTick: (Double, Long, Double) -> Unit,
    ) {
        val done = CompletableDeferred<Double>()
        private var total = 0L
        private var tickBytes = 0L
        private val start = System.nanoTime()
        private var lastTick = start

        fun add(bytes: Int) {
            total += bytes
            tickBytes += bytes
            val now = System.nanoTime()
            if (now - lastTick >= Protocol.TICK_NS) {
                onTick(Protocol.mbps(tickBytes, now - lastTick), total, (now - start) / 1e9)
                tickBytes = 0
                lastTick = now
            }
        }

        fun finish() {
            if (!done.isCompleted) done.complete(Protocol.mbps(total, System.nanoTime() - start))
        }

        fun finishBytes(): Long {
            finish()
            return total
        }
    }
}
