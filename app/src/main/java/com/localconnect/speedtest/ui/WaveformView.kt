package com.localconnect.speedtest.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import kotlin.math.max

/**
 * Static voice-message waveform: a row of rounded vertical bars, with the "already played" portion
 * tinted differently to double as a progress indicator. Bar heights are normalized amplitudes
 * captured while recording and transported with the voice file metadata.
 */
class WaveformView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0,
) : View(context, attrs, defStyle) {

    private var bars: FloatArray = FloatArray(0)

    /** 0f..1f play progress; bars left of it use [playedColor]. */
    var progress: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
            invalidate()
        }

    var barColor: Int = 0x66FFFFFF
        set(value) { field = value; invalidate() }
    var playedColor: Int = 0xFFFFFFFF.toInt()
        set(value) { field = value; invalidate() }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val density = resources.displayMetrics.density
    private val barWidth = 2.5f * density
    private val barGap = 2f * density

    fun setBars(values: FloatArray) {
        bars = values
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (bars.isEmpty() || width == 0) return
        val step = barWidth + barGap
        val count = ((width + barGap) / step).toInt().coerceAtLeast(1)
        val h = height.toFloat()
        val mid = h / 2f
        val radius = barWidth / 2f
        val playedBars = (count * progress).toInt()
        for (i in 0 until count) {
            val amp = bars[(i * bars.size / count).coerceIn(0, bars.size - 1)]
            val barH = max(barWidth, amp * (h * 0.9f))
            val left = i * step
            paint.color = if (i < playedBars) playedColor else barColor
            canvas.drawRoundRect(left, mid - barH / 2f, left + barWidth, mid + barH / 2f, radius, radius, paint)
        }
    }
}
