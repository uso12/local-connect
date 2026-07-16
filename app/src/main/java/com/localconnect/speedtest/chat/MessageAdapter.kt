package com.localconnect.speedtest.chat

import android.content.res.ColorStateList
import android.graphics.BitmapFactory
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.localconnect.speedtest.R
import com.localconnect.speedtest.ui.WaveformView

class MessageAdapter(
    private val messages: List<ChatMessage>,
    private val onClick: (ChatMessage) -> Unit,
) : RecyclerView.Adapter<MessageAdapter.Holder>() {

    class Holder(
        val root: LinearLayout,
        val bubble: TextView,
        val mediaBubble: View,
        val image: ImageView,
        val videoPlayBadge: ImageView,
        val voiceBubble: LinearLayout,
        val voicePlay: ImageView,
        val voiceWave: WaveformView,
        val voiceDuration: TextView,
    ) : RecyclerView.ViewHolder(root)

    // Active voice message (playing OR paused) + its progress, so the waveform doubles as a
    // scrubber and a paused message keeps its position on screen.
    private var playingPosition: Int = -1
    private var playingProgress: Float = 0f
    private var voiceIsPlaying: Boolean = false

    // Video thumbnails: extracted once off the main thread, cached for the session (chats are
    // ephemeral, so the map stays small; key includes file length to refresh after transfer).
    // Plain HashMap is safe: reads and writes both happen on the main thread (writes are posted).
    private val videoThumbs = HashMap<String, android.graphics.Bitmap?>()
    private val thumbExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    /**
     * Called by the host as playback ticks / pauses / resumes / completes. A paused or finished
     * message keeps showing its progress (pass position = -1 to fully clear the active slot).
     */
    fun setVoiceState(position: Int, progress: Float, playing: Boolean) {
        val old = playingPosition
        playingPosition = position
        playingProgress = progress
        voiceIsPlaying = playing && position >= 0
        if (old >= 0 && old != playingPosition) notifyItemChanged(old)
        if (position in messages.indices) notifyItemChanged(position)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val root = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_message, parent, false) as LinearLayout
        return Holder(
            root,
            root.findViewById(R.id.textBubble),
            root.findViewById(R.id.mediaBubble),
            root.findViewById(R.id.imageBubble),
            root.findViewById(R.id.videoPlayBadge),
            root.findViewById(R.id.voiceBubble),
            root.findViewById(R.id.voicePlay),
            root.findViewById(R.id.voiceWave),
            root.findViewById(R.id.voiceDuration),
        )
    }

    override fun getItemCount(): Int = messages.size

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val msg = messages[position]
        holder.root.gravity = when (msg.direction) {
            ChatMessage.DIR_OUT -> Gravity.END
            ChatMessage.DIR_IN -> Gravity.START
            else -> Gravity.CENTER_HORIZONTAL
        }
        bindMedia(holder, msg)
        bindVoice(holder, msg, position)
        bindText(holder, msg)
        holder.itemView.setOnClickListener {
            if (msg.direction != ChatMessage.DIR_SYSTEM && msg.file != null) onClick(msg)
        }
    }

    private fun bindMedia(holder: Holder, msg: ChatMessage) {
        val isImage = msg.type == ChatProtocol.TYPE_IMAGE && msg.file != null
        val isVideo = msg.type == ChatProtocol.TYPE_VIDEO && msg.file != null
        if (!isImage && !isVideo) {
            holder.mediaBubble.visibility = View.GONE
            return
        }
        holder.mediaBubble.visibility = View.VISIBLE
        holder.videoPlayBadge.visibility = if (isVideo) View.VISIBLE else View.GONE
        if (isImage) {
            // 打码 → 极小采样再放大成马赛克；正常图按屏幕尺寸动态采样 + EXIF 转正
            val ctx = holder.itemView.context
            val target = if (msg.blurred) 64 else {
                (ctx.resources.displayMetrics.widthPixels * 0.7f).toInt().coerceIn(480, 1080)
            }
            holder.image.setImageBitmap(
                com.localconnect.speedtest.util.Images.decodeSampled(msg.file!!.absolutePath, target)
            )
        } else {
            bindVideoThumb(holder, msg)
        }
        val open = View.OnClickListener { if (msg.direction != ChatMessage.DIR_SYSTEM) onClick(msg) }
        holder.image.setOnClickListener(open)
        holder.videoPlayBadge.setOnClickListener(open)
    }

    private fun bindVideoThumb(holder: Holder, msg: ChatMessage) {
        val file = msg.file ?: return
        // Cache key includes length: a still-transferring file re-extracts once it's complete.
        val key = "${file.absolutePath}:${file.length()}"
        if (videoThumbs.containsKey(key)) {
            val bmp = videoThumbs[key]
            if (bmp != null) holder.image.setImageBitmap(bmp)
            else holder.image.setImageResource(R.drawable.bg_bubble)   // extraction failed → dark placeholder
            return
        }
        holder.image.setImageResource(R.drawable.bg_bubble)
        thumbExecutor.execute {
            val bmp = runCatching {
                val mmr = android.media.MediaMetadataRetriever()
                try {
                    mmr.setDataSource(file.absolutePath)
                    mmr.getFrameAtTime(0)?.let { full ->
                        val scale = 480f / maxOf(full.width, full.height).coerceAtLeast(1)
                        if (scale < 1f) android.graphics.Bitmap.createScaledBitmap(
                            full, (full.width * scale).toInt(), (full.height * scale).toInt(), true,
                        ).also { if (it !== full) full.recycle() } else full
                    }
                } finally {
                    runCatching { mmr.release() }
                }
            }.getOrNull()
            mainHandler.post {
                videoThumbs[key] = bmp
                val idx = messages.indexOf(msg)
                if (idx >= 0) notifyItemChanged(idx)
            }
        }
    }

    private fun bindVoice(holder: Holder, msg: ChatMessage, position: Int) {
        if (msg.type != ChatProtocol.TYPE_VOICE || msg.file == null) {
            holder.voiceBubble.visibility = View.GONE
            return
        }
        val ctx = holder.itemView.context
        holder.voiceBubble.visibility = View.VISIBLE
        val outgoing = msg.direction == ChatMessage.DIR_OUT
        holder.voiceBubble.backgroundTintList = ColorStateList.valueOf(
            color(ctx, if (outgoing) R.color.violet_2 else R.color.bubble_incoming)
        )
        val fg = color(ctx, if (outgoing) R.color.bubble_outgoing_text else R.color.bubble_incoming_text)
        val dim = color(ctx, if (outgoing) R.color.violet_1 else R.color.grey_3)
        holder.voiceWave.setBars(WaveformView.barsFor(msg.file.absolutePath.hashCode()))
        holder.voiceWave.barColor = dim
        holder.voiceWave.playedColor = fg
        val isActive = position == playingPosition
        holder.voiceWave.progress = if (isActive) playingProgress else 0f
        holder.voicePlay.setImageResource(
            if (isActive && voiceIsPlaying) R.drawable.ic_pause else R.drawable.ic_play
        )
        holder.voicePlay.imageTintList = ColorStateList.valueOf(fg)
        holder.voiceDuration.setTextColor(fg)
        holder.voiceDuration.text = formatDuration(msg.durationMs)
        val play = View.OnClickListener { onClick(msg) }
        holder.voiceBubble.setOnClickListener(play)
        holder.voicePlay.setOnClickListener(play)
    }

    private fun bindText(holder: Holder, msg: ChatMessage) {
        val bubble = holder.bubble
        // Image / voice / video bubbles carry their own visuals — no companion text bubble
        // (except an image caption when present).
        val isMedia = msg.file != null && (
            msg.type == ChatProtocol.TYPE_IMAGE ||
                msg.type == ChatProtocol.TYPE_VOICE ||
                msg.type == ChatProtocol.TYPE_VIDEO
            )
        val showText = !isMedia || (msg.type == ChatProtocol.TYPE_IMAGE && msg.text.isNotBlank())
        bubble.visibility = if (showText) View.VISIBLE else View.GONE
        if (!showText) return
        val ctx = holder.itemView.context
        when (msg.direction) {
            ChatMessage.DIR_OUT -> {
                bubble.backgroundTintList = ColorStateList.valueOf(color(ctx, R.color.violet_2))
                bubble.setTextColor(color(ctx, R.color.bubble_outgoing_text))
                bubble.textSize = 15.5f
                bubble.text = mediaLabel(ctx, msg)
            }

            ChatMessage.DIR_IN -> {
                bubble.backgroundTintList = ColorStateList.valueOf(color(ctx, R.color.bubble_incoming))
                bubble.setTextColor(color(ctx, R.color.bubble_incoming_text))
                bubble.textSize = 15.5f
                bubble.text = mediaLabel(ctx, msg)
            }

            else -> {
                bubble.backgroundTintList = ColorStateList.valueOf(color(ctx, R.color.black_2))
                bubble.setTextColor(color(ctx, R.color.grey_1))
                bubble.textSize = 12f
                bubble.text = msg.text
            }
        }
    }

    private fun color(ctx: android.content.Context, res: Int): Int =
        androidx.core.content.ContextCompat.getColor(ctx, res)

    private fun formatDuration(ms: Int): String {
        val totalSec = (ms / 1000).coerceAtLeast(0)
        return "%d:%02d".format(totalSec / 60, totalSec % 60)
    }

    private fun mediaLabel(context: android.content.Context, msg: ChatMessage): String {
        val body = if (msg.type == ChatProtocol.TYPE_IMAGE && msg.blurred) {
            context.getString(R.string.chat_blurred_image_label)
        } else {
            msg.text
        }
        return if (msg.direction == ChatMessage.DIR_SYSTEM) body else "$body\n${msg.time}"
    }
}
