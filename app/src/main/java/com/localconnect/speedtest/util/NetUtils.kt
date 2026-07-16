package com.localconnect.speedtest.util

import android.content.Context
import android.net.wifi.WifiManager
import com.localconnect.speedtest.net.Protocol
import com.localconnect.speedtest.transport.SessionPorts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.util.Locale

object NetUtils {
    data class HostEndpoint(
        val ip: String,
        val ports: SessionPorts,
    )


    /** 枚举本机所有 IPv4 地址，返回 (接口名, IP) 列表 */
    fun localIps(): List<Pair<String, String>> {
        val result = mutableListOf<Pair<String, String>>()
        try {
            for (nif in NetworkInterface.getNetworkInterfaces()) {
                if (!nif.isUp || nif.isLoopback) continue
                for (addr in nif.inetAddresses) {
                    if (addr is Inet4Address) {
                        result.add(nif.name to (addr.hostAddress ?: continue))
                    }
                }
            }
        } catch (_: Exception) {
        }
        return result
    }

    /** 热点开启时主机的热点网关 IP，接口名通常为 swlan0 / ap0 / wlan1，地址通常以 .1 结尾 */
    fun likelyHotspotIp(ips: List<Pair<String, String>>): String? =
        ips.firstOrNull { it.first.startsWith("swlan") || it.first.startsWith("ap") }?.second
            ?: ips.firstOrNull { it.second.endsWith(".1") }?.second

    /** 客户端视角：当前 WiFi 的网关地址。连接主机热点时，网关就是主机本身 */
    @Suppress("DEPRECATION")
    fun gatewayIp(context: Context): String? {
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val gw = wm.dhcpInfo?.gateway ?: return null
        if (gw == 0) return null
        return String.format(
            Locale.US, "%d.%d.%d.%d",
            gw and 0xff, gw shr 8 and 0xff, gw shr 16 and 0xff, gw shr 24 and 0xff
        )
    }

    /**
     * UDP 发现主机：向广播地址和网关同时发送发现包，收到 LC_HOST 回复即返回主机 IP。
     * 找不到则返回 null（此时可提示用户手动填网关 IP）。
     */
    suspend fun discoverHost(context: Context, timeoutMs: Long = 4000): String? =
        discoverHostEndpoint(context, timeoutMs)?.ip

    suspend fun discoverHostEndpoint(context: Context, timeoutMs: Long = 4000): HostEndpoint? =
        withContext(Dispatchers.IO) {
            try {
                DatagramSocket().use { socket ->
                    socket.broadcast = true
                    socket.soTimeout = 500
                    val payload = Protocol.DISCOVER_MSG.toByteArray()
                    val targets = buildList {
                        add(InetAddress.getByName("255.255.255.255"))
                        gatewayIp(context)?.let { add(InetAddress.getByName(it)) }
                    }
                    val buf = ByteArray(256)
                    val deadline = System.currentTimeMillis() + timeoutMs
                    while (System.currentTimeMillis() < deadline) {
                        for (t in targets) {
                            runCatching {
                                socket.send(
                                    DatagramPacket(payload, payload.size, t, Protocol.UDP_DISCOVERY_PORT)
                                )
                            }
                        }
                        try {
                            val pkt = DatagramPacket(buf, buf.size)
                            socket.receive(pkt)
                            val msg = String(pkt.data, 0, pkt.length)
                            if (msg.startsWith(Protocol.HOST_PREFIX)) {
                                val sourceIp = pkt.address.hostAddress
                                if (sourceIp != null) return@withContext parseHostReply(sourceIp, msg)
                            }
                        } catch (_: SocketTimeoutException) {
                        }
                    }
                    null
                }
            } catch (_: Exception) {
                null
            }
        }

    private fun parseHostReply(sourceIp: String, msg: String): HostEndpoint {
        val parts = msg.removePrefix(Protocol.HOST_PREFIX).split('|')
        val speedPort = parts.getOrNull(1)?.toIntOrNull() ?: Protocol.TCP_PORT
        val ports = SessionPorts(
            speedPort = speedPort,
            signalPort = parts.getOrNull(2)?.toIntOrNull() ?: SessionPorts().signalPort,
            chatPort = parts.getOrNull(3)?.toIntOrNull() ?: SessionPorts().chatPort,
            audioPort = parts.getOrNull(4)?.toIntOrNull() ?: SessionPorts().audioPort,
            videoPort = parts.getOrNull(5)?.toIntOrNull() ?: SessionPorts().videoPort,
        )
        return HostEndpoint(sourceIp, ports)
    }
}
