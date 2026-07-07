package com.localconnect.speedtest.chat

import android.content.Context
import com.localconnect.speedtest.R
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * Activity 级常驻信令通道（独立于聊天数据连接，TCP 45681）。
 * WiFi 群组建立后双方保持一条轻量长连接：
 *  - 连接建立即互发资料（PROFILE|<json>，走 WiFi，可带完整头像）
 *  - 任一方进入聊天时发 ENTER_CHAT，对方弹提示
 *
 * 可靠性设计：
 *  - 客户端带无限重连（主机监听常驻）
 *  - ENTER_CHAT 发送时若通道未就绪则排队，连上后自动补发——
 *    否则"加入后立刻点进聊天"的信号会因通道未建好而丢失
 *  - 资料通过 provider 动态读取，用户改完资料后重连即生效
 */
class SignalChannel(
    private val context: Context,
    private val isHost: Boolean,
    private val hostIp: String?,
    private val profileProvider: () -> String,
    private val listener: Listener,
) {
    interface Listener {
        /** 对方资料到达（每次连接建立后交换一次，含完整头像） */
        fun onPeerProfile(profileJson: String)
        fun onPeerEnteredChat()
        fun onPeerLeftChat()
        fun onLog(msg: String)
    }

    @Volatile
    private var running = false

    @Volatile
    private var pendingEnter = false
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var socket: Socket? = null

    @Volatile
    private var out: OutputStream? = null
    private val writeLock = Any()

    fun start() {
        if (running) return
        running = true
        thread(name = "signal-channel", isDaemon = true) {
            if (isHost) hostLoop() else clientLoop()
        }
    }

    fun stop() {
        running = false
        runCatching { serverSocket?.close() }
        runCatching { socket?.close() }
    }

    fun isConnected(): Boolean = out != null

    /** 通知对方"我进入聊天了"。通道未就绪时排队，连上后自动补发。 */
    fun sendEnterChat() {
        pendingEnter = true
        thread(isDaemon = true) {
            if (writeLine(MSG_ENTER)) {
                pendingEnter = false
            } else {
                listener.onLog(context.getString(R.string.signal_queued))
            }
        }
    }

    fun sendLeaveChat() {
        pendingEnter = false
        thread(isDaemon = true) {
            writeLine(MSG_LEAVE)
        }
    }

    private fun writeLine(line: String): Boolean {
        val o = out ?: return false
        return try {
            synchronized(writeLock) {
                o.write((line + "\n").toByteArray(Charsets.UTF_8))
                o.flush()
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun hostLoop() {
        val server = try {
            ServerSocket(PORT).also { serverSocket = it }
        } catch (e: Exception) {
            listener.onLog(context.getString(R.string.signal_port_in_use, e.message ?: e.javaClass.simpleName))
            return
        }
        while (running) {
            val s = try {
                server.accept()
            } catch (_: Exception) {
                return
            }
            serve(s)
        }
    }

    private fun clientLoop() {
        while (running) {
            val s = try {
                Socket().apply { connect(InetSocketAddress(hostIp, PORT), 2000) }
            } catch (_: Exception) {
                Thread.sleep(1500)
                continue
            }
            serve(s)
            if (running) Thread.sleep(1500)
        }
    }

    private fun serve(s: Socket) {
        try {
            socket = s
            s.tcpNoDelay = true
            out = s.getOutputStream()
            listener.onLog(
                context.getString(
                    if (isHost) R.string.signal_connected_host else R.string.signal_connected_client,
                ),
            )
            // 连接建立即交换资料（base64 无换行，单行安全）
            writeLine(MSG_PROFILE + profileProvider())
            // 补发排队中的"进入聊天"信号
            if (pendingEnter && writeLine(MSG_ENTER)) pendingEnter = false

            val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
            while (running) {
                val line = reader.readLine() ?: break
                when {
                    line == MSG_ENTER -> listener.onPeerEnteredChat()
                    line == MSG_LEAVE -> listener.onPeerLeftChat()
                    line.startsWith(MSG_PROFILE) ->
                        listener.onPeerProfile(line.removePrefix(MSG_PROFILE))
                }
            }
        } catch (_: Exception) {
        } finally {
            out = null
            socket = null
            runCatching { s.close() }
        }
    }

    companion object {
        const val PORT = 45681
        private const val MSG_ENTER = "ENTER_CHAT"
        private const val MSG_LEAVE = "LEAVE_CHAT"
        private const val MSG_PROFILE = "PROFILE|"
    }
}
