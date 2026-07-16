package com.localconnect.speedtest.chat

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import com.localconnect.speedtest.R
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

class RealtimeAudioCall(
    private val context: Context,
    private val isHost: Boolean,
    private val peerIp: String,
    private val mediaPort: Int = ChatProtocol.CALL_MEDIA_PORT,
    private val onState: (String) -> Unit,
) {
    private val running = AtomicBoolean(false)
    private val serverSockets = Collections.synchronizedList(mutableListOf<ServerSocket>())
    private var socket: Socket? = null
    private var recorder: AudioRecord? = null
    private var player: AudioTrack? = null
    // Keep hard references to the audio effects: create() without a reference lets GC finalize
    // (= release) them mid-call, which silently turns the echo canceller back off.
    private var echoCanceler: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var audioManager: AudioManager? = null
    private var previousAudioMode = AudioManager.MODE_NORMAL
    private var previousSpeakerphoneOn = false
    private var previousMicrophoneMute = false
    private val sentBytesWindow = AtomicLong(0)
    private val recvBytesWindow = AtomicLong(0)
    private val sentFramesWindow = AtomicLong(0)
    private val recvFramesWindow = AtomicLong(0)
    private val totalSentFrames = AtomicLong(0)
    private val totalRecvFrames = AtomicLong(0)
    private val totalDroppedFrames = AtomicLong(0)
    private val txPeakWindow = AtomicLong(0)
    private val rxPeakWindow = AtomicLong(0)
    private var lastStatusMs = 0L

    fun isRunning(): Boolean = running.get()

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (running.get()) return true
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            onState(context.getString(R.string.call_audio_no_permission))
            return false
        }
        return try {
            val minRecord = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            ).coerceAtLeast(FRAME_BYTES * 4)
            val minPlay = AudioTrack.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            ).coerceAtLeast(FRAME_BYTES * 8)
            recorder = AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.MIC)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build(),
                )
                .setBufferSizeInBytes(minRecord)
                .build()
            player = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build(),
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(minPlay)
                .build()
            recorder?.audioSessionId?.takeIf { it != AudioManager.ERROR }?.let { id ->
                runCatching {
                    if (AcousticEchoCanceler.isAvailable()) {
                        echoCanceler = AcousticEchoCanceler.create(id)?.also { it.enabled = true }
                    }
                    if (NoiseSuppressor.isAvailable()) {
                        noiseSuppressor = NoiseSuppressor.create(id)?.also { it.enabled = true }
                    }
                }
            }
            configureAudioRouting()
            running.set(true)
            recorder?.startRecording()
            player?.play()
            startTransport()
            reportStats(force = true)
            true
        } catch (e: Exception) {
            onState(context.getString(R.string.call_audio_start_failed, e.message ?: e.javaClass.simpleName))
            stop()
            false
        }
    }

    fun stop() {
        if (!running.getAndSet(false)) return
        serverSockets.toList().forEach { runCatching { it.close() } }
        serverSockets.clear()
        runCatching { socket?.close() }
        runCatching { recorder?.stop() }
        runCatching { recorder?.release() }
        runCatching { player?.stop() }
        runCatching { player?.release() }
        runCatching { echoCanceler?.release() }
        runCatching { noiseSuppressor?.release() }
        echoCanceler = null
        noiseSuppressor = null
        restoreAudioRouting()
        socket = null
        recorder = null
        player = null
        onState(context.getString(R.string.call_audio_ended))
    }

    @Suppress("DEPRECATION")
    private fun configureAudioRouting() {
        val manager = context.getSystemService(AudioManager::class.java) ?: return
        audioManager = manager
        previousAudioMode = manager.mode
        previousSpeakerphoneOn = manager.isSpeakerphoneOn
        previousMicrophoneMute = manager.isMicrophoneMute
        manager.mode = AudioManager.MODE_IN_COMMUNICATION
        manager.isMicrophoneMute = false
        // isSpeakerphoneOn is deprecated and IGNORED by several OEM builds on Android 12+ while in
        // MODE_IN_COMMUNICATION — audio then routes to the earpiece and "the other side is silent".
        // Use the modern communication-device API when available, keep the legacy flag as fallback.
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            val speaker = manager.availableCommunicationDevices
                .firstOrNull { it.type == android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            if (speaker != null) runCatching { manager.setCommunicationDevice(speaker) }
            else manager.isSpeakerphoneOn = true
        } else {
            manager.isSpeakerphoneOn = true
        }
    }

    @Suppress("DEPRECATION")
    private fun restoreAudioRouting() {
        val manager = audioManager ?: return
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            runCatching { manager.clearCommunicationDevice() }
        }
        runCatching { manager.isMicrophoneMute = previousMicrophoneMute }
        runCatching { manager.isSpeakerphoneOn = previousSpeakerphoneOn }
        runCatching { manager.mode = previousAudioMode }
        audioManager = null
    }

    /**
     * If the negotiated session port failed to reach the peer (see SessionPorts), fall back
     * to also trying the legacy fixed port — same dual-listen/dual-try pattern ChatSession
     * and SignalChannel already use, so a stale/default port on one side doesn't silently
     * strand the call with no diagnostic beyond "never connects".
     */
    private fun candidatePorts(): List<Int> =
        if (mediaPort == ChatProtocol.CALL_MEDIA_PORT) listOf(ChatProtocol.CALL_MEDIA_PORT) else listOf(mediaPort, ChatProtocol.CALL_MEDIA_PORT)

    private fun startTransport() {
        if (isHost) {
            candidatePorts().forEach { listenPort ->
                thread(name = "lc-audio-tcp-host-$listenPort", isDaemon = true) {
                    val server = runCatching {
                        ServerSocket().apply {
                            reuseAddress = true
                            bind(InetSocketAddress(listenPort))
                        }
                    }.getOrElse { e ->
                        if (running.get()) {
                            onState(context.getString(R.string.call_audio_start_failed, e.message ?: e.javaClass.simpleName))
                        }
                        return@thread
                    }
                    serverSockets.add(server)
                    while (running.get()) {
                        val accepted = runCatching { server.accept() }.getOrNull() ?: break
                        serveConnection(accepted)
                    }
                }
            }
        } else {
            thread(name = "lc-audio-tcp-client", isDaemon = true) {
                while (running.get()) {
                    val connected = candidatePorts().firstNotNullOfOrNull { candidate ->
                        runCatching {
                            Socket().apply {
                                tcpNoDelay = true
                                connect(InetSocketAddress(peerIp, candidate), CONNECT_TIMEOUT_MS)
                            }
                        }.getOrNull()
                    }
                    if (connected != null) serveConnection(connected)
                    if (running.get()) Thread.sleep(RECONNECT_DELAY_MS)
                }
            }
        }
    }

    private fun serveConnection(s: Socket) {
        runCatching { socket?.close() }
        socket = s
        val input = DataInputStream(BufferedInputStream(s.getInputStream(), IO_BUFFER_BYTES))
        val output = DataOutputStream(BufferedOutputStream(s.getOutputStream(), IO_BUFFER_BYTES))
        val sender = thread(name = "lc-audio-tcp-send", isDaemon = true) {
            sendLoop(output)
        }
        try {
            receiveLoop(input)
        } catch (_: Exception) {
        } finally {
            runCatching { s.close() }
            if (socket === s) socket = null
            sender.interrupt()
        }
    }

    private fun sendLoop(output: DataOutputStream) {
        val r = recorder ?: return
        val sending = AtomicBoolean(true)
        val queue = ArrayBlockingQueue<ByteArray>(AUDIO_QUEUE_FRAMES)
        val capture = thread(name = "lc-audio-capture", isDaemon = true) {
            val payload = ByteArray(FRAME_BYTES)
            while (running.get() && sending.get()) {
                val n = r.read(payload, 0, payload.size)
                if (n <= 0) continue
                updatePeak(txPeakWindow, payload, n)
                val frame = payload.copyOf(n)
                if (!queue.offer(frame)) {
                    queue.poll()
                    totalDroppedFrames.incrementAndGet()
                    queue.offer(frame)
                }
            }
        }
        try {
            while (running.get() && sending.get()) {
                val frame = queue.poll(500, TimeUnit.MILLISECONDS) ?: continue
                output.writeInt(frame.size)
                output.write(frame)
                output.flush()
                sentBytesWindow.addAndGet(frame.size.toLong())
                sentFramesWindow.incrementAndGet()
                totalSentFrames.incrementAndGet()
                reportStats()
            }
        } catch (_: Exception) {
        } finally {
            sending.set(false)
            capture.interrupt()
        }
    }

    private fun receiveLoop(input: DataInputStream) {
        val p = player ?: return
        val payload = ByteArray(FRAME_BYTES * 2)
        while (running.get()) {
            val n = input.readInt()
            if (n <= 0 || n > payload.size) break
            input.readFully(payload, 0, n)
            updatePeak(rxPeakWindow, payload, n)
            p.write(payload, 0, n)
            recvBytesWindow.addAndGet(n.toLong())
            recvFramesWindow.incrementAndGet()
            totalRecvFrames.incrementAndGet()
            reportStats()
        }
    }

    private fun reportStats(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastStatusMs < 1000) return
        val elapsedMs = (now - lastStatusMs).coerceAtLeast(1L)
        lastStatusMs = now
        val sentBytes = sentBytesWindow.getAndSet(0)
        val recvBytes = recvBytesWindow.getAndSet(0)
        val sentFrames = sentFramesWindow.getAndSet(0)
        val recvFrames = recvFramesWindow.getAndSet(0)
        val txKbps = ((sentBytes * 8 * 1000) / elapsedMs / 1000).toInt()
        val rxKbps = ((recvBytes * 8 * 1000) / elapsedMs / 1000).toInt()
        val txPps = ((sentFrames * 1000) / elapsedMs).toInt()
        val rxPps = ((recvFrames * 1000) / elapsedMs).toInt()
        val txPeak = txPeakWindow.getAndSet(0).toInt()
        val rxPeak = rxPeakWindow.getAndSet(0).toInt()
        val role = if (isHost) "host" else "client"
        onState(
            context.getString(
                R.string.call_audio_stats,
                role,
                peerIp,
                mediaPort,
                txKbps,
                txPps,
                rxKbps,
                rxPps,
                totalSentFrames.get(),
                totalRecvFrames.get(),
                txPeak,
                rxPeak,
                totalDroppedFrames.get(),
            ),
        )
    }

    private fun updatePeak(target: AtomicLong, payload: ByteArray, n: Int) {
        var peak = 0
        var i = 0
        while (i + 1 < n) {
            val sample = ((payload[i + 1].toInt() shl 8) or (payload[i].toInt() and 0xff)).toShort().toInt()
            val abs = kotlin.math.abs(sample)
            if (abs > peak) peak = abs
            i += 2
        }
        while (true) {
            val old = target.get()
            if (peak <= old || target.compareAndSet(old, peak.toLong())) return
        }
    }

    companion object {
        private const val SAMPLE_RATE = 16_000
        private const val FRAME_MS = 20
        private const val FRAME_BYTES = SAMPLE_RATE * 2 * FRAME_MS / 1000
        private const val AUDIO_QUEUE_FRAMES = 8
        private const val IO_BUFFER_BYTES = 16 * 1024
        private const val CONNECT_TIMEOUT_MS = 1200
        private const val RECONNECT_DELAY_MS = 350L
    }
}
