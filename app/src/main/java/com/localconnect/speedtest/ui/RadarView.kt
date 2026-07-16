package com.localconnect.speedtest.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.localconnect.speedtest.R
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Proximity-first "radar" of nearby people: you sit at the center, everyone else is a photo bubble
 * placed on a decorative ring. **Bubble position is a stable hash of the device address, NOT real
 * RSSI/distance** — pre-match privacy means we never leak how close anyone actually is.
 */
class RadarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0,
) : FrameLayout(context, attrs, defStyle) {

    data class Peer(val address: String, val name: String, val avatar: Bitmap?)

    var onBubbleTap: ((Peer) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = 0x22FFFFFF
    }
    private val peers = mutableListOf<Peer>()
    private val bubbles = LinkedHashMap<String, View>()
    private var selfView: View? = null
    private var overflowView: View? = null
    private var overflowCount = 0
    private var selfBitmap: Bitmap? = null

    private val circleOutline = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setOval(0, 0, view.width, view.height)
        }
    }

    init {
        setWillNotDraw(false)
    }

    private fun dp(v: Float) = v * density

    fun setSelf(bmp: Bitmap?) {
        selfBitmap = bmp
        (selfView?.findViewById<ImageView>(R.id.radarBubbleImage))?.setImageBitmap(bmp)
    }

    fun submit(list: List<Peer>) {
        peers.clear()
        val ordered = list.sortedByDescending { it.avatar != null }
        val capacity = RadarCapacityPolicy.calculate(ordered.size, MAX_BUBBLES)
        peers.addAll(ordered.take(capacity.visiblePeers))
        overflowCount = capacity.hiddenPeers
        removeAllViews()
        bubbles.clear()
        selfView = null
        overflowView = null
        ensureSelf()
        peers.forEach { p ->
            val v = buildBubble(p, sizeDp = 56f)
            v.setOnClickListener { onBubbleTap?.invoke(p) }
            addView(v)
            bubbles[p.address] = v
        }
        if (overflowCount > 0) {
            overflowView = buildOverflow(overflowCount).also(::addView)
        }
        layoutBubbles()
    }

    private fun buildOverflow(count: Int): View = TextView(context).apply {
        text = context.getString(R.string.radar_more_badge, count)
        textSize = 15f
        setTextColor(ContextCompat.getColor(context, R.color.white_1))
        gravity = Gravity.CENTER
        setBackgroundResource(R.drawable.bg_circle_icon)
        contentDescription = resources.getQuantityString(R.plurals.radar_more_people, count, count)
        layoutParams = LayoutParams(dp(48f).toInt(), dp(48f).toInt(), Gravity.CENTER)
    }

    private fun ensureSelf() {
        if (selfView != null) return
        val v = buildBubble(Peer("", context.getString(R.string.radar_you), selfBitmap), sizeDp = 68f)
        selfView = v
        addView(v)
    }

    private fun buildBubble(peer: Peer, sizeDp: Float): View {
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER)
        }
        val face = FrameLayout(context)
        val img = ImageView(context).apply {
            id = R.id.radarBubbleImage
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundResource(if (peer.address.isEmpty()) R.drawable.bg_circle_accent else R.drawable.bg_circle_icon)
            outlineProvider = circleOutline
            clipToOutline = true
            peer.avatar?.let { setImageBitmap(it) }
        }
        face.addView(img, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        if (peer.avatar == null) {
            // No photo yet → show the first grapheme (emoji-safe) instead of an empty circle.
            face.addView(
                TextView(context).apply {
                    text = firstGrapheme(peer.name)
                    textSize = sizeDp * 0.34f
                    setTextColor(ContextCompat.getColor(context, R.color.white_1))
                    gravity = Gravity.CENTER
                },
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT),
            )
        }
        col.addView(face, LinearLayout.LayoutParams(dp(sizeDp).toInt(), dp(sizeDp).toInt()))
        col.addView(TextView(context).apply {
            text = peer.name
            setTextColor(ContextCompat.getColor(context, R.color.white_1))
            textSize = 12f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            maxWidth = dp(84f).toInt()
        }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(6f).toInt()
        })
        return col
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        layoutBubbles()
    }

    private fun layoutBubbles() {
        if (width == 0 || height == 0) return
        selfView?.let { it.translationX = 0f; it.translationY = 0f }
        val maxR = min(width, height) / 2f - dp(60f)
        // Evenly spaced angles by index (stable submit order) so bubbles + labels can't stack on
        // top of each other; the address hash only adds a small jitter and picks inner/outer ring.
        // (Pure hash angles collided as soon as two peers hashed close together.)
        val n = (peers.size + if (overflowCount > 0) 1 else 0).coerceAtLeast(1)
        peers.forEachIndexed { i, p ->
            val v = bubbles[p.address] ?: return@forEachIndexed
            positionSlot(v, i, n, abs(p.address.hashCode()), maxR)
        }
        overflowView?.let { positionSlot(it, peers.size, n, 37, maxR) }
    }

    private fun positionSlot(view: View, index: Int, slotCount: Int, hash: Int, maxR: Float) {
        val jitterMax = (Math.PI / 3.0) / slotCount
        val angle = 2.0 * Math.PI * index / slotCount + (hash % 100) / 100.0 * jitterMax + Math.PI / 7.0
        val r = maxR * if (hash % 2 == 0) 0.62f else 0.92f
        view.translationX = (cos(angle) * r).toFloat()
        view.translationY = (sin(angle) * r).toFloat()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val maxR = min(width, height) / 2f - dp(60f)
        for (i in 1..3) {
            canvas.drawCircle(cx, cy, maxR * i / 3f, ringPaint)
        }
    }

    /** First user-perceived character (whole code point, so emoji don't split into garbage). */
    private fun firstGrapheme(name: String): String {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return "?"
        val cp = trimmed.codePointAt(0)
        return String(Character.toChars(cp))
    }

    private companion object {
        const val MAX_BUBBLES = 8
    }
}
