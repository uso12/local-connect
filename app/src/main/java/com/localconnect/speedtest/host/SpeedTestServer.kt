package com.localconnect.speedtest.host

import android.content.Context
import com.localconnect.speedtest.R
import com.localconnect.speedtest.net.Protocol
import com.localconnect.speedtest.transport.SessionPorts
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.ServerSocket
import java.net.Socket
import java.util.Locale
import java.util.Random
import kotlin.concurrent.thread

/**
 * 主机端测速服务器：
 *  - UDP 发现应答（客户端广播 LC_DISCOVER，回复主机信息）
 *  - TCP 吞吐/延迟服务（见 [Protocol] 协议说明）
 *
 * 回调均在后台线程触发，UI 层负责切主线程。
 */
class SpeedTestServer(
    private val context: Context,
    private val deviceName: String,
    private val ports: SessionPorts = SessionPorts(),
    private val onLog: (String) -> Unit,
    private val onSpeed: (Double) -> Unit,
) {
    @Volatile
    private var running = false
    private var udpSocket: DatagramSocket? = null
    private var tcpSocket: ServerSocket? = null

    fun start() {
        if (running) return
        running = true
        thread(name = "lc-udp", isDaemon = true) { udpLoop() }
        thread(name = "lc-tcp", isDaemon = true) { tcpLoop() }
    }

    fun stop() {
        running = false
        runCatching { udpSocket?.close() }
        runCatching { tcpSocket?.close() }
    }

    private fun udpLoop() {
        try {
            val socket = DatagramSocket(Protocol.UDP_DISCOVERY_PORT).also { udpSocket = it }
            onLog(context.getString(R.string.server_discovery_started, Protocol.UDP_DISCOVERY_PORT))
            val buf = ByteArray(256)
            while (running) {
                val pkt = DatagramPacket(buf, buf.size)
                socket.receive(pkt)
                val msg = String(pkt.data, 0, pkt.length)
                if (msg == Protocol.DISCOVER_MSG) {
                    val reply = (
                        Protocol.HOST_PREFIX + deviceName +
                            "|${ports.speedPort}|${ports.signalPort}|${ports.chatPort}" +
                            "|${ports.audioPort}|${ports.videoPort}"
                        ).toByteArray()
                    socket.send(DatagramPacket(reply, reply.size, pkt.address, pkt.port))
                    onLog(context.getString(R.string.server_discovery_request, pkt.address.hostAddress))
                }
            }
        } catch (e: Exception) {
            if (running) onLog(context.getString(R.string.server_discovery_error, e.message ?: e.javaClass.simpleName))
        }
    }

    private fun tcpLoop() {
        try {
            val server = ServerSocket(ports.speedPort).also { tcpSocket = it }
            onLog(context.getString(R.string.server_speed_started, ports.speedPort))
            while (running) {
                val client = server.accept()
                thread(name = "lc-session", isDaemon = true) { handle(client) }
            }
        } catch (e: Exception) {
            if (running) onLog(context.getString(R.string.server_speed_error, e.message ?: e.javaClass.simpleName))
        }
    }

    private fun handle(socket: Socket) {
        val peer = socket.inetAddress.hostAddress ?: "?"
        try {
            socket.tcpNoDelay = true
            val input = DataInputStream(socket.getInputStream())
            val output = DataOutputStream(socket.getOutputStream())
            when (input.readByte()) {
                Protocol.CMD_PING -> {
                    onLog(context.getString(R.string.server_ping, peer))
                    val buf = ByteArray(Protocol.PING_PAYLOAD)
                    while (true) {
                        input.readFully(buf)
                        output.write(buf)
                        output.flush()
                    }
                }

                Protocol.CMD_DOWNLOAD -> {
                    val seconds = input.readInt()
                    onLog(context.getString(R.string.server_download, peer, seconds))
                    val chunk = ByteArray(Protocol.CHUNK).also { Random().nextBytes(it) }
                    var sent = 0L
                    var tickBytes = 0L
                    val start = System.nanoTime()
                    var lastTick = start
                    val durationNs = seconds * 1_000_000_000L
                    while (System.nanoTime() - start < durationNs) {
                        output.write(chunk)
                        sent += chunk.size
                        tickBytes += chunk.size
                        val now = System.nanoTime()
                        if (now - lastTick >= Protocol.TICK_NS) {
                            onSpeed(Protocol.mbps(tickBytes, now - lastTick))
                            tickBytes = 0
                            lastTick = now
                        }
                    }
                    output.flush()
                    val elapsed = System.nanoTime() - start
                    onLog(context.getString(R.string.server_download_done, peer, fmt(Protocol.mbps(sent, elapsed))))
                    onSpeed(0.0)
                }

                Protocol.CMD_UPLOAD -> {
                    val seconds = input.readInt()
                    onLog(context.getString(R.string.server_upload, peer, seconds))
                    val buf = ByteArray(Protocol.CHUNK)
                    var total = 0L
                    var tickBytes = 0L
                    val start = System.nanoTime()
                    var lastTick = start
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        tickBytes += n
                        val now = System.nanoTime()
                        if (now - lastTick >= Protocol.TICK_NS) {
                            onSpeed(Protocol.mbps(tickBytes, now - lastTick))
                            tickBytes = 0
                            lastTick = now
                        }
                    }
                    val elapsed = System.nanoTime() - start
                    output.writeLong(total)
                    output.flush()
                    onLog(context.getString(R.string.server_upload_done, peer, fmt(Protocol.mbps(total, elapsed))))
                    onSpeed(0.0)
                }

                else -> onLog(context.getString(R.string.server_unknown_command, peer))
            }
        } catch (_: EOFException) {
            // 延迟测试结束时客户端主动断开，属正常流程
            onSpeed(0.0)
        } catch (e: Exception) {
            onLog(context.getString(R.string.server_connection_ended, peer, e.message ?: e.javaClass.simpleName))
            onSpeed(0.0)
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun fmt(v: Double) = String.format(Locale.US, "%.1f", v)
}
