package com.localconnect.speedtest.chat

import android.content.Context
import com.localconnect.speedtest.R
import com.localconnect.speedtest.model.ProfileJsonValidator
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
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.Collections
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock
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
        fun onVoice(file: File, durationMs: Int, waveform: FloatArray?)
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
    /** Small interactive frames: profile shell, text, call signals and file control. */
    private val sendExecutor = Executors.newSingleThreadExecutor()
    /** Bulk file/profile bytes. writeFrame locks per chunk so control can interleave safely. */
    private val mediaExecutor = Executors.newSingleThreadExecutor()
    private val writeLock = ReentrantLock(true)

    private data class PendingFile(
        val file: File,
        val kind: String,
        val total: Long,
        val sha256: String,
        val durationMs: Int,
        val purpose: String,
        val mediaId: String,
        val waveform: String,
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
        val waveform: String,
    )

    private val pendingFiles = mutableMapOf<String, PendingFile>()
    private val completedIncomingFiles = Collections.synchronizedSet(mutableSetOf<String>())
    private val outgoingFiles = Collections.synchronizedMap(mutableMapOf<String, OutgoingFile>())
    private val ledger = TransferLedger.get(context)

    /** fileIds queued/in flight on the media lane — a ledger replay and a fresh profile send must
     *  not both stream the same bytes after a reconnect. */
    private val queuedFileSends = Collections.synchronizedSet(mutableSetOf<String>())

    /** fileIds the peer has ACKed in this session's lifetime — re-streaming them only produces a
     *  per-chunk ACK storm on the other side. Cleared per fileId on NACK so a retry can pass. */
    private val remoteCompletedSends = Collections.synchronizedSet(mutableSetOf<String>())

    /** Send callbacks awaiting the remote ACK/NACK; success is end-to-end, not local-write. */
    private data class PendingSendResult(
        val onDone: (Boolean, String?) -> Unit,
        val timeout: java.util.concurrent.ScheduledFuture<*>,
    )

    private val pendingSendResults =
        Collections.synchronizedMap(mutableMapOf<String, PendingSendResult>())

    /** ACK/NACK that raced ahead of the sender registering its callback: null = success. */
    private val earlySendResults = Collections.synchronizedMap(mutableMapOf<String, String?>())
    private val ackTimeoutExecutor = Executors.newSingleThreadScheduledExecutor()
    private val helloLock = Object()

    @Volatile
    private var peerFeatures: Set<String>? = null

    fun isConnected(): Boolean = connected

    fun start() {
        if (running) return
        running = true
        ledger.sweep(context.cacheDir)
        restoreFromLedger()
        thread(name = "chat-session", isDaemon = true) {
            if (isHost) hostLoop() else clientLoop()
        }
    }

    /**
     * Rehydrate transfer state written before a process death. Incoming partials are safe to
     * restore unconditionally — the REQUEST we send is ignored by a sender that never offered
     * that fileId. Outgoing records are restored for profile media only: the session has no peer
     * identity yet, and a chat file recorded before the restart must not auto-replay to whoever
     * connects next.
     */
    private fun restoreFromLedger() {
        ledger.completedIds().forEach { completedIncomingFiles.add(it) }
        ledger.incomingRecords().forEach { rec ->
            val file = File(rec.path)
            if (file.exists()) {
                pendingFiles[rec.fileId] = PendingFile(
                    file = file,
                    kind = rec.kind,
                    total = rec.total,
                    sha256 = rec.sha256,
                    durationMs = rec.durationMs,
                    purpose = rec.purpose,
                    mediaId = rec.mediaId,
                    waveform = rec.waveform,
                )
            } else {
                ledger.forgetIncoming(rec.fileId)
            }
        }
        ledger.outgoingRecords().forEach { rec ->
            val file = File(rec.path)
            if (rec.purpose == PURPOSE_PROFILE && file.exists() && file.length() == rec.total) {
                outgoingFiles[rec.fileId] = OutgoingFile(
                    fileId = rec.fileId,
                    kind = rec.kind,
                    file = file,
                    total = rec.total,
                    sha256 = rec.sha256,
                    durationMs = rec.durationMs,
                    purpose = rec.purpose,
                    mediaId = rec.mediaId,
                    waveform = rec.waveform,
                )
            } else {
                ledger.ackOutgoing(rec.fileId)
            }
        }
    }

    fun stop() {
        running = false
        serverSockets.toList().forEach { runCatching { it.close() } }
        serverSockets.clear()
        runCatching { socket?.close() }
        sendExecutor.shutdown()
        mediaExecutor.shutdown()
        ackTimeoutExecutor.shutdownNow()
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
            if (!ChatProtocol.isPayloadLengthValid(type, len)) {
                throw IOException(context.getString(R.string.chat_bad_frame, len))
            }
            when (type) {
                ChatProtocol.TYPE_HELLO -> {
                    val bytes = ByteArray(len)
                    input.readFully(bytes)
                    val hello = decodeUtf8(bytes)
                    handleHello(hello)
                    listener.onState(context.getString(R.string.chat_protocol_hello, hello.take(96)))
                }

                ChatProtocol.TYPE_PROFILE -> {
                    val bytes = ByteArray(len)
                    input.readFully(bytes)
                    handleProfileJson(decodeUtf8(bytes))
                }

                ChatProtocol.TYPE_TEXT -> {
                    val bytes = ByteArray(len)
                    input.readFully(bytes)
                    listener.onText(decodeUtf8(bytes))
                }

                ChatProtocol.TYPE_VOICE -> {
                    val duration = input.readInt()
                    val file = readToFile(input, len - 4, "voice", ".m4a")
                    listener.onVoice(file, duration, null)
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
                    val signal = decodeUtf8(bytes)
                    if (!ChatProtocol.isKnownCallSignal(signal)) {
                        throw IOException("unknown call signal")
                    }
                    listener.onCallSignal(signal)
                }

                ChatProtocol.TYPE_FILE_CHUNK -> {
                    handleFileChunk(input, len)
                }

                ChatProtocol.TYPE_FILE_CONTROL -> {
                    val bytes = ByteArray(len)
                    input.readFully(bytes)
                    handleFileControl(decodeUtf8(bytes))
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
        val features = ChatJsonValidator.parseHello(json)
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
        val msg = ChatJsonValidator.parseFileControl(json)
        when (msg.command) {
            FILE_CMD_REQUEST -> {
                val outgoing = outgoingFiles[msg.fileId] ?: return
                if (msg.offset > outgoing.total) throw IOException("file resume offset is out of range")
                // A full replay already streaming this file makes an offset re-send redundant —
                // the receiver's offset check tolerates the overlap and re-REQUESTs if needed.
                if (!queuedFileSends.add(msg.fileId)) return
                enqueueMedia {
                    try {
                        writeFileChunks(outgoing, msg.offset, null)
                    } catch (e: Exception) {
                        listener.onState(
                            context.getString(
                                R.string.chat_file_resume_failed,
                                outgoing.kind,
                                e.message ?: e.javaClass.simpleName,
                            ),
                        )
                    } finally {
                        queuedFileSends.remove(msg.fileId)
                    }
                }
            }
            FILE_CMD_ACK -> {
                outgoingFiles.remove(msg.fileId)
                ledger.ackOutgoing(msg.fileId)
                remoteCompletedSends.add(msg.fileId)
                completeSendResult(msg.fileId, true, null)
            }
            FILE_CMD_NACK -> {
                // The peer received every byte but the SHA-256 check failed: the transfer is
                // poisoned, not resumable. Drop the record so a retry starts a fresh transfer.
                outgoingFiles.remove(msg.fileId)
                ledger.ackOutgoing(msg.fileId)
                remoteCompletedSends.remove(msg.fileId)
                completeSendResult(msg.fileId, false, context.getString(R.string.chat_error_checksum))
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
            queueFileSend(outgoing.fileId) { outgoing }
        }
    }

    private fun handleProfileJson(json: String) {
        // The shell already carries small thumbnails inline; full photos/videos stream in
        // afterwards as FILE_CHUNK(purpose=profile) and get patched in via onProfileMedia.
        ProfileJsonValidator.requireValid(json)
        listener.onProfile(UserProfile.fromJson(json))
    }

    private fun handleFileChunk(input: DataInputStream, length: Int) {
        if (length < 4) throw IOException(context.getString(R.string.chat_bad_frame, length))
        val headerLen = input.readInt()
        if (!ChatProtocol.isFileChunkLayoutValid(length, headerLen)) {
            throw IOException(context.getString(R.string.chat_bad_frame, length))
        }
        val chunkLen = length - 4 - headerLen
        val headerBytes = ByteArray(headerLen)
        input.readFully(headerBytes)
        val chunk = ByteArray(chunkLen)
        input.readFully(chunk)

        val header = ChatJsonValidator.parseFileChunkHeader(decodeUtf8(headerBytes))
        if (header.offset > header.total - chunkLen) {
            throw IOException("file chunk exceeds declared total")
        }
        if (completedIncomingFiles.contains(header.fileId)) {
            writeFileControl(
                JSONObject().apply {
                    put("cmd", FILE_CMD_ACK)
                    put("fileId", header.fileId)
                },
            )
            return
        }
        val pending = pendingFiles[header.fileId] ?: PendingFile(
            // Partials stage in the persistent transfers dir so an interrupted file survives a
            // process kill; the finished file moves into the session cache before dispatch.
            file = ledger.partialFile(header.fileId, extForKind(header.kind)),
            kind = header.kind,
            total = header.total,
            sha256 = header.sha256,
            durationMs = header.durationMs,
            purpose = header.purpose,
            mediaId = header.mediaId,
            waveform = header.waveform,
        ).also { created ->
            pendingFiles[header.fileId] = created
            ledger.recordIncoming(
                TransferLedger.IncomingRecord(
                    fileId = header.fileId,
                    path = created.file.path,
                    kind = created.kind,
                    total = created.total,
                    sha256 = created.sha256,
                    durationMs = created.durationMs,
                    purpose = created.purpose,
                    mediaId = created.mediaId,
                    waveform = created.waveform,
                ),
            )
        }
        if (pending.kind != header.kind || pending.total != header.total ||
            pending.sha256 != header.sha256 || pending.purpose != header.purpose ||
            pending.mediaId != header.mediaId || pending.durationMs != header.durationMs ||
            pending.waveform != header.waveform
        ) {
            throw IOException("file chunk metadata changed mid-transfer")
        }
        if (header.offset != pending.file.length()) {
            listener.onState(
                context.getString(
                    R.string.chat_file_chunk_offset_mismatch,
                    header.kind,
                    header.offset,
                    pending.file.length(),
                ),
            )
            writeFileControl(
                JSONObject().apply {
                    put("cmd", FILE_CMD_REQUEST)
                    put("fileId", header.fileId)
                    put("offset", pending.file.length())
                },
            )
            return
        }
        pending.file.appendBytes(chunk)
        listener.onState(
            context.getString(
                R.string.chat_file_chunk_progress,
                header.kind,
                pending.file.length() * 100 / pending.total,
            ),
        )
        if (pending.file.length() == pending.total) {
            pendingFiles.remove(header.fileId)
            val actual = sha256Hex(pending.file)
            if (pending.sha256.isNotBlank() && actual != pending.sha256) {
                pending.file.delete()
                ledger.forgetIncoming(header.fileId)
                if (peerSupports(FEATURE_FILE_NACK)) {
                    // Without this the sender's UI reports success on a file we just discarded.
                    // Gated on HELLO: older builds disconnect on an unknown control command.
                    writeFileControl(
                        JSONObject().apply {
                            put("cmd", FILE_CMD_NACK)
                            put("fileId", header.fileId)
                        },
                    )
                }
                listener.onState(context.getString(R.string.chat_file_checksum_failed, header.kind))
                return
            }
            completedIncomingFiles.add(header.fileId)
            ledger.markCompleted(header.fileId)
            val delivered = moveIntoSessionCache(pending.file, header.fileId, pending.kind)
            if (pending.purpose == PURPOSE_PROFILE) {
                listener.onProfileMedia(pending.mediaId, delivered)
            } else {
                when (pending.kind) {
                    FILE_KIND_VOICE -> listener.onVoice(
                        delivered,
                        pending.durationMs,
                        VoiceWaveform.decode(pending.waveform),
                    )
                    FILE_KIND_IMAGE -> listener.onImage(delivered)
                    FILE_KIND_VIDEO -> listener.onVideo(delivered)
                    else -> throw IOException("unknown completed file kind")
                }
            }
            writeFileControl(
                JSONObject().apply {
                    put("cmd", FILE_CMD_ACK)
                    put("fileId", header.fileId)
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
        // Queue full-resolution media only after the shell is on the wire, on the bulk lane. Text
        // and call signals can now pass between 64 KiB chunks instead of waiting behind a video.
        enqueueMedia {
            profile.allMedia()
                // Photos upgrade the visible card quickly; playable videos are the largest and
                // intentionally trail them on the background lane.
                .sortedBy { it.kind == com.localconnect.speedtest.model.ProfileMedia.KIND_VIDEO }
                .forEach { media ->
                val path = media.localPath
                if (media.mediaId.isBlank() || path.isBlank()) return@forEach
                val file = File(path)
                if (!file.exists() || file.length() == 0L) return@forEach
                val kind = if (media.kind == com.localconnect.speedtest.model.ProfileMedia.KIND_VIDEO) {
                    FILE_KIND_VIDEO
                } else {
                    FILE_KIND_IMAGE
                }
                // queueFileSend dedupes against the ledger replay that runs on reconnect and
                // against media this peer has already ACKed — re-streaming acked profile bytes
                // was why re-entering a chat felt slow.
                queueFileSend("profile-${media.mediaId}") {
                    newOutgoingFile(kind, file, purpose = PURPOSE_PROFILE, mediaId = media.mediaId)
                }
            }
        }
    }

    fun sendText(text: String) = enqueue {
        writeFrame(ChatProtocol.TYPE_TEXT, text.toByteArray(Charsets.UTF_8))
    }

    fun sendCallSignal(signal: String) = enqueue {
        writeFrame(ChatProtocol.TYPE_CALL_SIGNAL, signal.toByteArray(Charsets.UTF_8))
    }

    fun sendVoice(
        file: File,
        durationMs: Int,
        waveform: FloatArray,
        onDone: ((ok: Boolean, error: String?) -> Unit)? = null,
    ) = enqueueMedia {
        if (peerSupports(FEATURE_FILE_CHUNK)) {
            val encodedWaveform = if (peerSupports(FEATURE_VOICE_WAVEFORM)) {
                VoiceWaveform.encode(waveform)
            } else {
                ""
            }
            writeChunksEndToEnd(
                newOutgoingFile(FILE_KIND_VOICE, file, durationMs, encodedWaveform),
                onProgress = null,
                onDone = onDone,
            )
        } else {
            try {
                val header = ByteBuffer.allocate(4).putInt(durationMs).array()
                writeFileFrame(ChatProtocol.TYPE_VOICE, header, file)
                // Legacy peers never ACK: local write success is the only signal that exists.
                onDone?.invoke(true, null)
            } catch (e: Exception) {
                onDone?.invoke(false, e.message ?: e.javaClass.simpleName)
                throw e
            }
        }
    }

    fun sendImage(file: File, onDone: ((ok: Boolean, error: String?) -> Unit)? = null) = enqueueMedia {
        if (peerSupports(FEATURE_FILE_CHUNK)) {
            writeChunksEndToEnd(newOutgoingFile(FILE_KIND_IMAGE, file), onProgress = null, onDone = onDone)
        } else {
            try {
                writeFileFrame(ChatProtocol.TYPE_IMAGE, null, file)
                onDone?.invoke(true, null)
            } catch (e: Exception) {
                onDone?.invoke(false, e.message ?: e.javaClass.simpleName)
                throw e
            }
        }
    }

    fun sendVideo(
        file: File,
        onProgress: (sent: Long, total: Long) -> Unit,
        onDone: (ok: Boolean, error: String?) -> Unit,
    ) {
        if (mediaExecutor.isShutdown) return
        mediaExecutor.execute {
            if (peerSupports(FEATURE_FILE_CHUNK)) {
                val outgoing = try {
                    if (!connected) throw IOException(context.getString(R.string.chat_not_connected_peer))
                    newOutgoingFile(FILE_KIND_VIDEO, file)
                } catch (e: Exception) {
                    onDone(false, e.message ?: e.javaClass.simpleName)
                    return@execute
                }
                writeChunksEndToEnd(outgoing, onProgress, onDone)
            } else {
                try {
                    if (!connected) throw IOException(context.getString(R.string.chat_not_connected_peer))
                    writeFileFrame(ChatProtocol.TYPE_VIDEO, null, file, onProgress)
                    onDone(true, null)
                } catch (e: Exception) {
                    onDone(false, e.message ?: e.javaClass.simpleName)
                }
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

    /**
     * Queue [build]'s file on the media lane unless a send for [fileId] is already queued, in
     * flight, or ACKed by this peer. When [onDone] is present the result is end-to-end: it fires
     * on the remote ACK (success), NACK (checksum failure), or timeout — never on local write.
     */
    private fun queueFileSend(
        fileId: String,
        onProgress: ((Long, Long) -> Unit)? = null,
        onDone: ((Boolean, String?) -> Unit)? = null,
        build: () -> OutgoingFile,
    ) {
        if (remoteCompletedSends.contains(fileId)) return
        if (!queuedFileSends.add(fileId)) return
        enqueueMedia {
            try {
                val outgoing = build()
                writeFileChunks(outgoing, 0L, onProgress)
                if (onDone != null) awaitRemoteResult(fileId, onDone)
            } catch (e: Exception) {
                onDone?.invoke(false, e.message ?: e.javaClass.simpleName)
                throw e
            } finally {
                queuedFileSends.remove(fileId)
            }
        }
    }

    private fun awaitRemoteResult(fileId: String, onDone: (Boolean, String?) -> Unit) {
        // The receiver may ACK between our last chunk hitting the socket and this registration.
        earlySendResults.remove(fileId)?.let { error ->
            onDone(error == null, error)
            return
        }
        if (ackTimeoutExecutor.isShutdown) return
        val timeout = ackTimeoutExecutor.schedule({
            pendingSendResults.remove(fileId)?.onDone?.invoke(
                false,
                context.getString(R.string.chat_error_no_ack),
            )
        }, ACK_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        pendingSendResults[fileId] = PendingSendResult(onDone, timeout)
        // Close the race where the ACK landed between the early-result check above and the
        // registration: consume it now or the timeout would report a false failure.
        earlySendResults.remove(fileId)?.let { error ->
            pendingSendResults.remove(fileId)?.let { pending ->
                pending.timeout.cancel(false)
                pending.onDone(error == null, error)
            }
        }
    }

    /**
     * Stream [outgoing] on the calling (media-lane) thread with an end-to-end result: [onDone]
     * fires on the remote ACK, NACK, or timeout — never on the local socket write alone.
     */
    private fun writeChunksEndToEnd(
        outgoing: OutgoingFile,
        onProgress: ((Long, Long) -> Unit)?,
        onDone: ((Boolean, String?) -> Unit)?,
    ) {
        queuedFileSends.add(outgoing.fileId)
        try {
            writeFileChunks(outgoing, 0L, onProgress)
            if (onDone != null) awaitRemoteResult(outgoing.fileId, onDone)
        } catch (e: Exception) {
            listener.onState(
                context.getString(R.string.chat_send_failed_state, e.message ?: e.javaClass.simpleName),
            )
            onDone?.invoke(false, e.message ?: e.javaClass.simpleName)
        } finally {
            queuedFileSends.remove(outgoing.fileId)
        }
    }

    private fun completeSendResult(fileId: String, ok: Boolean, error: String?) {
        val pending = pendingSendResults.remove(fileId)
        if (pending != null) {
            pending.timeout.cancel(false)
            pending.onDone(ok, error)
        } else if (queuedFileSends.contains(fileId)) {
            earlySendResults[fileId] = if (ok) null else error
        }
    }

    private fun enqueueMedia(block: () -> Unit) {
        if (mediaExecutor.isShutdown) return
        mediaExecutor.execute {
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
        if (!ChatProtocol.isPayloadLengthValid(type, payload.size)) {
            throw IOException(
                "invalid outgoing frame length ${payload.size} for type ${type.toInt()}",
            )
        }
        val out = output ?: throw IOException(context.getString(R.string.chat_not_connected_yet))
        writeLock.withLock {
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
                put(FEATURE_VOICE_WAVEFORM)
                put(FEATURE_FILE_NACK)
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
        waveform: String = "",
        purpose: String = PURPOSE_CHAT,
        mediaId: String = "",
    ): OutgoingFile {
        require(file.length() in 1..ChatProtocol.MAX_FILE_BYTES) { "file size is out of range" }
        return OutgoingFile(
            // Profile media uses the stable mediaId as fileId so reconnect resends dedupe/resume.
            fileId = if (purpose == PURPOSE_PROFILE && mediaId.isNotBlank()) "profile-$mediaId" else UUID.randomUUID().toString(),
            kind = kind,
            file = file,
            total = file.length(),
            sha256 = sha256Hex(file),
            durationMs = durationMs,
            purpose = purpose,
            mediaId = mediaId,
            waveform = waveform,
        ).also {
            outgoingFiles[it.fileId] = it
            ledger.recordOutgoing(
                TransferLedger.OutgoingRecord(
                    fileId = it.fileId,
                    kind = it.kind,
                    path = it.file.path,
                    total = it.total,
                    sha256 = it.sha256,
                    durationMs = it.durationMs,
                    purpose = it.purpose,
                    mediaId = it.mediaId,
                    waveform = it.waveform,
                ),
            )
        }
    }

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
                    if (outgoing.waveform.isNotBlank()) put("waveform", outgoing.waveform)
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
        val maxPayload = ChatProtocol.maxPayloadFor(type)
        val payloadLength = fileLen + headerLen
        if (payloadLength < 0 || payloadLength > maxPayload || payloadLength > Int.MAX_VALUE) {
            throw IOException(
                context.getString(
                    R.string.chat_file_too_large,
                    fileLen / 1024 / 1024,
                    maxPayload / 1024 / 1024,
                ),
            )
        }
        writeLock.withLock {
            out.writeByte(type.toInt())
            out.writeInt(payloadLength.toInt())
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

    /**
     * A verified file leaves the persistent transfers dir for the session cache, keeping the
     * documented privacy behaviour: completed chat media is deleted with the session on exit.
     */
    private fun moveIntoSessionCache(file: File, fileId: String, kind: String): File {
        val target = File(
            cacheDir,
            "$kind-in-${System.currentTimeMillis()}-${fileId.take(8)}${extForKind(kind)}",
        )
        if (file.renameTo(target)) return target
        return runCatching {
            file.copyTo(target, overwrite = true).also { file.delete() }
        }.getOrDefault(file)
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

    private fun decodeUtf8(bytes: ByteArray): String =
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()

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
        private const val FILE_CMD_NACK = "NACK"
        private const val PURPOSE_CHAT = "chat"
        private const val PURPOSE_PROFILE = "profile"
        private const val FEATURE_FILE_CHUNK = "file_chunk"
        private const val FEATURE_FILE_RESUME = "file_resume"
        private const val FEATURE_CALL_SIGNAL = "call_signal"
        private const val FEATURE_MEDIA_STATS = "media_stats"
        private const val FEATURE_VOICE_WAVEFORM = "voice_waveform_v1"
        private const val FEATURE_FILE_NACK = "file_nack"
        private const val HELLO_WAIT_MS = 900L

        /** Post-write grace for the remote ACK; covers receiver-side buffering plus SHA-256. */
        private const val ACK_TIMEOUT_MS = 30_000L
    }
}
