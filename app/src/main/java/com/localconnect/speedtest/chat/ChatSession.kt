package com.localconnect.speedtest.chat

import com.localconnect.speedtest.model.UserProfile
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * 双向聊天会话：主机监听 / 客户端带重试连接，单条 TCP 全双工。
 * 回调均在后台线程触发，UI 层负责切主线程。
 */
class ChatSession(
    private val isHost: Boolean,
    private val hostIp: String?,
    private val cacheDir: File,
    private val listener: Listener,
) {
    interface Listener {
        fun onState(msg: String)
        fun onConnected()
        fun onProfile(profile: UserProfile)
        fun onText(text: String)
        fun onVoice(file: File, durationMs: Int)
        fun onVideo(file: File)
        fun onImage(file: File)
        fun onCallSignal(signal: String)
        fun onPeerEndpoint(ip: String)
        fun onClosed(reason: String)
    }

    @Volatile
    private var running = false

    @Volatile
    private var connected = false
    private var serverSocket: ServerSocket? = null
    private var socket: Socket? = null
    private var output: DataOutputStream? = null
    private val sendExecutor = Executors.newSingleThreadExecutor()

    fun isConnected(): Boolean = connected

    fun start() {
        if (running) return
        running = true
        thread(name = "chat-session", isDaemon = true) {
            if (isHost) hostLoop() else clientLoop()
        }
    }

    fun stop() {
        running = false
        runCatching { serverSocket?.close() }
        runCatching { socket?.close() }
        sendExecutor.shutdown()
    }

    /** 主机：常驻监听。对方离开后自动回到"等待下一次进入"。 */
    private fun hostLoop() {
        val server = try {
            ServerSocket(ChatProtocol.PORT).also { serverSocket = it }
        } catch (e: Exception) {
            listener.onClosed("聊天端口被占用（可能有未关闭的聊天页）: ${e.message}")
            return
        }
        while (running) {
            listener.onState("等待对方进入聊天…（对方需在客户端页点「进入聊天」）")
            val s = try {
                server.accept()
            } catch (e: Exception) {
                if (running) listener.onClosed("监听中断: ${e.message}")
                return
            }
            serve(s)
        }
    }

    /** 客户端：连不上或断开都持续自动重试。 */
    private fun clientLoop() {
        while (running) {
            val s = connectWithRetry()
            if (s == null) {
                if (!running) return
                listener.onState("对方还没进入聊天页——保持本页，我会持续自动重试…")
                Thread.sleep(3000)
                continue
            }
            serve(s)
            if (running) {
                listener.onState("连接断开，2 秒后自动重连…")
                Thread.sleep(2000)
            }
        }
    }

    private fun serve(s: Socket) {
        try {
            socket = s
            s.tcpNoDelay = true
            s.inetAddress?.hostAddress?.let { listener.onPeerEndpoint(it) }
            output = DataOutputStream(BufferedOutputStream(s.getOutputStream()))
            connected = true
            listener.onConnected()
            readLoop(DataInputStream(BufferedInputStream(s.getInputStream())))
        } catch (e: EOFException) {
            if (running) listener.onClosed("对方已离开聊天")
        } catch (e: Exception) {
            if (running) listener.onClosed(e.message ?: "连接中断")
        } finally {
            connected = false
            output = null
            runCatching { s.close() }
        }
    }

    private fun connectWithRetry(): Socket? {
        repeat(ChatProtocol.CONNECT_RETRY) { attempt ->
            if (!running) return null
            try {
                return Socket().apply {
                    tcpNoDelay = true
                    connect(InetSocketAddress(hostIp, ChatProtocol.PORT), 2000)
                }
            } catch (_: Exception) {
                listener.onState(
                    "对方还没进入聊天页，等待中… (${attempt + 1}/${ChatProtocol.CONNECT_RETRY})"
                )
                Thread.sleep(1000)
            }
        }
        return null
    }

    private fun readLoop(input: DataInputStream) {
        while (running) {
            val type = input.readByte()
            val len = input.readInt()
            if (len < 0 || len > ChatProtocol.MAX_PAYLOAD) throw IOException("非法数据帧 ($len)")
            when (type) {
                ChatProtocol.TYPE_PROFILE -> {
                    val bytes = ByteArray(len)
                    input.readFully(bytes)
                    listener.onProfile(UserProfile.fromJson(String(bytes, Charsets.UTF_8)))
                }

                ChatProtocol.TYPE_TEXT -> {
                    val bytes = ByteArray(len)
                    input.readFully(bytes)
                    listener.onText(String(bytes, Charsets.UTF_8))
                }

                ChatProtocol.TYPE_VOICE -> {
                    val duration = input.readInt()
                    val file = readToFile(input, len - 4, "voice", ".m4a")
                    listener.onVoice(file, duration)
                }

                ChatProtocol.TYPE_VIDEO -> {
                    val file = readToFile(input, len, "video", ".mp4")
                    listener.onVideo(file)
                }

                ChatProtocol.TYPE_IMAGE -> {
                    val file = readToFile(input, len, "image", ".jpg")
                    listener.onImage(file)
                }

                ChatProtocol.TYPE_CALL_SIGNAL -> {
                    val bytes = ByteArray(len)
                    input.readFully(bytes)
                    listener.onCallSignal(String(bytes, Charsets.UTF_8))
                }

                else -> throw IOException("未知帧类型 ($type)")
            }
        }
    }

    private fun readToFile(input: DataInputStream, length: Int, prefix: String, ext: String): File {
        val file = File(cacheDir, "$prefix-in-${System.currentTimeMillis()}$ext")
        file.outputStream().use { fos ->
            var remaining = length
            val buf = ByteArray(ChatProtocol.CHUNK)
            while (remaining > 0) {
                val n = input.read(buf, 0, minOf(buf.size, remaining))
                if (n < 0) throw EOFException()
                fos.write(buf, 0, n)
                remaining -= n
            }
        }
        return file
    }

    // ---------- 发送 ----------

    fun sendProfile(profile: UserProfile) = enqueue {
        writeFrame(ChatProtocol.TYPE_PROFILE, profile.toJson().toByteArray(Charsets.UTF_8))
    }

    fun sendText(text: String) = enqueue {
        writeFrame(ChatProtocol.TYPE_TEXT, text.toByteArray(Charsets.UTF_8))
    }

    fun sendCallSignal(signal: String) = enqueue {
        writeFrame(ChatProtocol.TYPE_CALL_SIGNAL, signal.toByteArray(Charsets.UTF_8))
    }

    fun sendVoice(file: File, durationMs: Int) = enqueue {
        val header = ByteBuffer.allocate(4).putInt(durationMs).array()
        writeFileFrame(ChatProtocol.TYPE_VOICE, header, file)
    }

    fun sendImage(file: File) = enqueue {
        writeFileFrame(ChatProtocol.TYPE_IMAGE, null, file)
    }

    fun sendVideo(
        file: File,
        onProgress: (sent: Long, total: Long) -> Unit,
        onDone: (ok: Boolean, error: String?) -> Unit,
    ) {
        if (sendExecutor.isShutdown) return
        sendExecutor.execute {
            try {
                if (!connected) throw IOException("还没连上对方")
                writeFileFrame(ChatProtocol.TYPE_VIDEO, null, file, onProgress)
                onDone(true, null)
            } catch (e: Exception) {
                onDone(false, e.message ?: e.javaClass.simpleName)
            }
        }
    }

    private fun enqueue(block: () -> Unit) {
        if (sendExecutor.isShutdown) return
        sendExecutor.execute {
            try {
                block()
            } catch (e: Exception) {
                listener.onState("发送失败: ${e.message}")
            }
        }
    }

    private fun writeFrame(type: Byte, payload: ByteArray) {
        val out = output ?: throw IOException("尚未连接")
        out.writeByte(type.toInt())
        out.writeInt(payload.size)
        out.write(payload)
        out.flush()
    }

    private fun writeFileFrame(
        type: Byte,
        header: ByteArray?,
        file: File,
        onProgress: ((Long, Long) -> Unit)? = null,
    ) {
        val out = output ?: throw IOException("还没连上对方")
        val headerLen = header?.size ?: 0
        val fileLen = file.length()
        if (fileLen + headerLen > ChatProtocol.MAX_PAYLOAD) {
            throw IOException("文件过大 (${fileLen / 1024 / 1024}MB，上限 ${ChatProtocol.MAX_PAYLOAD / 1024 / 1024}MB)")
        }
        out.writeByte(type.toInt())
        out.writeInt((headerLen + fileLen).toInt())
        header?.let { out.write(it) }
        var sent = 0L
        var lastReport = 0L
        file.inputStream().use { fis ->
            val buf = ByteArray(ChatProtocol.CHUNK)
            while (true) {
                val n = fis.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                sent += n
                if (onProgress != null && (sent - lastReport >= 512 * 1024 || sent == fileLen)) {
                    lastReport = sent
                    onProgress(sent, fileLen)
                }
            }
        }
        out.flush()
    }
}
