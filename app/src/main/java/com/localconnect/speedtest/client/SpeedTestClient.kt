package com.localconnect.speedtest.client

import com.localconnect.speedtest.net.Protocol
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Random
import kotlin.math.abs

/**
 * 客户端测速逻辑。所有方法均为挂起函数，内部切到 IO 线程。
 * onTick 回调在 IO 线程触发（约每 200ms 一次），UI 层负责切主线程。
 */
class SpeedTestClient(
    private val hostIp: String,
    private val tcpPort: Int = Protocol.TCP_PORT,
) {

    data class PingStats(
        val minMs: Double,
        val avgMs: Double,
        val maxMs: Double,
        val jitterMs: Double,
    )

    private fun connect(): Socket {
        val socket = Socket()
        socket.tcpNoDelay = true
        socket.connect(InetSocketAddress(hostIp, tcpPort), Protocol.CONNECT_TIMEOUT_MS)
        socket.soTimeout = 8000
        return socket
    }

    /** TCP 往返延迟。前 2 次作为预热丢弃。 */
    suspend fun ping(count: Int = Protocol.PING_COUNT): PingStats = withContext(Dispatchers.IO) {
        connect().use { socket ->
            val out = DataOutputStream(socket.getOutputStream())
            val inp = DataInputStream(socket.getInputStream())
            out.writeByte(Protocol.CMD_PING.toInt())
            out.flush()
            val payload = ByteArray(Protocol.PING_PAYLOAD)
            val echo = ByteArray(Protocol.PING_PAYLOAD)
            val rtts = mutableListOf<Double>()
            repeat(count + 2) { i ->
                val t0 = System.nanoTime()
                out.write(payload)
                out.flush()
                inp.readFully(echo)
                val ms = (System.nanoTime() - t0) / 1e6
                if (i >= 2) rtts.add(ms)
            }
            val jitter =
                if (rtts.size < 2) 0.0 else rtts.zipWithNext { a, b -> abs(b - a) }.average()
            PingStats(rtts.min(), rtts.average(), rtts.max(), jitter)
        }
    }

    /**
     * 下载测试（主机 → 客户端）。返回整段平均 Mbps。
     * onTick(瞬时Mbps, 累计字节, 已耗时秒)
     */
    suspend fun download(
        seconds: Int,
        onTick: (Double, Long, Double) -> Unit,
    ): Double = withContext(Dispatchers.IO) {
        connect().use { socket ->
            val out = DataOutputStream(socket.getOutputStream())
            out.writeByte(Protocol.CMD_DOWNLOAD.toInt())
            out.writeInt(seconds)
            out.flush()
            val input = socket.getInputStream()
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
                    onTick(Protocol.mbps(tickBytes, now - lastTick), total, (now - start) / 1e9)
                    tickBytes = 0
                    lastTick = now
                }
            }
            Protocol.mbps(total, System.nanoTime() - start)
        }
    }

    /**
     * 上传测试（客户端 → 主机）。返回整段平均 Mbps（按主机实际收到的字节数计算，
     * 避免本地 socket 缓冲导致虚高）。onTick 的瞬时值基于本地写入速度，仅供图表参考。
     */
    suspend fun upload(
        seconds: Int,
        onTick: (Double, Long, Double) -> Unit,
    ): Double = withContext(Dispatchers.IO) {
        connect().use { socket ->
            val out = DataOutputStream(socket.getOutputStream())
            out.writeByte(Protocol.CMD_UPLOAD.toInt())
            out.writeInt(seconds)
            out.flush()
            val chunk = ByteArray(Protocol.CHUNK).also { Random().nextBytes(it) }
            var total = 0L
            var tickBytes = 0L
            val start = System.nanoTime()
            var lastTick = start
            val durationNs = seconds * 1_000_000_000L
            while (System.nanoTime() - start < durationNs) {
                out.write(chunk)
                total += chunk.size
                tickBytes += chunk.size
                val now = System.nanoTime()
                if (now - lastTick >= Protocol.TICK_NS) {
                    onTick(Protocol.mbps(tickBytes, now - lastTick), total, (now - start) / 1e9)
                    tickBytes = 0
                    lastTick = now
                }
            }
            out.flush()
            socket.shutdownOutput()
            val serverTotal = DataInputStream(socket.getInputStream()).readLong()
            Protocol.mbps(serverTotal, System.nanoTime() - start)
        }
    }
}
