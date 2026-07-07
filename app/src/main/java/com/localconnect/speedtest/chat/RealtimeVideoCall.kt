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
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class RealtimeVideoCall(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val peerIp: String,
    private val localView: ImageView,
    private val remoteView: ImageView,
    private val panel: View,
    private val onState: (String) -> Unit,
) {
    private val running = AtomicBoolean(false)
    private val cameraExecutor = Executors.newSingleThreadExecutor()
    private var socket: DatagramSocket? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var frameId = 0
    private var lastFrameMs = 0L
    @Volatile
    private var learnedTarget: InetSocketAddress? = null

    fun isRunning(): Boolean = running.get()

    fun start(): Boolean {
        if (running.get()) return true
        if (context.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            onState("没有相机权限，无法开始视频通话")
            return false
        }
        return try {
            socket = DatagramSocket(null).apply {
                reuseAddress = true
                bind(InetSocketAddress(ChatProtocol.VIDEO_MEDIA_PORT))
            }
            running.set(true)
            panel.post { panel.visibility = View.VISIBLE }
            startReceiver()
            startCamera()
            onState("实时视频通话中")
            true
        } catch (e: Exception) {
            onState("实时视频启动失败：${e.message ?: e.javaClass.simpleName}")
            stop()
            false
        }
    }

    fun stop() {
        if (!running.getAndSet(false)) return
        runCatching { socket?.close() }
        runCatching { cameraProvider?.unbindAll() }
        socket = null
        cameraProvider = null
        panel.post { panel.visibility = View.GONE }
        onState("实时视频已结束")
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            val provider = future.get()
            cameraProvider = provider
            val analysis = ImageAnalysis.Builder()
                .setTargetResolution(Size(240, 180))
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
                .also {
                    it.setAnalyzer(cameraExecutor) { image ->
                        try {
                            if (!running.get()) return@setAnalyzer
                            val now = System.currentTimeMillis()
                            if (now - lastFrameMs >= FRAME_INTERVAL_MS) {
                                lastFrameMs = now
                                val jpeg = imageToJpeg(image)
                                sendFrame(jpeg)
                                showJpeg(localView, jpeg)
                            }
                        } finally {
                            image.close()
                        }
                    }
                }
            provider.unbindAll()
            provider.bindToLifecycle(
                lifecycleOwner,
                CameraSelector.DEFAULT_FRONT_CAMERA,
                analysis,
            )
        }, ContextCompat.getMainExecutor(context))
    }

    private fun startReceiver() {
        thread(name = "lc-video-recv", isDaemon = true) {
            val s = socket ?: return@thread
            val packetBuf = ByteArray(MAX_PACKET)
            val frames = ConcurrentHashMap<Int, FrameBuffer>()
            while (running.get()) {
                val packet = DatagramPacket(packetBuf, packetBuf.size)
                val length = runCatching {
                    s.receive(packet)
                    packet.length
                }.getOrDefault(-1)
                if (length <= HEADER_BYTES) continue
                learnedTarget = InetSocketAddress(packet.address, packet.port)
                val header = ByteBuffer.wrap(packet.data, 0, HEADER_BYTES)
                val id = header.int
                val index = header.short.toInt() and 0xffff
                val count = header.short.toInt() and 0xffff
                if (count <= 0 || count > MAX_CHUNKS || index >= count) continue
                val payload = packet.data.copyOfRange(HEADER_BYTES, length)
                val frame = frames.getOrPut(id) { FrameBuffer(count) }
                if (frame.put(index, payload)) {
                    showJpeg(remoteView, frame.bytes())
                    frames.keys.filter { it <= id - 8 }.forEach { frames.remove(it) }
                }
            }
        }
    }

    private fun sendFrame(jpeg: ByteArray) {
        val s = socket ?: return
        val target = learnedTarget ?: InetSocketAddress(peerIp, ChatProtocol.VIDEO_MEDIA_PORT)
        val id = frameId++
        val count = ((jpeg.size + CHUNK_BYTES - 1) / CHUNK_BYTES).coerceAtMost(MAX_CHUNKS)
        if (count <= 0 || jpeg.size > CHUNK_BYTES * MAX_CHUNKS) return
        for (i in 0 until count) {
            val start = i * CHUNK_BYTES
            val end = minOf(start + CHUNK_BYTES, jpeg.size)
            val header = ByteBuffer.allocate(HEADER_BYTES)
                .putInt(id)
                .putShort(i.toShort())
                .putShort(count.toShort())
                .array()
            val out = ByteArray(HEADER_BYTES + end - start)
            System.arraycopy(header, 0, out, 0, HEADER_BYTES)
            System.arraycopy(jpeg, start, out, HEADER_BYTES, end - start)
            runCatching { s.send(DatagramPacket(out, out.size, target)) }
        }
    }

    private fun imageToJpeg(image: ImageProxy): ByteArray {
        val nv21 = yuv420ToNv21(image)
        val yuv = YuvImage(nv21, ImageFormat.NV21, image.width, image.height, null)
        val baos = ByteArrayOutputStream()
        yuv.compressToJpeg(Rect(0, 0, image.width, image.height), JPEG_QUALITY, baos)
        return baos.toByteArray()
    }

    private fun yuv420ToNv21(image: ImageProxy): ByteArray {
        val width = image.width
        val height = image.height
        val ySize = width * height
        val out = ByteArray(ySize + ySize / 2)
        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]
        val yBuffer = yPlane.buffer
        var outPos = 0
        for (row in 0 until height) {
            yBuffer.position(row * yPlane.rowStride)
            yBuffer.get(out, outPos, width)
            outPos += width
        }
        val uBuffer = uPlane.buffer
        val vBuffer = vPlane.buffer
        val chromaHeight = height / 2
        val chromaWidth = width / 2
        for (row in 0 until chromaHeight) {
            val uRow = row * uPlane.rowStride
            val vRow = row * vPlane.rowStride
            for (col in 0 until chromaWidth) {
                out[outPos++] = vBuffer.get(vRow + col * vPlane.pixelStride)
                out[outPos++] = uBuffer.get(uRow + col * uPlane.pixelStride)
            }
        }
        return out
    }

    private fun showJpeg(view: ImageView, jpeg: ByteArray) {
        val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return
        view.post { view.setImageBitmap(bmp) }
    }

    private class FrameBuffer(private val count: Int) {
        private val chunks = arrayOfNulls<ByteArray>(count)
        private var received = 0

        @Synchronized
        fun put(index: Int, bytes: ByteArray): Boolean {
            if (chunks[index] == null) {
                chunks[index] = bytes
                received++
            }
            return received == count
        }

        fun bytes(): ByteArray {
            val total = chunks.sumOf { it?.size ?: 0 }
            val out = ByteArray(total)
            var pos = 0
            chunks.forEach { chunk ->
                if (chunk != null) {
                    System.arraycopy(chunk, 0, out, pos, chunk.size)
                    pos += chunk.size
                }
            }
            return out
        }
    }

    companion object {
        private const val FRAME_INTERVAL_MS = 220L
        private const val JPEG_QUALITY = 32
        private const val HEADER_BYTES = 8
        private const val CHUNK_BYTES = 900
        private const val MAX_CHUNKS = 64
        private const val MAX_PACKET = HEADER_BYTES + CHUNK_BYTES
    }
}
