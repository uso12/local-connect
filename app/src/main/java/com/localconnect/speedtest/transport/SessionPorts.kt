package com.localconnect.speedtest.transport

import com.localconnect.speedtest.chat.ChatProtocol
import com.localconnect.speedtest.chat.SignalChannel
import com.localconnect.speedtest.net.Protocol
import org.json.JSONObject
import java.net.ServerSocket
import java.security.SecureRandom

data class SessionPorts(
    val speedPort: Int = Protocol.TCP_PORT,
    val signalPort: Int = SignalChannel.PORT,
    val chatPort: Int = ChatProtocol.PORT,
    val audioPort: Int = ChatProtocol.CALL_MEDIA_PORT,
    val videoPort: Int = ChatProtocol.VIDEO_MEDIA_PORT,
) {
    fun putInto(json: JSONObject): JSONObject = json.apply {
        put("speedPort", speedPort)
        put("signalPort", signalPort)
        put("chatPort", chatPort)
        put("audioPort", audioPort)
        put("videoPort", videoPort)
    }

    companion object {
        fun random(): SessionPorts {
            val rnd = SecureRandom()
            val used = mutableSetOf<Int>()
            fun nextPort(): Int {
                while (true) {
                    val port = 20_000 + rnd.nextInt(35_000)
                    if (used.add(port) && isTcpPortLikelyFree(port)) return port
                }
            }
            return SessionPorts(
                speedPort = nextPort(),
                signalPort = nextPort(),
                chatPort = nextPort(),
                audioPort = nextPort(),
                videoPort = nextPort(),
            )
        }

        fun fromJson(json: JSONObject): SessionPorts = SessionPorts(
            speedPort = json.optInt("speedPort", Protocol.TCP_PORT),
            signalPort = json.optInt("signalPort", SignalChannel.PORT),
            chatPort = json.optInt("chatPort", ChatProtocol.PORT),
            audioPort = json.optInt("audioPort", ChatProtocol.CALL_MEDIA_PORT),
            videoPort = json.optInt("videoPort", ChatProtocol.VIDEO_MEDIA_PORT),
        )

        private fun isTcpPortLikelyFree(port: Int): Boolean =
            runCatching {
                ServerSocket(port).use { true }
            }.getOrDefault(false)
    }
}
