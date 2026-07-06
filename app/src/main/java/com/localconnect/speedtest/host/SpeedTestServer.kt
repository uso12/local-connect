package com.localconnect.speedtest.host

import com.localconnect.speedtest.net.Protocol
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
    private val deviceName: String,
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
            onLog("发现服务已启动 (UDP 端口 ${Protocol.UDP_DISCOVERY_PORT})")
            val buf = ByteArray(256)
            while (running) {
                val pkt = DatagramPacket(buf, buf.size)
                socket.receive(pkt)
                val msg = String(pkt.data, 0, pkt.length)
                if (msg == Protocol.DISCOVER_MSG) {
                    val reply =
                        (Protocol.HOST_PREFIX + deviceName + "|" + Protocol.TCP_PORT).toByteArray()
                    socket.send(DatagramPacket(reply, reply.size, pkt.address, pkt.port))
                    onLog("收到发现请求: ${pkt.address.hostAddress}")
                }
            }
        } catch (e: Exception) {
            if (running) onLog("发现服务异常: ${e.message}")
        }
    }

    private fun tcpLoop() {
        try {
            val server = ServerSocket(Protocol.TCP_PORT).also { tcpSocket = it }
            onLog("测速服务已启动 (TCP 端口 ${Protocol.TCP_PORT})，等待客户端…")
            while (running) {
                val client = server.accept()
                thread(name = "lc-session", isDaemon = true) { handle(client) }
            }
        } catch (e: Exception) {
            if (running) onLog("测速服务异常: ${e.message}")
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
                    onLog("[$peer] 延迟测试")
                    val buf = ByteArray(Protocol.PING_PAYLOAD)
                    while (true) {
                        input.readFully(buf)
                        output.write(buf)
                        output.flush()
                    }
                }

                Protocol.CMD_DOWNLOAD -> {
                    val seconds = input.readInt()
                    onLog("[$peer] 下载测试 ${seconds}s (主机 → 客户端)")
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
                    onLog("[$peer] 下载完成: 平均 ${fmt(Protocol.mbps(sent, elapsed))} Mbps")
                    onSpeed(0.0)
                }

                Protocol.CMD_UPLOAD -> {
                    val seconds = input.readInt()
                    onLog("[$peer] 上传测试 ${seconds}s (客户端 → 主机)")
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
                    onLog("[$peer] 上传完成: 平均 ${fmt(Protocol.mbps(total, elapsed))} Mbps")
                    onSpeed(0.0)
                }

                else -> onLog("[$peer] 未知命令，已断开")
            }
        } catch (_: EOFException) {
            // 延迟测试结束时客户端主动断开，属正常流程
            onSpeed(0.0)
        } catch (e: Exception) {
            onLog("[$peer] 连接结束: ${e.message}")
            onSpeed(0.0)
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun fmt(v: Double) = String.format(Locale.US, "%.1f", v)
}
