package com.localconnect.speedtest.chat

import android.content.res.ColorStateList
import android.graphics.BitmapFactory
import android.graphics.Color
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.localconnect.speedtest.R

class MessageAdapter(
    private val messages: List<ChatMessage>,
    private val onClick: (ChatMessage) -> Unit,
) : RecyclerView.Adapter<MessageAdapter.Holder>() {

    class Holder(
        val root: LinearLayout,
        val bubble: TextView,
        val image: ImageView,
    ) : RecyclerView.ViewHolder(root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val root = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_message, parent, false) as LinearLayout
        return Holder(root, root.findViewById(R.id.textBubble), root.findViewById(R.id.imageBubble))
    }

    override fun getItemCount(): Int = messages.size

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val msg = messages[position]
        holder.root.gravity = when (msg.direction) {
            ChatMessage.DIR_OUT -> Gravity.END
            ChatMessage.DIR_IN -> Gravity.START
            else -> Gravity.CENTER_HORIZONTAL
        }
        bindImage(holder, msg)
        bindText(holder, msg)
        holder.itemView.setOnClickListener {
            if (msg.direction != ChatMessage.DIR_SYSTEM && msg.file != null) onClick(msg)
        }
    }

    private fun bindImage(holder: Holder, msg: ChatMessage) {
        if (msg.type != ChatProtocol.TYPE_IMAGE || msg.file == null) {
            holder.image.visibility = View.GONE
            return
        }
        holder.image.visibility = View.VISIBLE
        // 打码：解码成极小尺寸再放大，形成马赛克效果；正常图解码到缩略尺寸避免 OOM
        val sample = if (msg.blurred) 16 else 4
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = runCatching { BitmapFactory.decodeFile(msg.file.absolutePath, opts) }.getOrNull()
        holder.image.setImageBitmap(bmp)
        holder.image.setOnClickListener {
            if (msg.direction != ChatMessage.DIR_SYSTEM) onClick(msg)
        }
    }

    private fun bindText(holder: Holder, msg: ChatMessage) {
        val bubble = holder.bubble
        val showText = msg.type != ChatProtocol.TYPE_IMAGE || msg.text.isNotBlank()
        bubble.visibility = if (showText) View.VISIBLE else View.GONE
        if (!showText) return
        when (msg.direction) {
            ChatMessage.DIR_OUT -> {
                bubble.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#7C4DFF"))
                bubble.setTextColor(Color.WHITE)
                bubble.textSize = 15f
                bubble.text = mediaLabel(holder.itemView.context, msg)
            }

            ChatMessage.DIR_IN -> {
                bubble.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#3A3F4B"))
                bubble.setTextColor(Color.WHITE)
                bubble.textSize = 15f
                bubble.text = mediaLabel(holder.itemView.context, msg)
            }

            else -> {
                bubble.backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
                bubble.setTextColor(Color.parseColor("#94A3B8"))
                bubble.textSize = 12f
                bubble.text = msg.text
            }
        }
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
