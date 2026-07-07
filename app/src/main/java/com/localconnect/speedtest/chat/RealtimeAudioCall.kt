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
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class RealtimeAudioCall(
    private val context: Context,
    private val peerIp: String,
    private val onState: (String) -> Unit,
) {
    private val running = AtomicBoolean(false)
    private var socket: DatagramSocket? = null
    private var recorder: AudioRecord? = null
    private var player: AudioTrack? = null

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
            ).coerceAtLeast(FRAME_BYTES * 6)
            recorder = AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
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
                    if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(id)?.enabled = true
                    if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(id)?.enabled = true
                }
            }
            socket = DatagramSocket(null).apply {
                reuseAddress = true
                bind(InetSocketAddress(ChatProtocol.CALL_MEDIA_PORT))
            }
            running.set(true)
            recorder?.startRecording()
            player?.play()
            thread(name = "lc-call-send", isDaemon = true) { sendLoop() }
            thread(name = "lc-call-recv", isDaemon = true) { receiveLoop() }
            onState(context.getString(R.string.call_audio_running))
            true
        } catch (e: Exception) {
            onState(context.getString(R.string.call_audio_start_failed, e.message ?: e.javaClass.simpleName))
            stop()
            false
        }
    }

    fun stop() {
        if (!running.getAndSet(false)) return
        runCatching { socket?.close() }
        runCatching { recorder?.stop() }
        runCatching { recorder?.release() }
        runCatching { player?.stop() }
        runCatching { player?.release() }
        socket = null
        recorder = null
        player = null
        onState(context.getString(R.string.call_audio_ended))
    }

    private fun sendLoop() {
        val s = socket ?: return
        val r = recorder ?: return
        val payload = ByteArray(FRAME_BYTES)
        var seq = 0
        val target = InetSocketAddress(peerIp, ChatProtocol.CALL_MEDIA_PORT)
        while (running.get()) {
            val n = r.read(payload, 0, payload.size)
            if (n <= 0) continue
            val packet = ByteBuffer.allocate(8 + n)
                .putInt(seq++)
                .putInt((System.currentTimeMillis() and 0xffff_ffff).toInt())
                .put(payload, 0, n)
                .array()
            runCatching { s.send(DatagramPacket(packet, packet.size, target)) }
        }
    }

    private fun receiveLoop() {
        val s = socket ?: return
        val p = player ?: return
        val buf = ByteArray(8 + FRAME_BYTES)
        while (running.get()) {
            val packet = DatagramPacket(buf, buf.size)
            val n = runCatching {
                s.receive(packet)
                packet.length
            }.getOrDefault(-1)
            if (n > 8) p.write(packet.data, 8, n - 8)
        }
    }

    companion object {
        private const val SAMPLE_RATE = 16_000
        private const val FRAME_MS = 20
        private const val FRAME_BYTES = SAMPLE_RATE * 2 * FRAME_MS / 1000
    }
}
