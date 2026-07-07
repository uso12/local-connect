package com.localconnect.speedtest.chat

import android.Manifest
import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaPlayer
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
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.localconnect.speedtest.databinding.ActivityChatBinding
import com.localconnect.speedtest.model.ProfileStore
import com.localconnect.speedtest.model.UserProfile
import com.localconnect.speedtest.moderation.ContentModerator
import com.localconnect.speedtest.moderation.KeywordModerator
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ChatActivity : AppCompatActivity(), ChatSession.Listener {

    private lateinit var binding: ActivityChatBinding
    private lateinit var adapter: MessageAdapter
    private lateinit var myProfile: UserProfile
    private var session: ChatSession? = null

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
            if (!granted) toast("没有录音权限，无法发语音")
        }

    private val imagePicker =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri == null) return@registerForActivityResult
            if (session?.isConnected() != true) {
                toast("还没连上对方，暂时不能发图片")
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
                toast("图片处理失败")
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
                toast("读取视频失败: ${e.message}")
                return@registerForActivityResult
            }
            sendVideoFile(file)
        }

    private fun sendVideoFile(file: File) {
        val label = "📹 视频消息 (${"%.1f".format(Locale.US, file.length() / 1024.0 / 1024.0)} MB)"
        addMessage(ChatMessage(
            ChatMessage.DIR_OUT, ChatProtocol.TYPE_VIDEO, "$label · 发送中 0%", file, 0, now(),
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
                        messages[index] = messages[index].copy(text = "$label · 发送中 $pct%")
                        adapter.notifyItemChanged(index)
                    }
                }
            },
            onDone = { ok, error ->
                runOnUiThread {
                    messages[index] = messages[index].copy(
                        text = if (ok) label else "$label · ❌ 发送失败: ${error ?: "未知原因"}",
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
            toast("请先在首页填写「我的主页」再进入聊天")
            finish()
            return
        }

        adapter = MessageAdapter(messages, ::onMessageClick)
        binding.listMessages.layoutManager = LinearLayoutManager(this).apply { stackFromEnd = true }
        binding.listMessages.adapter = adapter

        binding.buttonSend.setOnClickListener { sendText() }
        binding.buttonVideo.setOnClickListener { captureVideo() }
        binding.buttonImage.setOnClickListener { pickImage() }
        setupVoiceButton()

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }

        val isHost = intent.getStringExtra(EXTRA_MODE) == "host"
        val hostIp = intent.getStringExtra(EXTRA_HOST_IP)
        session = ChatSession(isHost, hostIp, cacheDir, this).also { it.start() }
    }

    override fun onDestroy() {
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
        session?.sendText(text)
        addMessage(ChatMessage(ChatMessage.DIR_OUT, ChatProtocol.TYPE_TEXT, text, null, 0, now()))
    }

    private fun pickImage() {
        if (session?.isConnected() != true) {
            toast("还没连上对方——等顶部状态变成\"已连接\"再发图片")
            return
        }
        imagePicker.launch("image/*")
    }

    private fun captureVideo() {
        if (session?.isConnected() != true) {
            toast("还没连上对方——等顶部状态变成\"已连接\"再发视频")
            return
        }
        val intent = Intent(MediaStore.ACTION_VIDEO_CAPTURE).apply {
            putExtra(MediaStore.EXTRA_DURATION_LIMIT, 15)
            putExtra(MediaStore.EXTRA_VIDEO_QUALITY, 0)
        }
        try {
            videoCaptureLauncher.launch(intent)
        } catch (_: Exception) {
            toast("没有可用的相机应用")
        }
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
            binding.buttonVoice.text = "松开发送"
        } catch (e: Exception) {
            toast("录音启动失败: ${e.message}")
            recorder = null
        }
    }

    private fun stopRecording(send: Boolean) {
        val r = recorder ?: return
        recorder = null
        ampHandler.removeCallbacks(ampPoll)
        runCatching { recordMaxAmplitude = maxOf(recordMaxAmplitude, r.maxAmplitude) }
        binding.buttonVoice.text = "🎤 按住"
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
            if (send) toast("说话时间太短")
            return
        }
        // 静音检测：全程振幅都低于阈值 → 视为没有语音输入，不发送
        if (recordMaxAmplitude < SILENCE_AMPLITUDE) {
            file.delete()
            toast("没有检测到说话声，已取消发送")
            return
        }
        session?.sendVoice(file, duration)
        addMessage(ChatMessage(
            ChatMessage.DIR_OUT, ChatProtocol.TYPE_VOICE,
            "🎤 语音消息 ${duration / 1000}″", file, duration, now(),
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
            binding.textChatStatus.text = "✅ 已连接，等待对方资料…"
            addMessage(systemMessage("✅ 对方已进入，连接建立 · 消息经端侧审查管线（规则词表模式）"))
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
            binding.textPeerMeta.text = listOf(profile.gender, profile.interests)
                .filter { it.isNotBlank() }.joinToString(" · ")
            binding.textPeerBio.text = profile.bio.ifBlank { "这个人很神秘，什么都没写" }
            binding.textChatStatus.text = "已连接"
        }
    }

    override fun onText(text: String) {
        lifecycleScope.launch {
            when (moderator.analyzeText(text)) {
                ContentModerator.Verdict.BLOCK ->
                    addMessage(systemMessage("已拦截一条疑似骚扰消息"))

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
        runOnUiThread {
            addMessage(ChatMessage(
                ChatMessage.DIR_IN, ChatProtocol.TYPE_VOICE,
                "🎤 语音消息 ${durationMs / 1000}″ · 点击播放", file, durationMs, now(),
            ))
        }
    }

    override fun onVideo(file: File) {
        runOnUiThread {
            val sizeMb = file.length() / 1024.0 / 1024.0
            addMessage(ChatMessage(
                ChatMessage.DIR_IN, ChatProtocol.TYPE_VIDEO,
                "📹 视频消息 (${"%.1f".format(Locale.US, sizeMb)} MB) · 点击播放", file, 0, now(),
            ))
        }
    }

    override fun onImage(file: File) {
        // 收到的图片先过端侧审查再渲染：命中即打码，点击才显示原图。
        // 当前 KeywordModerator.analyzeImage 恒返回 OK（占位）；接入端侧 NSFW
        // 模型后（M4 步骤 2），涉黄/暴力图片会自动打码，无需改这里的管线。
        lifecycleScope.launch {
            val verdict = moderator.analyzeImage(file.readBytes())
            val blurred = verdict != ContentModerator.Verdict.OK
            addMessage(ChatMessage(
                ChatMessage.DIR_IN, ChatProtocol.TYPE_IMAGE, "", file, 0, now(), blurred = blurred,
            ))
            if (blurred) addMessage(systemMessage("已对一张疑似敏感图片打码，点击图片可查看原图"))
        }
    }

    override fun onClosed(reason: String) {
        runOnUiThread {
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
