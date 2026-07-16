package com.localconnect.speedtest.chat

import android.content.Context
import com.localconnect.speedtest.R
import com.localconnect.speedtest.model.UserProfile
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Collections
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.concurrent.thread
import org.json.JSONObject

/**
 * 双向聊天会话：主机监听 / 客户端带重试连接，单条 TCP 全双工。
 * 回调均在后台线程触发，UI 层负责切主线程。
 */
class ChatSession(
    private val context: Context,
    private val isHost: Boolean,
    private val hostIp: String?,
    private val port: Int = ChatProtocol.PORT,
    private val cacheDir: File,
    private val listener: Listener,
) {
    interface Listener {
        fun onState(msg: String)
        fun onConnected()
        fun onProfile(profile: UserProfile)
        /** A profile media file (photo/video) finished streaming; patch the peer profile's slot. */
        fun onProfileMedia(mediaId: String, file: File)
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
    private val serverSockets = Collections.synchronizedList(mutableListOf<ServerSocket>())
    private var socket: Socket? = null
    private var output: DataOutputStream? = null
    private val sendExecutor = Executors.newSingleThreadExecutor()
    private val writeLock = Any()

    private data class PendingFile(
        val file: File,
        val kind: String,
        val total: Long,
        val sha256: String,
        val durationMs: Int,
        val purpose: String,
        val mediaId: String,
    )

    private data class OutgoingFile(
        val fileId: String,
        val kind: String,
        val file: File,
        val total: Long,
        val sha256: String,
        val durationMs: Int,
        val purpose: String,
        val mediaId: String,
    )

    private val pendingFiles = mutableMapOf<String, PendingFile>()
    private val completedIncomingFiles = Collections.synchronizedSet(mutableSetOf<String>())
    private val outgoingFiles = Collections.synchronizedMap(mutableMapOf<String, OutgoingFile>())
    private val helloLock = Object()

    @Volatile
    private var peerFeatures: Set<String>? = null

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
        serverSockets.toList().forEach { runCatching { it.close() } }
        serverSockets.clear()
        runCatching { socket?.close() }
        sendExecutor.shutdown()
    }

    /** 主机：常驻监听。对方离开后自动回到"等待下一次进入"。 */
    private fun hostLoop() {
        val ports = candidatePorts()
        ports.forEach { listenPort ->
            thread(name = "chat-session-$listenPort", isDaemon = true) {
                hostAcceptLoop(listenPort)
            }
        }
        while (running) {
            // Only announce "waiting for peer" while genuinely disconnected. Posting it
            // unconditionally every 2.5s used to overwrite the live call stats mid-call and
            // force a status-line relayout next to the video views, stuttering the picture.
            if (!connected) listener.onState(context.getString(R.string.chat_wait_peer_enter))
            Thread.sleep(2500)
        }
    }

    private fun hostAcceptLoop(listenPort: Int) {
        val server = try {
            ServerSocket(listenPort).also { serverSockets.add(it) }
        } catch (e: Exception) {
            listener.onClosed(context.getString(R.string.chat_port_in_use, e.message ?: e.javaClass.simpleName))
            return
        }
        while (running) {
            val s = try {
                server.accept()
            } catch (e: Exception) {
                if (running) listener.onClosed(
                    context.getString(R.string.chat_listen_interrupted, e.message ?: e.javaClass.simpleName),
                )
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
                listener.onState(context.getString(R.string.chat_peer_not_entered_retry))
                Thread.sleep(3000)
                continue
            }
            serve(s)
            if (running) {
                listener.onState(context.getString(R.string.chat_disconnected_retry))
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
            writeHello()
            requestPendingFileResumes()
            resumeUnackedOutgoingFiles()
            listener.onConnected()
            readLoop(DataInputStream(BufferedInputStream(s.getInputStream())))
        } catch (e: EOFException) {
            if (running) listener.onClosed(context.getString(R.string.chat_peer_left))
        } catch (e: Exception) {
            if (running) listener.onClosed(e.message ?: context.getString(R.string.chat_connection_interrupted))
        } finally {
            connected = false
            output = null
            runCatching { s.close() }
        }
    }

    private fun connectWithRetry(): Socket? {
        repeat(ChatProtocol.CONNECT_RETRY) { attempt ->
            if (!running) return null
            for (candidate in candidatePorts()) {
                try {
                    return Socket().apply {
                        tcpNoDelay = true
                        connect(InetSocketAddress(hostIp, candidate), 1000)
                    }
                } catch (_: Exception) {
                }
            }
            listener.onState(
                context.getString(R.string.chat_waiting_retry, attempt + 1, ChatProtocol.CONNECT_RETRY)
            )
            Thread.sleep(1000)
        }
        return null
    }

    private fun readLoop(input: DataInputStream) {
        while (running) {
            val type = input.readByte()
            val len = input.readInt()
            if (len < 0 || len > ChatProtocol.MAX_PAYLOAD) {
                throw IOException(context.getString(R.string.chat_bad_frame, len))
            }
            when (type) {
                ChatProtocol.TYPE_HELLO -> {
                    val bytes = ByteArray(len)
                    input.readFully(bytes)
                    val hello = String(bytes, Charsets.UTF_8)
                    handleHello(hello)
                    listener.onState(context.getString(R.string.chat_protocol_hello, hello.take(96)))
                }

                ChatProtocol.TYPE_PROFILE -> {
                    val bytes = ByteArray(len)
                    input.readFully(bytes)
                    handleProfileJson(String(bytes, Charsets.UTF_8))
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

                ChatProtocol.TYPE_FILE_CHUNK -> {
                    handleFileChunk(input, len)
                }

                ChatProtocol.TYPE_FILE_CONTROL -> {
                    val bytes = ByteArray(len)
                    input.readFully(bytes)
                    handleFileControl(String(bytes, Charsets.UTF_8))
                }

                else -> {
                    // Skip rather than disconnect: a peer running a slightly older/newer
                    // build that doesn't yet know this frame type would otherwise get stuck
                    // in a connect-immediately-disconnect loop the moment the other side
                    // sends anything unrecognized (HELLO is the very first frame written on
                    // every connect, so this used to break on first contact).
                    skipFully(input, len)
                    listener.onState(context.getString(R.string.chat_unknown_frame, type.toInt()))
                }
            }
        }
    }

    private fun skipFully(input: DataInputStream, length: Int) {
        var remaining = length
        val buf = ByteArray(minOf(length, ChatProtocol.CHUNK).coerceAtLeast(1))
        while (remaining > 0) {
            val n = input.read(buf, 0, minOf(buf.size, remaining))
            if (n < 0) throw EOFException()
            remaining -= n
        }
    }

    private fun handleHello(json: String) {
        val features = runCatching {
            val array = JSONObject(json).optJSONArray("features") ?: org.json.JSONArray()
            buildSet {
                for (i in 0 until array.length()) {
                    array.optString(i).takeIf { it.isNotBlank() }?.let { add(it) }
                }
            }
        }.getOrDefault(emptySet())
        synchronized(helloLock) {
            peerFeatures = features
            helloLock.notifyAll()
        }
    }

    private fun peerSupports(feature: String): Boolean {
        if (peerFeatures == null) {
            synchronized(helloLock) {
                if (peerFeatures == null) helloLock.wait(HELLO_WAIT_MS)
            }
        }
        return peerFeatures?.contains(feature) == true
    }

    private fun handleFileControl(json: String) {
        val msg = runCatching { JSONObject(json) }.getOrNull() ?: return
        when (msg.optString("cmd")) {
            FILE_CMD_REQUEST -> {
                val fileId = msg.optString("fileId")
                val offset = msg.optLong("offset")
                val outgoing = outgoingFiles[fileId] ?: return
                sendExecutor.execute {
                    runCatching { writeFileChunks(outgoing, offset.coerceAtLeast(0L), null) }
                        .onFailure {
                            listener.onState(
                                context.getString(
                                    R.string.chat_file_resume_failed,
                                    outgoing.kind,
                                    it.message ?: it.javaClass.simpleName,
                                ),
                            )
                        }
                }
            }
            FILE_CMD_ACK -> {
                val fileId = msg.optString("fileId")
                outgoingFiles.remove(fileId)
            }
        }
    }

    private fun requestPendingFileResumes() {
        pendingFiles.forEach { (fileId, pending) ->
            writeFileControl(
                JSONObject().apply {
                    put("cmd", FILE_CMD_REQUEST)
                    put("fileId", fileId)
                    put("offset", pending.file.length())
                },
            )
        }
    }

    private fun resumeUnackedOutgoingFiles() {
        outgoingFiles.values.toList().forEach { outgoing ->
            sendExecutor.execute {
                runCatching { writeFileChunks(outgoing, 0L, null) }
                    .onFailure {
                        listener.onState(
                            context.getString(
                                R.string.chat_file_resume_failed,
                                outgoing.kind,
                                it.message ?: it.javaClass.simpleName,
                            ),
                        )
                    }
            }
        }
    }

    private fun handleProfileJson(json: String) {
        // The shell already carries small thumbnails inline; full photos/videos stream in
        // afterwards as FILE_CHUNK(purpose=profile) and get patched in via onProfileMedia.
        listener.onProfile(UserProfile.fromJson(json))
    }

    private fun handleFileChunk(input: DataInputStream, length: Int) {
        if (length < 4) throw IOException(context.getString(R.string.chat_bad_frame, length))
        val headerLen = input.readInt()
        if (headerLen <= 0 || headerLen > length - 4) {
            throw IOException(context.getString(R.string.chat_bad_frame, length))
        }
        val headerBytes = ByteArray(headerLen)
        input.readFully(headerBytes)
        val chunkLen = length - 4 - headerLen
        val chunk = ByteArray(chunkLen)
        input.readFully(chunk)

        val header = JSONObject(String(headerBytes, Charsets.UTF_8))
        val fileId = header.optString("fileId")
        if (fileId.isBlank()) return
        if (completedIncomingFiles.contains(fileId)) {
            writeFileControl(
                JSONObject().apply {
                    put("cmd", FILE_CMD_ACK)
                    put("fileId", fileId)
                },
            )
            return
        }
        val kind = header.optString("kind")
        val total = header.optLong("total")
        val offset = header.optLong("offset")
        val sha256 = header.optString("sha256")
        val durationMs = header.optInt("durationMs")
        val purpose = header.optString("purpose").ifBlank { PURPOSE_CHAT }
        val mediaId = header.optString("mediaId")
        val pending = pendingFiles.getOrPut(fileId) {
            PendingFile(
                file = File(cacheDir, "$kind-in-${System.currentTimeMillis()}-${fileId.take(8)}${extForKind(kind)}"),
                kind = kind,
                total = total,
                sha256 = sha256,
                durationMs = durationMs,
                purpose = purpose,
                mediaId = mediaId,
            )
        }
        if (offset != pending.file.length()) {
            listener.onState(context.getString(R.string.chat_file_chunk_offset_mismatch, kind, offset, pending.file.length()))
            writeFileControl(
                JSONObject().apply {
                    put("cmd", FILE_CMD_REQUEST)
                    put("fileId", fileId)
                    put("offset", pending.file.length())
                },
            )
            return
        }
        pending.file.appendBytes(chunk)
        listener.onState(
            context.getString(
                R.string.chat_file_chunk_progress,
                kind,
                pending.file.length() * 100 / total.coerceAtLeast(1L),
            ),
        )
        if (pending.file.length() >= pending.total) {
            pendingFiles.remove(fileId)
            val actual = sha256Hex(pending.file)
            if (pending.sha256.isNotBlank() && actual != pending.sha256) {
                pending.file.delete()
                listener.onState(context.getString(R.string.chat_file_checksum_failed, kind))
                return
            }
            completedIncomingFiles.add(fileId)
            if (pending.purpose == PURPOSE_PROFILE) {
                listener.onProfileMedia(pending.mediaId, pending.file)
            } else {
                when (pending.kind) {
                    FILE_KIND_VOICE -> listener.onVoice(pending.file, pending.durationMs)
                    FILE_KIND_IMAGE -> listener.onImage(pending.file)
                    FILE_KIND_VIDEO -> listener.onVideo(pending.file)
                    else -> listener.onState(context.getString(R.string.chat_unknown_file_kind, pending.kind))
                }
            }
            writeFileControl(
                JSONObject().apply {
                    put("cmd", FILE_CMD_ACK)
                    put("fileId", fileId)
                },
            )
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
        // Shell = descriptors + small inline thumbnails (avatar/prompt-audio stay inline); the
        // full photo/video files stream separately via FILE_CHUNK(purpose=profile). The mediaId
        // is stable, so reconnect resends dedupe and resume through the same FILE_CONTROL path.
        writeFrame(ChatProtocol.TYPE_PROFILE, profile.toJson().toByteArray(Charsets.UTF_8))
        if (!peerSupports(FEATURE_FILE_CHUNK)) return@enqueue
        profile.allMedia().forEach { media ->
            val path = media.localPath
            if (media.mediaId.isBlank() || path.isBlank()) return@forEach
            val file = File(path)
            if (!file.exists() || file.length() == 0L) return@forEach
            val kind = if (media.kind == com.localconnect.speedtest.model.ProfileMedia.KIND_VIDEO) FILE_KIND_VIDEO else FILE_KIND_IMAGE
            val outgoing = newOutgoingFile(kind, file, purpose = PURPOSE_PROFILE, mediaId = media.mediaId)
            writeFileChunks(outgoing, 0L, null)
        }
    }

    fun sendText(text: String) = enqueue {
        writeFrame(ChatProtocol.TYPE_TEXT, text.toByteArray(Charsets.UTF_8))
    }

    fun sendCallSignal(signal: String) = enqueue {
        writeFrame(ChatProtocol.TYPE_CALL_SIGNAL, signal.toByteArray(Charsets.UTF_8))
    }

    fun sendVoice(file: File, durationMs: Int) = enqueue {
        if (peerSupports(FEATURE_FILE_CHUNK)) {
            val outgoing = newOutgoingFile(FILE_KIND_VOICE, file, durationMs)
            writeFileChunks(outgoing, 0L, null)
        } else {
            val header = ByteBuffer.allocate(4).putInt(durationMs).array()
            writeFileFrame(ChatProtocol.TYPE_VOICE, header, file)
        }
    }

    fun sendImage(file: File) = enqueue {
        if (peerSupports(FEATURE_FILE_CHUNK)) {
            val outgoing = newOutgoingFile(FILE_KIND_IMAGE, file)
            writeFileChunks(outgoing, 0L, null)
        } else {
            writeFileFrame(ChatProtocol.TYPE_IMAGE, null, file)
        }
    }

    fun sendVideo(
        file: File,
        onProgress: (sent: Long, total: Long) -> Unit,
        onDone: (ok: Boolean, error: String?) -> Unit,
    ) {
        if (sendExecutor.isShutdown) return
        sendExecutor.execute {
            try {
                if (!connected) throw IOException(context.getString(R.string.chat_not_connected_peer))
                if (peerSupports(FEATURE_FILE_CHUNK)) {
                    val outgoing = newOutgoingFile(FILE_KIND_VIDEO, file)
                    writeFileChunks(outgoing, 0L, onProgress)
                } else {
                    writeFileFrame(ChatProtocol.TYPE_VIDEO, null, file, onProgress)
                }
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
                listener.onState(
                    context.getString(R.string.chat_send_failed_state, e.message ?: e.javaClass.simpleName),
                )
            }
        }
    }

    private fun writeFrame(type: Byte, payload: ByteArray) {
        val out = output ?: throw IOException(context.getString(R.string.chat_not_connected_yet))
        synchronized(writeLock) {
            out.writeByte(type.toInt())
            out.writeInt(payload.size)
            out.write(payload)
            out.flush()
        }
    }

    private fun writeHello() {
        val hello = JSONObject().apply {
            put("type", "HELLO")
            put("protocol", ChatProtocol.PROTOCOL_VERSION)
            put("platform", "android")
            put("role", if (isHost) "host" else "client")
            put("features", org.json.JSONArray().apply {
                put(FEATURE_FILE_CHUNK)
                put(FEATURE_FILE_RESUME)
                put(FEATURE_CALL_SIGNAL)
                put(FEATURE_MEDIA_STATS)
            })
        }.toString().toByteArray(Charsets.UTF_8)
        runCatching { writeFrame(ChatProtocol.TYPE_HELLO, hello) }
    }

    private fun writeFileControl(json: JSONObject): Boolean =
        runCatching {
            writeFrame(ChatProtocol.TYPE_FILE_CONTROL, json.toString().toByteArray(Charsets.UTF_8))
            true
        }.getOrDefault(false)

    private fun newOutgoingFile(
        kind: String,
        file: File,
        durationMs: Int = 0,
        purpose: String = PURPOSE_CHAT,
        mediaId: String = "",
    ): OutgoingFile =
        OutgoingFile(
            // Profile media uses the stable mediaId as fileId so reconnect resends dedupe/resume.
            fileId = if (purpose == PURPOSE_PROFILE && mediaId.isNotBlank()) "profile-$mediaId" else UUID.randomUUID().toString(),
            kind = kind,
            file = file,
            total = file.length(),
            sha256 = sha256Hex(file),
            durationMs = durationMs,
            purpose = purpose,
            mediaId = mediaId,
        ).also { outgoingFiles[it.fileId] = it }

    private fun writeFileChunks(
        outgoing: OutgoingFile,
        startOffset: Long,
        onProgress: ((Long, Long) -> Unit)? = null,
    ) {
        var offset = startOffset.coerceIn(0L, outgoing.total)
        outgoing.file.inputStream().use { input ->
            var skipped = 0L
            while (skipped < offset) {
                val n = input.skip(offset - skipped)
                if (n <= 0) break
                skipped += n
            }
            val buf = ByteArray(ChatProtocol.CHUNK)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                val chunk = buf.copyOf(n)
                val header = JSONObject().apply {
                    put("fileId", outgoing.fileId)
                    put("kind", outgoing.kind)
                    put("mime", mimeForKind(outgoing.kind))
                    put("offset", offset)
                    put("total", outgoing.total)
                    put("sha256", outgoing.sha256)
                    if (outgoing.durationMs > 0) put("durationMs", outgoing.durationMs)
                    if (outgoing.purpose != PURPOSE_CHAT) put("purpose", outgoing.purpose)
                    if (outgoing.mediaId.isNotBlank()) put("mediaId", outgoing.mediaId)
                }.toString().toByteArray(Charsets.UTF_8)
                val payload = ByteArrayOutputStream(4 + header.size + chunk.size).apply {
                    write(ByteBuffer.allocate(4).putInt(header.size).array())
                    write(header)
                    write(chunk)
                }.toByteArray()
                writeFrame(ChatProtocol.TYPE_FILE_CHUNK, payload)
                offset += n
                onProgress?.invoke(offset, outgoing.total)
            }
        }
    }

    private fun writeFileFrame(
        type: Byte,
        header: ByteArray?,
        file: File,
        onProgress: ((Long, Long) -> Unit)? = null,
    ) {
        val out = output ?: throw IOException(context.getString(R.string.chat_not_connected_peer))
        val headerLen = header?.size ?: 0
        val fileLen = file.length()
        if (fileLen + headerLen > ChatProtocol.MAX_PAYLOAD) {
            throw IOException(
                context.getString(
                    R.string.chat_file_too_large,
                    fileLen / 1024 / 1024,
                    ChatProtocol.MAX_PAYLOAD / 1024 / 1024,
                ),
            )
        }
        synchronized(writeLock) {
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

    private fun candidatePorts(): List<Int> =
        if (port == ChatProtocol.PORT) listOf(ChatProtocol.PORT) else listOf(port, ChatProtocol.PORT)

    private fun sha256Hex(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(ChatProtocol.CHUNK)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun extForKind(kind: String): String = when (kind) {
        FILE_KIND_VOICE -> ".m4a"
        FILE_KIND_VIDEO -> ".mp4"
        else -> ".jpg"
    }

    private fun mimeForKind(kind: String): String = when (kind) {
        FILE_KIND_VOICE -> "audio/mp4"
        FILE_KIND_VIDEO -> "video/mp4"
        else -> "image/jpeg"
    }

    companion object {
        private const val FILE_KIND_VOICE = "voice"
        private const val FILE_KIND_IMAGE = "image"
        private const val FILE_KIND_VIDEO = "video"
        private const val FILE_CMD_REQUEST = "REQUEST"
        private const val FILE_CMD_ACK = "ACK"
        private const val PURPOSE_CHAT = "chat"
        private const val PURPOSE_PROFILE = "profile"
        private const val FEATURE_FILE_CHUNK = "file_chunk"
        private const val FEATURE_FILE_RESUME = "file_resume"
        private const val FEATURE_CALL_SIGNAL = "call_signal"
        private const val FEATURE_MEDIA_STATS = "media_stats"
        private const val HELLO_WAIT_MS = 900L
    }
}
