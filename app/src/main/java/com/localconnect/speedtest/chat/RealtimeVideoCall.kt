package com.localconnect.speedtest.chat

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.util.Size
import android.view.View
import android.widget.ImageView
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.localconnect.speedtest.R
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

class RealtimeVideoCall(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val isHost: Boolean,
    private val peerIp: String,
    private val mediaPort: Int = ChatProtocol.VIDEO_MEDIA_PORT,
    private val localView: ImageView,
    private val remoteView: ImageView,
    private val panel: View,
    private val onState: (String) -> Unit,
) {
    private val running = AtomicBoolean(false)
    private val cameraExecutor = Executors.newSingleThreadExecutor()
    private val sendQueue = ArrayBlockingQueue<ByteArray>(2)
    private val serverSockets = Collections.synchronizedList(mutableListOf<ServerSocket>())
    private var socket: Socket? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var localFrames = 0
    private var receivedFrames = 0
    private var lastFrameMs = 0L
    private var lastStatusMs = 0L
    private var currentFrameIntervalMs = DEFAULT_FRAME_INTERVAL_MS
    private var currentJpegQuality = DEFAULT_JPEG_QUALITY
    private var lastKbps = 0
    private var lastFps = 0
    private val sentBytesWindow = AtomicLong(0)
    private val sentFramesWindow = AtomicInteger(0)
    private val droppedFramesWindow = AtomicInteger(0)
    private val totalDroppedFrames = AtomicInteger(0)
    @Volatile
    private var connectedPeer: String? = null

    fun isRunning(): Boolean = running.get()

    fun start(): Boolean {
        if (running.get()) return true
        if (context.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            onState(context.getString(R.string.call_video_no_permission))
            return false
        }
        return try {
            running.set(true)
            panel.post { panel.visibility = View.VISIBLE }
            startTransport()
            startCamera()
            reportStats(force = true)
            true
        } catch (e: Exception) {
            onState(context.getString(R.string.call_video_start_failed, e.message ?: e.javaClass.simpleName))
            stop()
            false
        }
    }

    fun stop() {
        if (!running.getAndSet(false)) return
        serverSockets.toList().forEach { runCatching { it.close() } }
        serverSockets.clear()
        runCatching { socket?.close() }
        runCatching { cameraProvider?.unbindAll() }
        cameraExecutor.shutdownNow()
        socket = null
        connectedPeer = null
        sendQueue.clear()
        panel.post { panel.visibility = View.GONE }
        onState(context.getString(R.string.call_video_ended))
    }

    /**
     * If the negotiated session port failed to reach the peer (see SessionPorts), fall back
     * to also trying the legacy fixed port — same dual-listen/dual-try pattern ChatSession
     * and SignalChannel already use, so a stale/default port on one side doesn't silently
     * strand the call with no diagnostic beyond "never connects".
     */
    private fun candidatePorts(): List<Int> =
        if (mediaPort == ChatProtocol.VIDEO_MEDIA_PORT) listOf(ChatProtocol.VIDEO_MEDIA_PORT) else listOf(mediaPort, ChatProtocol.VIDEO_MEDIA_PORT)

    private fun startTransport() {
        if (isHost) {
            candidatePorts().forEach { listenPort ->
                thread(name = "lc-video-tcp-host-$listenPort", isDaemon = true) {
                    val server = runCatching {
                        ServerSocket().apply {
                            reuseAddress = true
                            bind(InetSocketAddress(listenPort))
                        }
                    }.getOrElse { e ->
                        if (running.get()) {
                            onState(context.getString(R.string.call_video_start_failed, e.message ?: e.javaClass.simpleName))
                        }
                        return@thread
                    }
                    serverSockets.add(server)
                    while (running.get()) {
                        val accepted = runCatching { server.accept() }.getOrNull() ?: break
                        serveConnection(accepted)
                    }
                }
            }
        } else {
            thread(name = "lc-video-tcp-client", isDaemon = true) {
                while (running.get()) {
                    val connected = candidatePorts().firstNotNullOfOrNull { candidate ->
                        runCatching {
                            Socket().apply {
                                tcpNoDelay = true
                                connect(InetSocketAddress(peerIp, candidate), CONNECT_TIMEOUT_MS)
                            }
                        }.getOrNull()
                    }
                    if (connected != null) {
                        serveConnection(connected)
                    }
                    if (running.get()) Thread.sleep(RECONNECT_DELAY_MS)
                }
            }
        }
    }

    private fun serveConnection(s: Socket) {
        runCatching { socket?.close() }
        socket = s
        connectedPeer = s.inetAddress?.hostAddress ?: peerIp
        reportStats(force = true)
        val input = DataInputStream(BufferedInputStream(s.getInputStream(), IO_BUFFER_BYTES))
        val output = DataOutputStream(BufferedOutputStream(s.getOutputStream(), IO_BUFFER_BYTES))
        val sender = thread(name = "lc-video-tcp-send", isDaemon = true) {
            sendLoop(output)
        }
        try {
            receiveLoop(input)
        } catch (_: Exception) {
        } finally {
            runCatching { s.close() }
            if (socket === s) {
                socket = null
                connectedPeer = null
            }
            sender.interrupt()
            reportStats(force = true)
        }
    }

    private fun sendLoop(output: DataOutputStream) {
        try {
            while (running.get()) {
                val jpeg = sendQueue.poll(500, TimeUnit.MILLISECONDS) ?: continue
                runCatching {
                    output.writeInt(jpeg.size)
                    output.write(jpeg)
                    output.flush()
                    sentBytesWindow.addAndGet(jpeg.size.toLong())
                    sentFramesWindow.incrementAndGet()
                }.onFailure {
                    return
                }
            }
        } catch (_: InterruptedException) {
            // sender.interrupt() from serveConnection()'s finally block lands here while
            // parked in poll(); this is the normal teardown signal, not an error.
        } catch (_: Exception) {
        }
    }

    private fun receiveLoop(input: DataInputStream) {
        while (running.get()) {
            val length = input.readInt()
            if (length <= 0 || length > MAX_FRAME_BYTES) break
            val bytes = ByteArray(length)
            input.readFully(bytes)
            showJpeg(remoteView, bytes)
            receivedFrames++
            reportStats()
        }
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            if (!running.get()) return@addListener
            val provider = future.get()
            cameraProvider = provider
            val analysis = ImageAnalysis.Builder()
                .setResolutionSelector(
                    ResolutionSelector.Builder()
                        .setResolutionStrategy(
                            ResolutionStrategy(
                                Size(FRAME_WIDTH, FRAME_HEIGHT),
                                ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                            ),
                        )
                        .build(),
                )
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
                .also {
                    it.setAnalyzer(cameraExecutor) { image ->
                        try {
                            if (!running.get()) return@setAnalyzer
                            val now = System.currentTimeMillis()
                            if (now - lastFrameMs >= currentFrameIntervalMs) {
                                lastFrameMs = now
                                runCatching {
                                    val jpeg = imageToJpeg(image)
                                    offerFrame(jpeg)
                                    localFrames++
                                    showJpeg(localView, jpeg)
                                    reportStats()
                                }.onFailure { e ->
                                    reportCaptureFailure(e)
                                }
                            }
                        } finally {
                            image.close()
                        }
                    }
                }
            provider.unbindAll()
            bindCamera(provider, analysis)
        }, ContextCompat.getMainExecutor(context))
    }

    private fun bindCamera(provider: ProcessCameraProvider, analysis: ImageAnalysis) {
        val selectors = listOf(CameraSelector.DEFAULT_FRONT_CAMERA, CameraSelector.DEFAULT_BACK_CAMERA)
        for (selector in selectors) {
            val bound = runCatching {
                provider.bindToLifecycle(lifecycleOwner, selector, analysis)
            }.isSuccess
            if (bound) return
        }
        onState(context.getString(R.string.call_video_no_camera))
    }

    private fun offerFrame(jpeg: ByteArray) {
        if (jpeg.size > MAX_FRAME_BYTES) return
        if (!sendQueue.offer(jpeg)) {
            sendQueue.poll()
            droppedFramesWindow.incrementAndGet()
            totalDroppedFrames.incrementAndGet()
            sendQueue.offer(jpeg)
        }
    }

    private fun imageToJpeg(image: ImageProxy): ByteArray {
        val nv21 = yuv420ToNv21(image)
        val crop = image.cropRect
        val yuv = YuvImage(nv21, ImageFormat.NV21, crop.width(), crop.height(), null)
        val baos = ByteArrayOutputStream()
        yuv.compressToJpeg(Rect(0, 0, crop.width(), crop.height()), currentJpegQuality, baos)
        return baos.toByteArray()
    }

    private fun yuv420ToNv21(image: ImageProxy): ByteArray {
        val crop = image.cropRect
        val width = crop.width()
        val height = crop.height()
        val ySize = width * height
        val out = ByteArray(ySize + ySize / 2)
        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]
        val yBuffer = yPlane.buffer
        var outPos = 0
        for (row in 0 until height) {
            val srcRow = crop.top + row
            val rowStart = srcRow * yPlane.rowStride + crop.left * yPlane.pixelStride
            for (col in 0 until width) {
                out[outPos++] = yBuffer.get(rowStart + col * yPlane.pixelStride)
            }
        }
        val uBuffer = uPlane.buffer
        val vBuffer = vPlane.buffer
        val chromaHeight = height / 2
        val chromaWidth = width / 2
        val cropTop = crop.top / 2
        val cropLeft = crop.left / 2
        for (row in 0 until chromaHeight) {
            val uRow = (cropTop + row) * uPlane.rowStride
            val vRow = (cropTop + row) * vPlane.rowStride
            for (col in 0 until chromaWidth) {
                out[outPos++] = vBuffer.get(vRow + (cropLeft + col) * vPlane.pixelStride)
                out[outPos++] = uBuffer.get(uRow + (cropLeft + col) * uPlane.pixelStride)
            }
        }
        return out
    }

    private fun reportCaptureFailure(e: Throwable) {
        val now = System.currentTimeMillis()
        if (now - lastStatusMs < 2000) return
        lastStatusMs = now
        onState(context.getString(R.string.call_video_frame_failed, e.message ?: e.javaClass.simpleName))
    }

    private fun reportStats(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastStatusMs < 1200) return
        val elapsedMs = (now - lastStatusMs).coerceAtLeast(1L)
        lastStatusMs = now
        adaptQuality(elapsedMs)
        val target = connectedPeer ?: peerIp
        onState(
            context.getString(
                R.string.call_video_stats,
                localFrames,
                receivedFrames,
                "TCP $target",
                lastKbps,
                lastFps,
                currentJpegQuality,
                sendQueue.size,
                totalDroppedFrames.get(),
            ),
        )
    }

    private fun adaptQuality(elapsedMs: Long) {
        val bytes = sentBytesWindow.getAndSet(0)
        val frames = sentFramesWindow.getAndSet(0)
        val drops = droppedFramesWindow.getAndSet(0)
        lastKbps = ((bytes * 8 * 1000) / elapsedMs / 1000).toInt()
        lastFps = ((frames * 1000) / elapsedMs).toInt()

        val overloaded = drops > 1 || sendQueue.remainingCapacity() == 0
        if (overloaded) {
            currentJpegQuality = (currentJpegQuality - QUALITY_STEP).coerceAtLeast(MIN_JPEG_QUALITY)
            currentFrameIntervalMs = (currentFrameIntervalMs + INTERVAL_STEP_MS).coerceAtMost(MAX_FRAME_INTERVAL_MS)
            return
        }

        val canImprove = frames > 0 && drops == 0 && lastKbps < IMPROVE_BELOW_KBPS
        if (canImprove) {
            currentJpegQuality = (currentJpegQuality + QUALITY_STEP).coerceAtMost(MAX_JPEG_QUALITY)
            currentFrameIntervalMs = (currentFrameIntervalMs - INTERVAL_STEP_MS).coerceAtLeast(MIN_FRAME_INTERVAL_MS)
        }
    }

    private fun showJpeg(view: ImageView, jpeg: ByteArray) {
        val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return
        view.post { view.setImageBitmap(bmp) }
    }

    companion object {
        private const val FRAME_WIDTH = 320
        private const val FRAME_HEIGHT = 240
        private const val DEFAULT_FRAME_INTERVAL_MS = 66L
        private const val MIN_FRAME_INTERVAL_MS = 50L
        private const val MAX_FRAME_INTERVAL_MS = 160L
        private const val INTERVAL_STEP_MS = 16L
        private const val DEFAULT_JPEG_QUALITY = 42
        private const val MIN_JPEG_QUALITY = 28
        private const val MAX_JPEG_QUALITY = 58
        private const val QUALITY_STEP = 4
        private const val IMPROVE_BELOW_KBPS = 3200
        private const val MAX_FRAME_BYTES = 256 * 1024
        private const val IO_BUFFER_BYTES = 64 * 1024
        private const val CONNECT_TIMEOUT_MS = 1500
        private const val RECONNECT_DELAY_MS = 500L
    }
}
