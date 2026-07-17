package com.localconnect.speedtest.chat

import android.Manifest
import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Intent
import android.content.res.ColorStateList
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.MediaMetadataRetriever
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageView
import android.widget.Toast
import android.widget.VideoView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.content.res.AppCompatResources
import androidx.lifecycle.lifecycleScope
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.recyclerview.widget.LinearLayoutManager
import com.localconnect.speedtest.R
import com.localconnect.speedtest.databinding.ActivityChatBinding
import com.localconnect.speedtest.i18n.LocalizedActivity
import com.localconnect.speedtest.i18n.localizedGender
import com.localconnect.speedtest.model.ProfileStore
import com.localconnect.speedtest.model.UserProfile
import com.localconnect.speedtest.moderation.ContentModerator
import com.localconnect.speedtest.moderation.KeywordModerator
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ChatActivity : LocalizedActivity(), ChatSession.Listener {

    private lateinit var binding: ActivityChatBinding
    private lateinit var adapter: MessageAdapter
    private lateinit var myProfile: UserProfile
    private var session: ChatSession? = null
    private var peerIp: String? = null
    private var peerProfile: UserProfile? = null
    private var audioCall: RealtimeAudioCall? = null
    private var videoCall: RealtimeVideoCall? = null
    private var inAudioCall = false
    private var inVideoCall = false
    private var videoUsesAudio = false
    private var isHostMode = false
    private var chatPort = ChatProtocol.PORT
    private var audioPort = ChatProtocol.CALL_MEDIA_PORT
    private var videoPort = ChatProtocol.VIDEO_MEDIA_PORT
    private var lastAudioStatus = ""
    private var lastVideoStatus = ""
    private var linkUiState = ChatLinkUiState.CONNECTING
    private var hasConnectedOnce = false

    private val messages = mutableListOf<ChatMessage>()
    private val moderator: ContentModerator = KeywordModerator

    private var recorder: MediaRecorder? = null
    private var recordFile: File? = null
    private var recordStartMs = 0L
    private var recordMaxAmplitude = 0
    private val recordAmplitudeSamples = mutableListOf<Int>()
    private var player: MediaPlayer? = null
    private lateinit var sessionCacheDir: File

    private val ampHandler = Handler(Looper.getMainLooper())
    private val ampPoll = object : Runnable {
        override fun run() {
            val r = recorder ?: return
            runCatching { r.maxAmplitude }.getOrNull()?.let { amplitude ->
                recordMaxAmplitude = maxOf(recordMaxAmplitude, amplitude)
                recordAmplitudeSamples.add(amplitude)
            }
            ampHandler.postDelayed(this, 200)
        }
    }

    private val audioPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (!granted) toast(getString(R.string.chat_no_audio_permission))
        }

    private val cameraPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (!granted) toast(getString(R.string.chat_no_camera_permission))
        }

    private val imagePicker =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri == null) return@registerForActivityResult
            if (session?.isConnected() != true) {
                toast(getString(R.string.chat_not_connected_image))
                return@registerForActivityResult
            }
            val file = sessionFile("image-out", ".jpg")
            val ok = runCatching {
                val raw = contentResolver.openInputStream(uri)!!.use {
                    android.graphics.BitmapFactory.decodeStream(it)
                } ?: return@runCatching false
                // Bake the EXIF orientation into pixels before re-encoding — camera portraits
                // otherwise arrive sideways on the peer (JPEG re-encode drops the EXIF tag).
                val bmp = orientPickedBitmap(uri, raw)
                val scale = 1280f / maxOf(bmp.width, bmp.height, 1)
                val out = if (scale < 1f) {
                    android.graphics.Bitmap.createScaledBitmap(
                        bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true,
                    )
                } else {
                    bmp
                }
                file.outputStream().use { out.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, it) }
                true
            }.getOrDefault(false)
            if (!ok) {
                toast(getString(R.string.chat_image_process_failed))
                return@registerForActivityResult
            }
            deliverImage(file)
            addMessage(ChatMessage(
                ChatMessage.DIR_OUT, ChatProtocol.TYPE_IMAGE, "", file, 0, now(),
            ))
        }

    private fun deliverImage(file: File) {
        session?.sendImage(file) { ok, error ->
            if (!ok) runOnUiThread { offerResend(error) { deliverImage(file) } }
        }
    }

    /** A failed media send keeps its source file in the session cache, so retry is one tap. */
    private fun offerResend(error: String?, resend: () -> Unit) {
        if (isFinishing || isDestroyed) return
        MaterialAlertDialogBuilder(this)
            .setMessage(getString(R.string.chat_send_failed, error ?: getString(R.string.unknown_reason)))
            .setPositiveButton(R.string.chat_retry) { _, _ -> resend() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun orientPickedBitmap(uri: android.net.Uri, bitmap: android.graphics.Bitmap): android.graphics.Bitmap {
        val orientation = runCatching {
            contentResolver.openInputStream(uri)?.use {
                androidx.exifinterface.media.ExifInterface(it).getAttributeInt(
                    androidx.exifinterface.media.ExifInterface.TAG_ORIENTATION,
                    androidx.exifinterface.media.ExifInterface.ORIENTATION_NORMAL,
                )
            }
        }.getOrNull() ?: androidx.exifinterface.media.ExifInterface.ORIENTATION_NORMAL
        val degrees = when (orientation) {
            androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        return if (degrees == 0f) bitmap else android.graphics.Bitmap.createBitmap(
            bitmap, 0, 0, bitmap.width, bitmap.height,
            android.graphics.Matrix().apply { postRotate(degrees) }, true,
        )
    }

    private val videoCaptureLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val uri = result.data?.data ?: return@registerForActivityResult
            val file = sessionFile("video-out", ".mp4")
            try {
                contentResolver.openInputStream(uri)?.use { input ->
                    file.outputStream().use { input.copyTo(it) }
                }
            } catch (e: Exception) {
                toast(getString(R.string.chat_read_video_failed, e.message ?: e.javaClass.simpleName))
                return@registerForActivityResult
            }
            sendVideoFile(file)
        }

    private fun sendVideoFile(file: File) {
        val label = getString(
            R.string.chat_video_message,
            "%.1f".format(Locale.US, file.length() / 1024.0 / 1024.0),
        )
        addMessage(ChatMessage(
            ChatMessage.DIR_OUT, ChatProtocol.TYPE_VIDEO,
            "$label · ${getString(R.string.chat_sending_progress, 0)}", file, 0, now(),
        ))
        val index = messages.size - 1
        deliverVideo(file, index, label)
    }

    private fun deliverVideo(file: File, index: Int, label: String) {
        var lastPct = -1
        session?.sendVideo(
            file,
            onProgress = { sent, total ->
                val pct = if (total > 0) (sent * 100 / total).toInt() else 0
                if (pct >= lastPct + 5) {
                    lastPct = pct
                    runOnUiThread {
                        messages[index] = messages[index].copy(
                            text = "$label · ${getString(R.string.chat_sending_progress, pct)}",
                        )
                        adapter.notifyItemChanged(index)
                    }
                }
            },
            onDone = { ok, error ->
                runOnUiThread {
                    messages[index] = messages[index].copy(
                        text = if (ok) label else "$label · ${
                            getString(R.string.chat_send_failed, error ?: getString(R.string.unknown_reason))
                        }",
                    )
                    adapter.notifyItemChanged(index)
                    if (!ok) {
                        offerResend(error) {
                            messages[index] = messages[index].copy(
                                text = "$label · ${getString(R.string.chat_sending_progress, 0)}",
                            )
                            adapter.notifyItemChanged(index)
                            deliverVideo(file, index, label)
                        }
                    }
                }
            },
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityChatBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.imagePeerAvatar.clipToOutline = true
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        sessionCacheDir = File(cacheDir, "chat-session-${System.currentTimeMillis()}").apply { mkdirs() }

        myProfile = ProfileStore.load(this)
        if (!myProfile.isComplete()) {
            toast(getString(R.string.chat_profile_required))
            finish()
            return
        }

        adapter = MessageAdapter(messages, ::onMessageClick)
        binding.listMessages.layoutManager = LinearLayoutManager(this).apply { stackFromEnd = true }
        binding.listMessages.adapter = adapter

        binding.buttonSend.setOnClickListener { sendText() }
        binding.buttonVideo.setOnClickListener {
            binding.attachmentPanel.visibility = View.GONE
            chooseVideoSource()
        }
        binding.buttonImage.setOnClickListener {
            binding.attachmentPanel.visibility = View.GONE
            pickImage()
        }
        binding.buttonAttach.setOnClickListener {
            binding.attachmentPanel.visibility =
                if (binding.attachmentPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        binding.editMessage.doAfterTextChanged { updateComposerActions() }
        binding.buttonAudioCall.setOnClickListener { toggleAudioCall() }
        binding.buttonVideoCall.setOnClickListener { toggleVideoCall() }
        binding.cardPeerProfile.setOnClickListener { showPeerProfileDetails() }
        binding.switchStrictMode.setOnCheckedChangeListener { _, checked ->
            KeywordModerator.strictMode = checked
            addMessage(systemMessage(getString(if (checked) R.string.chat_strict_on else R.string.chat_strict_off)))
        }
        KeywordModerator.strictMode = binding.switchStrictMode.isChecked
        setupVoiceButton()

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }

        val isHost = intent.getStringExtra(EXTRA_MODE) == "host"
        isHostMode = isHost
        val hostIp = intent.getStringExtra(EXTRA_HOST_IP)
        chatPort = intent.getIntExtra(EXTRA_CHAT_PORT, ChatProtocol.PORT)
        audioPort = intent.getIntExtra(EXTRA_AUDIO_PORT, ChatProtocol.CALL_MEDIA_PORT)
        videoPort = intent.getIntExtra(EXTRA_VIDEO_PORT, ChatProtocol.VIDEO_MEDIA_PORT)
        peerIp = hostIp
        renderLinkState(ChatLinkUiState.CONNECTING)
        updateComposerActions()
        session = ChatSession(this, isHost, hostIp, chatPort, sessionCacheDir, this).also { it.start() }
    }

    override fun onDestroy() {
        endAudioCall(sendBye = true)
        endVideoCall(sendBye = true)
        session?.stop()
        runCatching { recorder?.release() }
        stopVoice()
        runCatching { sessionCacheDir.deleteRecursively() }
        ProfileCard.cleanupCache(this)
        super.onDestroy()
    }

    // ---------- 发送 ----------

    private fun sendText() {
        val text = binding.editMessage.text.toString().trim()
        if (text.isEmpty()) return
        binding.editMessage.setText("")
        lifecycleScope.launch {
            when (moderator.analyzeText(text)) {
                ContentModerator.Verdict.BLOCK -> {
                    addMessage(systemMessage(getString(R.string.chat_blocked_outgoing)))
                }

                ContentModerator.Verdict.SUSPICIOUS -> {
                    session?.sendText(text)
                    addMessage(ChatMessage(
                        ChatMessage.DIR_OUT,
                        ChatProtocol.TYPE_TEXT,
                        "⚠️ $text",
                        null,
                        0,
                        now(),
                    ))
                }

                ContentModerator.Verdict.OK -> {
                    session?.sendText(text)
                    addMessage(ChatMessage(ChatMessage.DIR_OUT, ChatProtocol.TYPE_TEXT, text, null, 0, now()))
                }
            }
        }
    }

    private fun pickImage() {
        if (session?.isConnected() != true) {
            toast(getString(R.string.chat_need_connected_image))
            return
        }
        imagePicker.launch("image/*")
    }

    /** Gallery videos were simply never wired up — camera capture was the only path. */
    private val galleryVideoPicker =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri == null) return@registerForActivityResult
            if (session?.isConnected() != true) {
                toast(getString(R.string.chat_need_connected_video))
                return@registerForActivityResult
            }
            val file = sessionFile("video-out", ".mp4")
            try {
                contentResolver.openInputStream(uri)?.use { input ->
                    file.outputStream().use { input.copyTo(it) }
                }
            } catch (e: Exception) {
                toast(getString(R.string.chat_read_video_failed, e.message ?: e.javaClass.simpleName))
                return@registerForActivityResult
            }
            if (file.length() > MAX_GALLERY_VIDEO_BYTES) {
                file.delete()
                toast(getString(R.string.chat_video_too_large, MAX_GALLERY_VIDEO_BYTES / 1024 / 1024))
                return@registerForActivityResult
            }
            sendVideoFile(file)
        }

    private fun chooseVideoSource() {
        if (session?.isConnected() != true) {
            toast(getString(R.string.chat_need_connected_video))
            return
        }
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setItems(
                arrayOf(
                    getString(R.string.chat_video_source_camera),
                    getString(R.string.chat_video_source_gallery),
                ),
            ) { _, which ->
                if (which == 0) captureVideo() else galleryVideoPicker.launch("video/*")
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun captureVideo() {
        if (session?.isConnected() != true) {
            toast(getString(R.string.chat_need_connected_video))
            return
        }
        val intent = Intent(MediaStore.ACTION_VIDEO_CAPTURE).apply {
            putExtra(MediaStore.EXTRA_DURATION_LIMIT, 15)
            putExtra(MediaStore.EXTRA_VIDEO_QUALITY, 0)
        }
        try {
            videoCaptureLauncher.launch(intent)
        } catch (_: Exception) {
            toast(getString(R.string.chat_no_camera_app))
        }
    }

    private fun toggleAudioCall() {
        if (inAudioCall || audioCall?.isRunning() == true) {
            endAudioCall(sendBye = true)
            return
        }
        if (inVideoCall || videoCall?.isRunning() == true) {
            toast(getString(R.string.chat_video_active_audio_disabled))
            return
        }
        if (session?.isConnected() != true) {
            toast(getString(R.string.chat_wait_connection_audio))
            return
        }
        if (peerIp.isNullOrBlank()) {
            toast(getString(R.string.chat_no_peer_retry))
            return
        }
        session?.sendCallSignal(ChatProtocol.CALL_INVITE_AUDIO)
        binding.textChatStatus.text = getString(R.string.chat_audio_invited)
        addMessage(systemMessage(getString(R.string.chat_audio_invited)))
    }

    private fun toggleVideoCall() {
        if (inVideoCall || videoCall?.isRunning() == true) {
            endVideoCall(sendBye = true)
            return
        }
        if (inAudioCall || audioCall?.isRunning() == true) {
            toast(getString(R.string.chat_audio_active_video_disabled))
            return
        }
        if (session?.isConnected() != true) {
            toast(getString(R.string.chat_wait_connection_video))
            return
        }
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
            return
        }
        if (peerIp.isNullOrBlank()) {
            toast(getString(R.string.chat_no_peer_retry))
            return
        }
        session?.sendCallSignal(ChatProtocol.CALL_INVITE_VIDEO)
        binding.textChatStatus.text = getString(R.string.chat_video_invited)
        addMessage(systemMessage(getString(R.string.chat_video_invited)))
    }

    private fun acceptAudioCall() {
        val ip = peerIp
        if (ip.isNullOrBlank()) {
            toast(getString(R.string.chat_no_peer_call))
            session?.sendCallSignal(ChatProtocol.CALL_REJECT)
            return
        }
        if (startAudioCall(ip)) session?.sendCallSignal(ChatProtocol.CALL_ACCEPT_AUDIO)
        else session?.sendCallSignal(ChatProtocol.CALL_REJECT)
    }

    private fun startAudioCall(ip: String): Boolean {
        if (audioCall?.isRunning() == true) return true
        val call = RealtimeAudioCall(this, isHostMode, ip, audioPort) { msg ->
            runOnUiThread {
                lastAudioStatus = msg
                refreshCallStatus()
                updateCallButtons()
            }
        }
        val ok = call.start()
        if (ok) {
            audioCall = call
            inAudioCall = true
            updateCallButtons()
            addMessage(systemMessage(getString(R.string.chat_audio_started)))
        }
        return ok
    }

    private fun endAudioCall(sendBye: Boolean) {
        val wasRunning = audioCall?.isRunning() == true || inAudioCall
        if (sendBye && wasRunning && !videoUsesAudio) {
            session?.sendCallSignal(ChatProtocol.CALL_BYE_AUDIO)
        }
        stopAudioTransport(showEndedMessage = wasRunning && !videoUsesAudio)
    }

    private fun stopAudioTransport(showEndedMessage: Boolean) {
        val wasRunning = audioCall?.isRunning() == true || inAudioCall
        audioCall?.stop()
        audioCall = null
        inAudioCall = false
        videoUsesAudio = false
        lastAudioStatus = ""
        refreshCallStatus(getString(R.string.chat_connected))
        updateCallButtons()
        if (wasRunning && showEndedMessage) addMessage(systemMessage(getString(R.string.chat_audio_ended)))
    }

    private fun acceptVideoCall() {
        val ip = peerIp
        if (ip.isNullOrBlank()) {
            toast(getString(R.string.chat_no_peer_video))
            session?.sendCallSignal(ChatProtocol.CALL_REJECT)
            return
        }
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
            session?.sendCallSignal(ChatProtocol.CALL_REJECT)
            return
        }
        if (startVideoCall(ip)) session?.sendCallSignal(ChatProtocol.CALL_ACCEPT_VIDEO)
        else session?.sendCallSignal(ChatProtocol.CALL_REJECT)
    }

    private fun startVideoCall(ip: String): Boolean {
        if (videoCall?.isRunning() == true) return true
        val call = RealtimeVideoCall(
            context = this,
            lifecycleOwner = this,
            isHost = isHostMode,
            peerIp = ip,
            mediaPort = videoPort,
            localView = binding.imageLocalVideo,
            remoteView = binding.imageRemoteVideo,
            panel = binding.videoCallPanel,
            onState = { msg ->
                runOnUiThread {
                    lastVideoStatus = msg
                    refreshCallStatus()
                    updateCallButtons()
                }
            },
        )
        val ok = call.start()
        if (ok) {
            videoCall = call
            inVideoCall = true
            updateCallButtons()
            startVideoAudio(ip)
            addMessage(systemMessage(getString(R.string.chat_video_started)))
        }
        return ok
    }

    private fun startVideoAudio(ip: String) {
        if (audioCall?.isRunning() == true) {
            videoUsesAudio = true
            return
        }
        val call = RealtimeAudioCall(this, isHostMode, ip, audioPort) { msg ->
            runOnUiThread {
                lastAudioStatus = msg
                refreshCallStatus()
            }
        }
        if (call.start()) {
            audioCall = call
            inAudioCall = true
            videoUsesAudio = true
            updateCallButtons()
        }
    }

    private fun endVideoCall(sendBye: Boolean) {
        val wasRunning = videoCall?.isRunning() == true || inVideoCall
        if (sendBye && wasRunning) session?.sendCallSignal(ChatProtocol.CALL_BYE_VIDEO)
        videoCall?.stop()
        videoCall = null
        inVideoCall = false
        if (videoUsesAudio) stopAudioTransport(showEndedMessage = false)
        lastVideoStatus = ""
        refreshCallStatus(getString(R.string.chat_connected))
        updateCallButtons()
        if (wasRunning) addMessage(systemMessage(getString(R.string.chat_video_ended)))
    }

    private fun refreshCallStatus(@Suppress("UNUSED_PARAMETER") fallback: String? = null) {
        when {
            inVideoCall -> binding.textChatStatus.setText(R.string.chat_video_active)
            inAudioCall -> binding.textChatStatus.setText(R.string.chat_audio_active)
            else -> renderLinkState(linkUiState)
        }
    }

    private fun updateCallButtons() {
        val canCall = linkUiState.callsAvailable
        val audioEnabled = canCall && (!inVideoCall) && (!videoUsesAudio)
        val videoEnabled = canCall && (!inAudioCall || inVideoCall)
        binding.buttonAudioCall.isEnabled = audioEnabled
        binding.buttonVideoCall.isEnabled = videoEnabled
        binding.buttonAudioCall.alpha = if (audioEnabled) 1f else 0.4f
        binding.buttonVideoCall.alpha = if (videoEnabled) 1f else 0.4f
        binding.buttonAudioCall.contentDescription = getString(
            if (inAudioCall && !videoUsesAudio) R.string.chat_end_audio else R.string.chat_audio_call,
        )
        binding.buttonVideoCall.contentDescription = getString(
            if (inVideoCall) R.string.chat_end_video else R.string.chat_video_call,
        )
        binding.buttonAudioCall.background = AppCompatResources.getDrawable(this,
            if (inAudioCall && !videoUsesAudio) R.drawable.bg_circle_accent else R.drawable.bg_circle_icon,
        )
        binding.buttonVideoCall.background = AppCompatResources.getDrawable(this,
            if (inVideoCall) R.drawable.bg_circle_accent else R.drawable.bg_circle_icon,
        )
        val tint = ColorStateList.valueOf(getColor(R.color.white_1))
        binding.buttonAudioCall.imageTintList = tint
        binding.buttonVideoCall.imageTintList = tint
    }

    private fun updateComposerActions() {
        val hasText = binding.editMessage.text?.toString()?.isNotBlank() == true
        binding.buttonSend.visibility = if (hasText) View.VISIBLE else View.GONE
        binding.buttonVoice.visibility = if (hasText) View.GONE else View.VISIBLE
    }

    private fun renderLinkState(state: ChatLinkUiState) {
        linkUiState = state
        binding.viewPeerPresence.setBackgroundResource(
            if (state.peerOnline) R.drawable.bg_presence_dot else R.drawable.bg_presence_dot_off,
        )
        binding.textConnectionBanner.visibility = if (state.showBanner) View.VISIBLE else View.GONE
        when (state) {
            ChatLinkUiState.CONNECTING -> {
                binding.textChatStatus.setText(R.string.chat_connecting)
                binding.textConnectionBanner.setText(R.string.chat_connecting_banner)
            }
            ChatLinkUiState.SYNCING_PROFILE -> {
                binding.textChatStatus.setText(R.string.chat_connected_wait_profile)
            }
            ChatLinkUiState.CONNECTED -> {
                binding.textChatStatus.setText(R.string.chat_connected_direct)
            }
            ChatLinkUiState.RECOVERING -> {
                binding.textChatStatus.setText(R.string.chat_reconnecting)
                binding.textConnectionBanner.setText(R.string.chat_connection_recovering)
            }
        }
        updateCallButtons()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupVoiceButton() {
        binding.buttonVoice.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> startRecording()
                MotionEvent.ACTION_UP -> stopRecording(send = true)
                MotionEvent.ACTION_CANCEL -> stopRecording(send = false)
            }
            true
        }
    }

    private fun startRecording() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        val file = sessionFile("voice-out", ".m4a")
        try {
            @Suppress("DEPRECATION")
            val r = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(this)
            } else {
                MediaRecorder()
            }
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setOutputFile(file.absolutePath)
            r.prepare()
            r.start()
            recorder = r
            recordFile = file
            recordStartMs = System.currentTimeMillis()
            recordMaxAmplitude = 0
            recordAmplitudeSamples.clear()
            runCatching { r.maxAmplitude } // 首次调用会复位计数
            ampHandler.postDelayed(ampPoll, 200)
            binding.buttonVoice.contentDescription = getString(R.string.chat_release_to_send)
            binding.buttonVoice.alpha = 0.72f
        } catch (e: Exception) {
            toast(getString(R.string.chat_record_failed, e.message ?: e.javaClass.simpleName))
            recorder = null
        }
    }

    private fun sessionFile(prefix: String, ext: String): File {
        if (!::sessionCacheDir.isInitialized) {
            sessionCacheDir = File(cacheDir, "chat-session-${System.currentTimeMillis()}").apply { mkdirs() }
        }
        return File(sessionCacheDir, "$prefix-${System.currentTimeMillis()}$ext")
    }

    private fun stopRecording(send: Boolean) {
        val r = recorder ?: return
        recorder = null
        ampHandler.removeCallbacks(ampPoll)
        runCatching { r.maxAmplitude }.getOrNull()?.let { amplitude ->
            recordMaxAmplitude = maxOf(recordMaxAmplitude, amplitude)
            recordAmplitudeSamples.add(amplitude)
        }
        binding.buttonVoice.contentDescription = getString(R.string.chat_hold_to_talk)
        binding.buttonVoice.alpha = 1f
        val duration = (System.currentTimeMillis() - recordStartMs).toInt()
        try {
            r.stop()
        } catch (_: Exception) {
            r.release()
            recordFile?.delete()
            return
        }
        r.release()
        val file = recordFile ?: return
        if (!send || duration < 600) {
            file.delete()
            if (send) toast(getString(R.string.chat_too_short))
            return
        }
        // 静音检测：全程振幅都低于阈值 → 视为没有语音输入，不发送
        if (recordMaxAmplitude < SILENCE_AMPLITUDE) {
            file.delete()
            toast(getString(R.string.chat_no_voice_detected))
            return
        }
        val waveform = VoiceWaveform.normalize(recordAmplitudeSamples)
        deliverVoice(file, duration, waveform)
        addMessage(ChatMessage(
            ChatMessage.DIR_OUT, ChatProtocol.TYPE_VOICE,
            getString(R.string.chat_voice_message, duration / 1000), file, duration, now(),
            waveform = waveform,
        ))
    }

    private fun deliverVoice(file: File, durationMs: Int, waveform: FloatArray) {
        session?.sendVoice(file, durationMs, waveform) { ok, error ->
            if (!ok) runOnUiThread { offerResend(error) { deliverVoice(file, durationMs, waveform) } }
        }
    }

    // ---------- 播放 ----------

    private fun onMessageClick(msg: ChatMessage) {
        val file = msg.file ?: return
        when (msg.type) {
            ChatProtocol.TYPE_IMAGE -> {
                if (msg.blurred) {
                    // 打码图第一次点击 → 就地取消打码显示原图
                    val idx = messages.indexOf(msg)
                    if (idx >= 0) {
                        messages[idx].blurred = false
                        adapter.notifyItemChanged(idx)
                    }
                    return
                }
                showImageFullScreen(file)
            }

            ChatProtocol.TYPE_VOICE -> toggleVoice(msg)

            ChatProtocol.TYPE_VIDEO -> playVideoFile(file)
        }
    }

    // ---------- 语音播放（波形进度）----------

    private var voicePlayingIndex = -1
    private var voiceFocusRequest: AudioFocusRequest? = null

    /** Voice notes take transient-duck focus; losing it (call, other media) stops playback. */
    private fun requestVoiceFocus(): Boolean {
        val am = getSystemService(AUDIO_SERVICE) as AudioManager
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setOnAudioFocusChangeListener { change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS ||
                    change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
                ) {
                    runOnUiThread { stopVoice() }
                }
            }
            .build()
        voiceFocusRequest = request
        return am.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun abandonVoiceFocus() {
        voiceFocusRequest?.let {
            (getSystemService(AUDIO_SERVICE) as AudioManager).abandonAudioFocusRequest(it)
        }
        voiceFocusRequest = null
    }
    private val voiceTick = object : Runnable {
        override fun run() {
            val p = player ?: return
            val idx = voicePlayingIndex
            if (idx < 0) return
            val dur = p.duration.coerceAtLeast(1)
            adapter.setVoiceState(idx, (p.currentPosition.toFloat() / dur).coerceIn(0f, 1f), true)
            ampHandler.postDelayed(this, 60)
        }
    }

    /**
     * Tap to play; tap while playing to PAUSE (progress stays put); tap again to resume. On
     * completion the waveform stays at 100% and the next tap replays. (Ported from back.)
     */
    private fun toggleVoice(msg: ChatMessage) {
        val file = msg.file ?: return
        val idx = messages.indexOf(msg)
        val current = player
        if (voicePlayingIndex == idx && current != null) {
            val progress = current.currentPosition.toFloat() / current.duration.coerceAtLeast(1)
            if (current.isPlaying) {
                current.pause()
                abandonVoiceFocus()
                ampHandler.removeCallbacks(voiceTick)
                adapter.setVoiceState(idx, progress, false)
            } else {
                if (!requestVoiceFocus()) return
                current.start()
                ampHandler.post(voiceTick)
                adapter.setVoiceState(idx, progress, true)
            }
            return
        }
        stopVoice()
        if (!requestVoiceFocus()) return
        voicePlayingIndex = idx
        player = MediaPlayer().apply {
            setDataSource(file.absolutePath)
            setOnCompletionListener {
                ampHandler.removeCallbacks(voiceTick)
                voicePlayingIndex = -1
                runCatching { it.release() }
                player = null
                abandonVoiceFocus()
                adapter.setVoiceState(idx, 1f, false)   // rest at 100%, replayable
            }
            prepare()
            start()
        }
        adapter.setVoiceState(idx, 0f, true)
        ampHandler.post(voiceTick)
    }

    private fun stopVoice() {
        ampHandler.removeCallbacks(voiceTick)
        val idx = voicePlayingIndex
        voicePlayingIndex = -1
        runCatching { player?.release() }
        player = null
        abandonVoiceFocus()
        if (idx >= 0) adapter.setVoiceState(-1, 0f, false)
    }

    private fun playVideoFile(file: File) {
        if (!file.exists() || file.length() == 0L) {
            toast(getString(R.string.chat_video_unavailable))
            return
        }
        // Shared fullscreen player: centered controls, no auto-close on completion (rewind+pause
        // instead, so 1-2s clips can still be scrubbed), ✕ to close, system-player fallback.
        ProfileCard.playVideoFile(this, file)
    }

    private fun showImageFullScreen(file: File) {
        // Full-screen black viewer that preserves the photo's aspect ratio (fit-center) and supports
        // pinch / double-tap zoom. The old version stretched portrait photos (MATCH_PARENT width +
        // WRAP_CONTENT height + adjustViewBounds), which is what looked like a wrong zoom ratio.
        val dialog = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val viewer = com.localconnect.speedtest.ui.ZoomableImageView(this).apply {
            setBackgroundColor(android.graphics.Color.BLACK)
            // Sample to the actual screen size (not a blind /2) + EXIF-correct the orientation.
            val target = maxOf(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
            setImageBitmap(com.localconnect.speedtest.util.Images.decodeSampled(file.absolutePath, target))
            onSingleTap = { dialog.dismiss() }
        }
        dialog.setContentView(
            viewer,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        dialog.show()
    }

    // ---------- ChatSession.Listener（后台线程回调） ----------

    override fun onState(msg: String) {
        runOnUiThread {
            // ChatSession also emits protocol/file diagnostics here. They stay out of the user
            // header; the header exposes only the compact connection state machine.
            if (inVideoCall || inAudioCall) return@runOnUiThread
            if (session?.isConnected() == true) return@runOnUiThread
            renderLinkState(
                if (hasConnectedOnce) ChatLinkUiState.RECOVERING else ChatLinkUiState.CONNECTING,
            )
        }
    }

    override fun onConnected() {
        session?.sendProfile(myProfile)
        runOnUiThread {
            hasConnectedOnce = true
            renderLinkState(ChatLinkUiState.SYNCING_PROFILE)
            addMessage(systemMessage(getString(R.string.chat_connected_pipeline)))
        }
    }

    override fun onProfile(profile: UserProfile) {
        runOnUiThread {
            // Reconnects re-send the shell (all localPath blank) while the FILE_CHUNK dedup path
            // won't re-deliver already-received media — merge previously resolved paths back in,
            // otherwise photos revert to blurry thumbnails after every reconnect.
            var merged = profile
            peerProfile?.allMedia()?.filter { it.localPath.isNotBlank() }?.forEach { m ->
                merged = merged.withMediaPath(m.mediaId, m.localPath)
            }
            peerProfile = merged
            renderPeerProfile()
            if (!inVideoCall && !inAudioCall) {
                renderLinkState(ChatLinkUiState.CONNECTED)
            }
        }
    }

    override fun onProfileMedia(mediaId: String, file: File) {
        // A full photo/video file finished streaming — patch the peer profile's media slot with
        // its local path so the card upgrades from the inline thumbnail to full-res / playable.
        runOnUiThread {
            peerProfile = peerProfile?.withMediaPath(mediaId, file.absolutePath) ?: return@runOnUiThread
            renderPeerProfile()
        }
    }

    private fun renderPeerProfile() {
        val profile = peerProfile ?: return
        val avatar = profile.avatarBitmap() ?: profile.orderedBlocks()
            .mapNotNull { it.media?.let(::peerMediaBitmap) }
            .firstOrNull()
        if (avatar != null) {
            binding.imagePeerAvatar.setImageBitmap(avatar)
            binding.imagePeerAvatar.visibility = View.VISIBLE
            binding.textPeerEmoji.visibility = View.GONE
        } else {
            binding.imagePeerAvatar.visibility = View.VISIBLE
            binding.imagePeerAvatar.setImageDrawable(null)
            binding.textPeerEmoji.visibility = View.GONE
        }
        binding.textPeerName.text =
            if (profile.age > 0) "${profile.name} · ${profile.age}" else profile.name
        binding.textPeerMeta.text = listOf(localizedGender(profile.gender), profile.interests)
            .filter { it.isNotBlank() }.joinToString(" · ")
        binding.textPeerBio.text = profile.cardSummary(this, maxPrompts = 1)
    }

    /** Full photo file if it arrived (sampled to display size), else the inline thumbnail. */
    private fun peerMediaBitmap(m: com.localconnect.speedtest.model.ProfileMedia): android.graphics.Bitmap? {
        if (m.kind == com.localconnect.speedtest.model.ProfileMedia.KIND_PHOTO && m.localPath.isNotBlank()) {
            val f = File(m.localPath)
            if (f.exists() && f.length() > 0) {
                ProfileCard.decodeSampledFile(f, 512)?.let { return it }
            }
        }
        return decodeProfileBitmap(m.thumbB64)
    }

    private fun showPeerProfileDetails() {
        val profile = peerProfile ?: run {
            toast(getString(R.string.chat_connected_wait_profile))
            return
        }
        MaterialAlertDialogBuilder(this)
            .setView(ProfileCard.build(this, profile, null))
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun decodeProfileBitmap(b64: String): android.graphics.Bitmap? = try {
        val bytes = android.util.Base64.decode(b64, android.util.Base64.NO_WRAP)
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    } catch (_: Exception) {
        null
    }

    override fun onText(text: String) {
        lifecycleScope.launch {
            when (moderator.analyzeText(text)) {
                ContentModerator.Verdict.BLOCK ->
                    addMessage(systemMessage(getString(R.string.chat_blocked_harassment)))

                ContentModerator.Verdict.SUSPICIOUS ->
                    addMessage(ChatMessage(
                        ChatMessage.DIR_IN, ChatProtocol.TYPE_TEXT,
                        "⚠️ $text", null, 0, now(),
                    ))

                ContentModerator.Verdict.OK ->
                    addMessage(ChatMessage(
                        ChatMessage.DIR_IN, ChatProtocol.TYPE_TEXT, text, null, 0, now(),
                    ))
            }
        }
    }

    override fun onVoice(file: File, durationMs: Int, waveform: FloatArray?) {
        lifecycleScope.launch {
            val verdict = withContext(Dispatchers.IO) { moderator.analyzeAudio(file) }
            if (verdict == ContentModerator.Verdict.BLOCK) {
                addMessage(systemMessage(getString(R.string.chat_blocked_audio)))
                return@launch
            }
            addMessage(ChatMessage(
                ChatMessage.DIR_IN, ChatProtocol.TYPE_VOICE,
                (if (verdict == ContentModerator.Verdict.SUSPICIOUS) "⚠️ " else "") +
                    getString(R.string.chat_voice_click_play, durationMs / 1000),
                file,
                durationMs,
                now(),
                waveform = waveform,
            ))
        }
    }

    override fun onVideo(file: File) {
        lifecycleScope.launch {
            val verdict = withContext(Dispatchers.IO) { analyzeVideoFrames(file) }
            val sizeMb = file.length() / 1024.0 / 1024.0
            if (verdict == ContentModerator.Verdict.BLOCK) {
                addMessage(systemMessage(getString(R.string.chat_blocked_video)))
                return@launch
            }
            addMessage(ChatMessage(
                ChatMessage.DIR_IN, ChatProtocol.TYPE_VIDEO,
                (if (verdict == ContentModerator.Verdict.SUSPICIOUS) "⚠️ " else "") +
                    getString(R.string.chat_video_click_play, "%.1f".format(Locale.US, sizeMb)),
                file,
                0,
                now(),
            ))
            if (verdict == ContentModerator.Verdict.SUSPICIOUS) {
                addMessage(systemMessage(getString(R.string.chat_video_frame_warning)))
            }
        }
    }

    override fun onImage(file: File) {
        // 收到的图片先过端侧审查再渲染：命中即打码，点击才显示原图。
        // 当前 KeywordModerator.analyzeImage 是肤色占比启发式；换成真实端侧
        // NSFW 模型（M4 步骤 2b）后这里的管线无需改动。
        lifecycleScope.launch {
            val verdict = withContext(Dispatchers.IO) { moderator.analyzeImage(file) }
            val blurred = verdict != ContentModerator.Verdict.OK
            addMessage(ChatMessage(
                ChatMessage.DIR_IN, ChatProtocol.TYPE_IMAGE, "", file, 0, now(), blurred = blurred,
            ))
            if (blurred) addMessage(systemMessage(getString(R.string.chat_image_blurred)))
        }
    }

    override fun onCallSignal(signal: String) {
        runOnUiThread {
            when (signal) {
                ChatProtocol.CALL_INVITE_AUDIO -> {
                    MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.chat_audio_invite_title)
                        .setMessage(R.string.chat_audio_invite_message)
                        .setPositiveButton(R.string.chat_answer) { _, _ -> acceptAudioCall() }
                        .setNegativeButton(R.string.chat_reject) { _, _ ->
                            session?.sendCallSignal(ChatProtocol.CALL_REJECT)
                            addMessage(systemMessage(getString(R.string.chat_audio_rejected)))
                        }
                        .show()
                }

                ChatProtocol.CALL_INVITE_VIDEO -> {
                    MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.chat_video_invite_title)
                        .setMessage(R.string.chat_video_invite_message)
                        .setPositiveButton(R.string.chat_answer) { _, _ -> acceptVideoCall() }
                        .setNegativeButton(R.string.chat_reject) { _, _ ->
                            session?.sendCallSignal(ChatProtocol.CALL_REJECT)
                            addMessage(systemMessage(getString(R.string.chat_video_rejected)))
                        }
                        .show()
                }

                ChatProtocol.CALL_ACCEPT_AUDIO -> {
                    val ip = peerIp
                    if (ip.isNullOrBlank()) {
                        toast(getString(R.string.chat_no_peer_call))
                    } else {
                        startAudioCall(ip)
                    }
                }

                ChatProtocol.CALL_ACCEPT_VIDEO -> {
                    val ip = peerIp
                    if (ip.isNullOrBlank()) {
                        toast(getString(R.string.chat_no_peer_video))
                    } else {
                        startVideoCall(ip)
                    }
                }

                ChatProtocol.CALL_REJECT -> {
                    addMessage(systemMessage(getString(R.string.chat_peer_rejected)))
                    binding.textChatStatus.text = getString(R.string.chat_connected)
                }

                ChatProtocol.CALL_BYE -> {
                    endAudioCall(sendBye = false)
                    endVideoCall(sendBye = false)
                }

                ChatProtocol.CALL_BYE_AUDIO -> {
                    endAudioCall(sendBye = false)
                }

                ChatProtocol.CALL_BYE_VIDEO -> {
                    endVideoCall(sendBye = false)
                }
            }
        }
    }

    override fun onPeerEndpoint(ip: String) {
        peerIp = ip
    }

    private suspend fun analyzeVideoFrames(file: File): ContentModerator.Verdict {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val durationMs = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?: 0L
            val pointsMs = if (durationMs > 0) {
                listOf(0L, durationMs / 2, (durationMs * 9) / 10)
            } else {
                listOf(0L)
            }
            var worst = ContentModerator.Verdict.OK
            for (ms in pointsMs) {
                val bmp = retriever.getFrameAtTime(ms * 1000, MediaMetadataRetriever.OPTION_CLOSEST)
                    ?: continue
                val baos = ByteArrayOutputStream()
                bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, baos)
                val verdict = moderator.analyzeImageSample(baos.toByteArray())
                if (verdict == ContentModerator.Verdict.BLOCK) return ContentModerator.Verdict.BLOCK
                if (verdict == ContentModerator.Verdict.SUSPICIOUS) worst = verdict
            }
            worst
        } catch (_: Exception) {
            ContentModerator.Verdict.OK
        } finally {
            runCatching { retriever.release() }
        }
    }

    override fun onClosed(reason: String) {
        runOnUiThread {
            endAudioCall(sendBye = false)
            endVideoCall(sendBye = false)
            renderLinkState(ChatLinkUiState.RECOVERING)
            addMessage(systemMessage(getString(R.string.chat_connection_recovering)))
        }
    }

    // ---------- 工具 ----------

    private fun addMessage(msg: ChatMessage) {
        messages.add(msg)
        adapter.notifyItemInserted(messages.size - 1)
        binding.listMessages.scrollToPosition(messages.size - 1)
    }

    private fun systemMessage(text: String) =
        ChatMessage(ChatMessage.DIR_SYSTEM, ChatProtocol.TYPE_TEXT, text, null, 0, now())

    private fun now(): String = SimpleDateFormat("HH:mm", Locale.US).format(Date())

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    companion object {
        const val EXTRA_MODE = "mode"
        const val EXTRA_HOST_IP = "hostIp"
        const val EXTRA_CHAT_PORT = "chatPort"
        const val EXTRA_AUDIO_PORT = "audioPort"
        const val EXTRA_VIDEO_PORT = "videoPort"

        /** MediaRecorder.getMaxAmplitude 的静音阈值：环境噪声一般 <数百，正常说话 >3000 */
        private const val SILENCE_AMPLITUDE = 1500

        /** Gallery videos aren't transcoded — cap the raw size so FILE_CHUNK stays reasonable. */
        private const val MAX_GALLERY_VIDEO_BYTES = 64L * 1024 * 1024
    }
}
