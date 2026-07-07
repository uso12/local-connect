package com.localconnect.speedtest.chat

import android.Manifest
import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Intent
import android.content.pm.PackageManager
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
import androidx.lifecycle.lifecycleScope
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
    private var audioCall: RealtimeAudioCall? = null
    private var videoCall: RealtimeVideoCall? = null
    private var inAudioCall = false
    private var inVideoCall = false
    private var isHostMode = false

    private val messages = mutableListOf<ChatMessage>()
    private val moderator: ContentModerator = KeywordModerator

    private var recorder: MediaRecorder? = null
    private var recordFile: File? = null
    private var recordStartMs = 0L
    private var recordMaxAmplitude = 0
    private var player: MediaPlayer? = null

    private val ampHandler = Handler(Looper.getMainLooper())
    private val ampPoll = object : Runnable {
        override fun run() {
            val r = recorder ?: return
            runCatching { recordMaxAmplitude = maxOf(recordMaxAmplitude, r.maxAmplitude) }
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
            val file = File(cacheDir, "image-out-${System.currentTimeMillis()}.jpg")
            val ok = runCatching {
                val bmp = contentResolver.openInputStream(uri)!!.use {
                    android.graphics.BitmapFactory.decodeStream(it)
                } ?: return@runCatching false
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
            session?.sendImage(file)
            addMessage(ChatMessage(
                ChatMessage.DIR_OUT, ChatProtocol.TYPE_IMAGE, "", file, 0, now(),
            ))
        }

    private val videoCaptureLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val uri = result.data?.data ?: return@registerForActivityResult
            val file = File(cacheDir, "video-out-${System.currentTimeMillis()}.mp4")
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
                }
            },
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityChatBinding.inflate(layoutInflater)
        setContentView(binding.root)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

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
        binding.buttonVideo.setOnClickListener { captureVideo() }
        binding.buttonImage.setOnClickListener { pickImage() }
        binding.buttonAudioCall.setOnClickListener { toggleAudioCall() }
        binding.buttonVideoCall.setOnClickListener { toggleVideoCall() }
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
        peerIp = hostIp
        session = ChatSession(this, isHost, hostIp, cacheDir, this).also { it.start() }
    }

    override fun onDestroy() {
        endAudioCall(sendBye = true)
        endVideoCall(sendBye = true)
        session?.stop()
        runCatching { recorder?.release() }
        runCatching { player?.release() }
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
        val call = RealtimeAudioCall(this, ip) { msg ->
            runOnUiThread {
                binding.textChatStatus.text = msg
                binding.buttonAudioCall.text =
                    getString(if (inAudioCall) R.string.chat_end_audio else R.string.chat_audio_call)
            }
        }
        val ok = call.start()
        if (ok) {
            audioCall = call
            inAudioCall = true
            binding.buttonAudioCall.text = getString(R.string.chat_end_audio)
            binding.buttonVideoCall.isEnabled = false
            addMessage(systemMessage(getString(R.string.chat_audio_started)))
        }
        return ok
    }

    private fun endAudioCall(sendBye: Boolean) {
        val wasRunning = audioCall?.isRunning() == true || inAudioCall
        if (sendBye && wasRunning) session?.sendCallSignal(ChatProtocol.CALL_BYE)
        audioCall?.stop()
        audioCall = null
        inAudioCall = false
        binding.buttonAudioCall.text = getString(R.string.chat_audio_call)
        binding.buttonVideoCall.isEnabled = true
        if (wasRunning) addMessage(systemMessage(getString(R.string.chat_audio_ended)))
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
            localView = binding.imageLocalVideo,
            remoteView = binding.imageRemoteVideo,
            panel = binding.videoCallPanel,
            onState = { msg ->
                runOnUiThread {
                    binding.textChatStatus.text = msg
                    binding.buttonVideoCall.text =
                        getString(if (inVideoCall) R.string.chat_end_video else R.string.chat_video_call)
                }
            },
        )
        val ok = call.start()
        if (ok) {
            videoCall = call
            inVideoCall = true
            binding.buttonVideoCall.text = getString(R.string.chat_end_video)
            binding.buttonAudioCall.isEnabled = false
            addMessage(systemMessage(getString(R.string.chat_video_started)))
        }
        return ok
    }

    private fun endVideoCall(sendBye: Boolean) {
        val wasRunning = videoCall?.isRunning() == true || inVideoCall
        if (sendBye && wasRunning) session?.sendCallSignal(ChatProtocol.CALL_BYE)
        videoCall?.stop()
        videoCall = null
        inVideoCall = false
        binding.buttonVideoCall.text = getString(R.string.chat_video_call)
        binding.buttonAudioCall.isEnabled = true
        if (wasRunning) addMessage(systemMessage(getString(R.string.chat_video_ended)))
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
        val file = File(cacheDir, "voice-out-${System.currentTimeMillis()}.m4a")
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
            runCatching { r.maxAmplitude } // 首次调用会复位计数
            ampHandler.postDelayed(ampPoll, 200)
            binding.buttonVoice.text = getString(R.string.chat_release_to_send)
        } catch (e: Exception) {
            toast(getString(R.string.chat_record_failed, e.message ?: e.javaClass.simpleName))
            recorder = null
        }
    }

    private fun stopRecording(send: Boolean) {
        val r = recorder ?: return
        recorder = null
        ampHandler.removeCallbacks(ampPoll)
        runCatching { recordMaxAmplitude = maxOf(recordMaxAmplitude, r.maxAmplitude) }
        binding.buttonVoice.text = getString(R.string.chat_hold_to_talk)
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
        session?.sendVoice(file, duration)
        addMessage(ChatMessage(
            ChatMessage.DIR_OUT, ChatProtocol.TYPE_VOICE,
            getString(R.string.chat_voice_message, duration / 1000), file, duration, now(),
        ))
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

            ChatProtocol.TYPE_VOICE -> {
                runCatching { player?.release() }
                player = MediaPlayer().apply {
                    setDataSource(file.absolutePath)
                    prepare()
                    start()
                }
            }

            ChatProtocol.TYPE_VIDEO -> {
                val dialog = Dialog(this)
                val video = VideoView(this)
                dialog.setContentView(
                    video,
                    ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        (resources.displayMetrics.heightPixels * 0.6).toInt(),
                    ),
                )
                video.setVideoPath(file.absolutePath)
                video.setOnCompletionListener { dialog.dismiss() }
                dialog.setOnDismissListener { video.stopPlayback() }
                dialog.show()
                video.start()
            }
        }
    }

    private fun showImageFullScreen(file: File) {
        val dialog = Dialog(this)
        val image = ImageView(this).apply {
            adjustViewBounds = true
            // 全屏查看时按需采样，避免大图 OOM
            val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = 2 }
            setImageBitmap(
                runCatching {
                    android.graphics.BitmapFactory.decodeFile(file.absolutePath, opts)
                }.getOrNull()
            )
            setOnClickListener { dialog.dismiss() }
        }
        dialog.setContentView(
            image,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        dialog.show()
    }

    // ---------- ChatSession.Listener（后台线程回调） ----------

    override fun onState(msg: String) {
        runOnUiThread { binding.textChatStatus.text = msg }
    }

    override fun onConnected() {
        session?.sendProfile(myProfile)
        runOnUiThread {
            binding.textChatStatus.text = getString(R.string.chat_connected_wait_profile)
            addMessage(systemMessage(getString(R.string.chat_connected_pipeline)))
        }
    }

    override fun onProfile(profile: UserProfile) {
        runOnUiThread {
            val avatar = profile.avatarBitmap()
            if (avatar != null) {
                binding.imagePeerAvatar.setImageBitmap(avatar)
                binding.imagePeerAvatar.visibility = View.VISIBLE
                binding.textPeerEmoji.visibility = View.GONE
            } else {
                binding.imagePeerAvatar.visibility = View.GONE
                binding.textPeerEmoji.visibility = View.VISIBLE
            }
            binding.textPeerEmoji.text = profile.emoji
            binding.textPeerName.text =
                if (profile.age > 0) "${profile.name} · ${profile.age}" else profile.name
            binding.textPeerMeta.text = listOf(localizedGender(profile.gender), profile.interests)
                .filter { it.isNotBlank() }.joinToString(" · ")
            binding.textPeerBio.text = profile.cardSummary(this, maxPrompts = 1)
            binding.textChatStatus.text = getString(R.string.chat_connected)
        }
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

    override fun onVoice(file: File, durationMs: Int) {
        lifecycleScope.launch {
            val verdict = withContext(Dispatchers.IO) { moderator.analyzeAudio(file.readBytes()) }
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
        // 当前 KeywordModerator.analyzeImage 恒返回 OK（占位）；接入端侧 NSFW
        // 模型后（M4 步骤 2），涉黄/暴力图片会自动打码，无需改这里的管线。
        lifecycleScope.launch {
            val verdict = withContext(Dispatchers.IO) { moderator.analyzeImage(file.readBytes()) }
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
                val verdict = moderator.analyzeImage(baos.toByteArray())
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
            binding.textChatStatus.text = reason
            addMessage(systemMessage(reason))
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

        /** MediaRecorder.getMaxAmplitude 的静音阈值：环境噪声一般 <数百，正常说话 >3000 */
        private const val SILENCE_AMPLITUDE = 1500
    }
}
