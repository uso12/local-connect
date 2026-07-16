package com.localconnect.speedtest.media

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.Matrix
import android.view.Surface
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Compresses/downscales an imported video with MediaCodec so profile videos stay reasonably
 * sized for on-device storage and FILE_CHUNK streaming (media is stored as files and streamed —
 * never base64'd into JSON). Quality presets are user-selectable at import (1080p/720p/480p).
 *
 * Decoder → GL (scale) → encoder input surface → H.264 encoder → MP4 muxer; the audio track is
 * copied through unchanged. Everything is wrapped so ANY failure (unsupported codec, GL/EGL
 * quirk on an OEM, malformed input) returns false instead of throwing — callers fall back to a
 * cover-frame-only profile rather than crashing.
 */
object VideoTranscoder {

    private const val TIMEOUT_US = 10_000L
    private const val OUTPUT_VIDEO_MIME = "video/avc"

    /**
     * @return true if [outFile] now holds a transcoded MP4; false on any failure (outFile is
     *         deleted in that case). Run off the main thread — this is CPU/GPU heavy.
     */
    fun transcode(
        context: Context,
        input: Uri,
        outFile: File,
        maxDimension: Int = 480,
        targetBitrate: Int = 1_500_000,
        targetFps: Int = 30,
    ): Boolean {
        var extractor: MediaExtractor? = null
        var audioExtractor: MediaExtractor? = null
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var inputSurface: InputSurface? = null
        var outputSurface: OutputSurface? = null
        var muxerStarted = false
        var completed = false
        try {
            extractor = MediaExtractor().apply { setDataSource(context, input, null) }
            val videoTrack = firstTrack(extractor, "video/") ?: return false
            extractor.selectTrack(videoTrack)
            val inFormat = extractor.getTrackFormat(videoTrack)
            val srcW = inFormat.getInteger(MediaFormat.KEY_WIDTH)
            val srcH = inFormat.getInteger(MediaFormat.KEY_HEIGHT)
            val rotation = if (inFormat.containsKey(MediaFormat.KEY_ROTATION)) {
                inFormat.getInteger(MediaFormat.KEY_ROTATION)
            } else {
                0
            }
            val (outW, outH) = fit(srcW, srcH, maxDimension)

            val outFormat = MediaFormat.createVideoFormat(OUTPUT_VIDEO_MIME, outW, outH).apply {
                setInteger(
                    MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface,
                )
                setInteger(MediaFormat.KEY_BIT_RATE, targetBitrate)
                setInteger(MediaFormat.KEY_FRAME_RATE, targetFps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            }
            encoder = MediaCodec.createEncoderByType(OUTPUT_VIDEO_MIME)
            encoder.configure(outFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            inputSurface = InputSurface(encoder.createInputSurface())
            inputSurface.makeCurrent()
            encoder.start()

            outputSurface = OutputSurface()
            decoder = MediaCodec.createDecoderByType(inFormat.getString(MediaFormat.KEY_MIME)!!)
            // Zero out the rotation before configuring the decoder. On API 21+ a decoder rendering
            // to a Surface applies KEY_ROTATION itself (it lands in the SurfaceTexture's transform
            // matrix), so portrait clips would arrive pre-rotated and get squeezed into the
            // unrotated (landscape) encoder canvas — and the muxer orientation hint below would
            // then rotate them a second time. Keeping frames in encoded orientation end-to-end and
            // letting the orientation hint handle display rotation preserves the aspect ratio.
            inFormat.setInteger(MediaFormat.KEY_ROTATION, 0)
            decoder.configure(inFormat, outputSurface.surface, null, 0)
            decoder.start()

            // Prepare optional audio passthrough.
            var audioInFormat: MediaFormat? = null
            audioExtractor = MediaExtractor().apply { setDataSource(context, input, null) }
            val audioTrack = firstTrack(audioExtractor, "audio/")
            if (audioTrack != null) {
                audioExtractor.selectTrack(audioTrack)
                audioInFormat = runCatching { audioExtractor.getTrackFormat(audioTrack) }.getOrNull()
            }

            muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer.setOrientationHint(rotation)

            val info = MediaCodec.BufferInfo()
            var videoMuxIndex = -1
            var audioMuxIndex = -1
            var inputDone = false
            var decodeDone = false
            var encodeDone = false

            while (!encodeDone) {
                if (!inputDone) {
                    val inIndex = decoder.dequeueInputBuffer(TIMEOUT_US)
                    if (inIndex >= 0) {
                        val buf = decoder.getInputBuffer(inIndex)!!
                        val size = extractor.readSampleData(buf, 0)
                        if (size < 0) {
                            decoder.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(inIndex, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }

                if (!decodeDone) {
                    val outIndex = decoder.dequeueOutputBuffer(info, TIMEOUT_US)
                    if (outIndex >= 0) {
                        val render = info.size > 0
                        decoder.releaseOutputBuffer(outIndex, render)
                        if (render) {
                            outputSurface.awaitNewImage()
                            outputSurface.drawImage()
                            inputSurface.setPresentationTime(info.presentationTimeUs * 1000)
                            inputSurface.swapBuffers()
                        }
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                            decodeDone = true
                            encoder.signalEndOfInputStream()
                        }
                    }
                }

                var encIndex = encoder.dequeueOutputBuffer(info, TIMEOUT_US)
                while (encIndex >= 0 || encIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    if (encIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        videoMuxIndex = muxer.addTrack(encoder.outputFormat)
                        if (audioInFormat != null) {
                            audioMuxIndex = runCatching { muxer.addTrack(audioInFormat!!) }.getOrDefault(-1)
                        }
                        muxer.start()
                        muxerStarted = true
                    } else {
                        val encBuf = encoder.getOutputBuffer(encIndex)!!
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                        if (info.size > 0 && muxerStarted) {
                            encBuf.position(info.offset)
                            encBuf.limit(info.offset + info.size)
                            muxer.writeSampleData(videoMuxIndex, encBuf, info)
                        }
                        val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        encoder.releaseOutputBuffer(encIndex, false)
                        if (eos) {
                            encodeDone = true
                            break
                        }
                    }
                    encIndex = encoder.dequeueOutputBuffer(info, TIMEOUT_US)
                }
            }

            if (muxerStarted && audioMuxIndex >= 0) {
                runCatching { copyAudio(audioExtractor, muxer, audioMuxIndex) }
            }
            completed = muxerStarted
        } catch (_: Throwable) {
            runCatching { outFile.delete() }
            return false
        } finally {
            runCatching { if (muxerStarted) muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            runCatching { inputSurface?.release() }
            runCatching { outputSurface?.release() }
            runCatching { extractor?.release() }
            runCatching { audioExtractor?.release() }
        }
        // Check the file only AFTER the finally block ran muxer.stop() — the MP4 isn't finalized
        // (moov atom written) until then, so checking length inside the try was order-fragile.
        return completed && outFile.exists() && outFile.length() > 0
    }

    private fun copyAudio(extractor: MediaExtractor, muxer: MediaMuxer, trackIndex: Int) {
        val buffer = ByteBuffer.allocate(512 * 1024)
        val info = MediaCodec.BufferInfo()
        while (true) {
            val size = extractor.readSampleData(buffer, 0)
            if (size < 0) break
            info.offset = 0
            info.size = size
            info.presentationTimeUs = extractor.sampleTime
            info.flags = if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) {
                MediaCodec.BUFFER_FLAG_KEY_FRAME
            } else {
                0
            }
            muxer.writeSampleData(trackIndex, buffer, info)
            extractor.advance()
        }
    }

    private fun firstTrack(extractor: MediaExtractor, prefix: String): Int? {
        for (i in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith(prefix)) return i
        }
        return null
    }

    /** Scale to fit within maxDim on the long edge, preserving aspect, rounded to even numbers. */
    private fun fit(w: Int, h: Int, maxDim: Int): Pair<Int, Int> {
        val longEdge = maxOf(w, h)
        if (longEdge <= maxDim) return even(w) to even(h)
        val scale = maxDim.toFloat() / longEdge
        return even((w * scale).toInt()) to even((h * scale).toInt())
    }

    private fun even(v: Int): Int = (v / 2) * 2

    // ---- EGL/GL glue (standard AOSP CTS transcode pattern) ----

    private class InputSurface(private val surface: Surface) {
        private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
        private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
        private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE

        init {
            eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val version = IntArray(2)
            EGL14.eglInitialize(eglDisplay, version, 0, version, 1)
            val attribs = intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                0x3142, 1, // EGL_RECORDABLE_ANDROID
                EGL14.EGL_NONE,
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            EGL14.eglChooseConfig(eglDisplay, attribs, 0, configs, 0, 1, numConfigs, 0)
            val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
            eglContext = EGL14.eglCreateContext(eglDisplay, configs[0], EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
            val surfaceAttribs = intArrayOf(EGL14.EGL_NONE)
            eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, configs[0], surface, surfaceAttribs, 0)
        }

        fun makeCurrent() {
            EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
        }

        fun swapBuffers(): Boolean = EGL14.eglSwapBuffers(eglDisplay, eglSurface)

        fun setPresentationTime(nsecs: Long) {
            EGLExt14.setPresentationTime(eglDisplay, eglSurface, nsecs)
        }

        fun release() {
            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                EGL14.eglDestroySurface(eglDisplay, eglSurface)
                EGL14.eglDestroyContext(eglDisplay, eglContext)
                EGL14.eglReleaseThread()
                EGL14.eglTerminate(eglDisplay)
            }
            surface.release()
            eglDisplay = EGL14.EGL_NO_DISPLAY
            eglContext = EGL14.EGL_NO_CONTEXT
            eglSurface = EGL14.EGL_NO_SURFACE
        }
    }

    private object EGLExt14 {
        fun setPresentationTime(display: EGLDisplay, surface: EGLSurface, nsecs: Long) {
            android.opengl.EGLExt.eglPresentationTimeANDROID(display, surface, nsecs)
        }
    }

    private class OutputSurface : SurfaceTexture.OnFrameAvailableListener {
        val surface: Surface
        private val surfaceTexture: SurfaceTexture
        private val renderer = TextureRender()
        private val frameLock = Object()
        private var frameAvailable = false

        init {
            renderer.init()
            surfaceTexture = SurfaceTexture(renderer.textureId)
            surfaceTexture.setOnFrameAvailableListener(this)
            surface = Surface(surfaceTexture)
        }

        fun awaitNewImage() {
            val timeoutMs = 2500L
            synchronized(frameLock) {
                val deadline = System.currentTimeMillis() + timeoutMs
                while (!frameAvailable) {
                    val remaining = deadline - System.currentTimeMillis()
                    if (remaining <= 0) break
                    frameLock.wait(remaining)
                }
                frameAvailable = false
            }
            surfaceTexture.updateTexImage()
        }

        fun drawImage() {
            renderer.drawFrame(surfaceTexture)
        }

        override fun onFrameAvailable(st: SurfaceTexture) {
            synchronized(frameLock) {
                frameAvailable = true
                frameLock.notifyAll()
            }
        }

        fun release() {
            surface.release()
            surfaceTexture.release()
        }
    }

    private class TextureRender {
        var textureId = 0
            private set
        private var program = 0
        private var uMvpHandle = 0
        private var uStHandle = 0
        private var aPosHandle = 0
        private var aTexHandle = 0
        private val mvp = FloatArray(16)
        private val st = FloatArray(16)
        private val vertices: FloatBuffer

        init {
            val data = floatArrayOf(
                -1f, -1f, 0f, 0f, 0f,
                1f, -1f, 0f, 1f, 0f,
                -1f, 1f, 0f, 0f, 1f,
                1f, 1f, 0f, 1f, 1f,
            )
            vertices = ByteBuffer.allocateDirect(data.size * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
                .apply { put(data); position(0) }
            Matrix.setIdentityM(mvp, 0)
            Matrix.setIdentityM(st, 0)
        }

        fun init() {
            program = buildProgram(VERTEX_SHADER, FRAGMENT_SHADER)
            aPosHandle = GLES20.glGetAttribLocation(program, "aPosition")
            aTexHandle = GLES20.glGetAttribLocation(program, "aTextureCoord")
            uMvpHandle = GLES20.glGetUniformLocation(program, "uMVPMatrix")
            uStHandle = GLES20.glGetUniformLocation(program, "uSTMatrix")
            val textures = IntArray(1)
            GLES20.glGenTextures(1, textures, 0)
            textureId = textures[0]
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        }

        fun drawFrame(st1: SurfaceTexture) {
            st1.getTransformMatrix(st)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            GLES20.glUseProgram(program)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)

            vertices.position(0)
            GLES20.glVertexAttribPointer(aPosHandle, 3, GLES20.GL_FLOAT, false, 20, vertices)
            GLES20.glEnableVertexAttribArray(aPosHandle)
            vertices.position(3)
            GLES20.glVertexAttribPointer(aTexHandle, 2, GLES20.GL_FLOAT, false, 20, vertices)
            GLES20.glEnableVertexAttribArray(aTexHandle)

            GLES20.glUniformMatrix4fv(uMvpHandle, 1, false, mvp, 0)
            GLES20.glUniformMatrix4fv(uStHandle, 1, false, st, 0)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glFinish()
        }

        private fun buildProgram(vs: String, fs: String): Int {
            val v = loadShader(GLES20.GL_VERTEX_SHADER, vs)
            val f = loadShader(GLES20.GL_FRAGMENT_SHADER, fs)
            val p = GLES20.glCreateProgram()
            GLES20.glAttachShader(p, v)
            GLES20.glAttachShader(p, f)
            GLES20.glLinkProgram(p)
            return p
        }

        private fun loadShader(type: Int, src: String): Int {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, src)
            GLES20.glCompileShader(shader)
            return shader
        }

        companion object {
            private const val VERTEX_SHADER =
                "uniform mat4 uMVPMatrix;\n" +
                    "uniform mat4 uSTMatrix;\n" +
                    "attribute vec4 aPosition;\n" +
                    "attribute vec4 aTextureCoord;\n" +
                    "varying vec2 vTextureCoord;\n" +
                    "void main() {\n" +
                    "  gl_Position = uMVPMatrix * aPosition;\n" +
                    "  vTextureCoord = (uSTMatrix * aTextureCoord).xy;\n" +
                    "}\n"

            private const val FRAGMENT_SHADER =
                "#extension GL_OES_EGL_image_external : require\n" +
                    "precision mediump float;\n" +
                    "varying vec2 vTextureCoord;\n" +
                    "uniform samplerExternalOES sTexture;\n" +
                    "void main() {\n" +
                    "  gl_FragColor = texture2D(sTexture, vTextureCoord);\n" +
                    "}\n"
        }
    }
}
