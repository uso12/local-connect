package com.localconnect.speedtest.net

/**
 * 自定义测速协议（参考 iperf3 思路的极简版）：
 *
 * 发现阶段(UDP)：客户端向广播地址/网关发送 [DISCOVER_MSG]，
 * 主机回复 "LC_HOST|<设备名>|<speed>|<signal>|<chat>|<audio>|<video>"，
 * 客户端由回包源地址得到主机 IP，并用回复中的随机会话端口连接各子系统。
 * （该思路与 LocalSend 的 UDP 组播发现协议一致）
 *
 * 测试阶段(TCP)：客户端连接后先发 1 字节命令：
 *  - 'P' 延迟：客户端反复发送 16 字节，主机原样回显，直到客户端断开
 *  - 'D' 下载：客户端再发 4 字节时长(秒)，主机全速发送随机数据直到时长结束
 *  - 'U' 上传：客户端再发 4 字节时长(秒)，然后全速发送数据；
 *             客户端关闭写方向后，主机回传 8 字节实际收到的总字节数
 */
object Protocol {
    const val UDP_DISCOVERY_PORT = 45678
    const val TCP_PORT = 45679

    const val DISCOVER_MSG = "LC_DISCOVER"
    const val HOST_PREFIX = "LC_HOST|"

    val CMD_PING: Byte = 'P'.code.toByte()
    val CMD_DOWNLOAD: Byte = 'D'.code.toByte()
    val CMD_UPLOAD: Byte = 'U'.code.toByte()

    const val PING_PAYLOAD = 16
    const val PING_COUNT = 20
    const val CHUNK = 64 * 1024
    const val TICK_NS = 200_000_000L // 每 200ms 产生一个速度采样
    const val CONNECT_TIMEOUT_MS = 4000

    /** bytes 字节在 ns 纳秒内传完对应多少 Mbps */
    fun mbps(bytes: Long, ns: Long): Double =
        if (ns <= 0) 0.0 else bytes * 8.0 * 1000.0 / ns
}
