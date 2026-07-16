package com.localconnect.speedtest.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import com.localconnect.speedtest.R
import java.util.Locale
import kotlin.math.max

/**
 * 轻量实时折线图：滚动显示吞吐率采样（Mbps），无第三方依赖。
 * 每次测试前先调用 [reset] 设定本次采样总数，使曲线在测试结束时恰好铺满全宽。
 */
class SpeedChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val samples = mutableListOf<Float>()
    private var maxSamples = 60

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#0F172A") }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#334155")
        strokeWidth = 1f
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2DD4BF")
        strokeWidth = 4f
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#332DD4BF")
        style = Paint.Style.FILL
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#94A3B8")
        textSize = 26f
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2DD4BF")
        textSize = 40f
        isFakeBoldText = true
    }
    private val linePath = Path()
    private val fillPath = Path()

    fun reset(expectedSamples: Int) {
        maxSamples = max(10, expectedSamples)
        samples.clear()
        invalidate()
    }

    fun addSample(mbps: Float) {
        samples.add(max(0f, mbps))
        if (samples.size > maxSamples) maxSamples = samples.size
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawRoundRect(0f, 0f, w, h, 24f, 24f, bgPaint)

        val padLeft = 20f
        val padRight = 20f
        val padTop = 60f
        val padBottom = 40f
        val chartW = w - padLeft - padRight
        val chartH = h - padTop - padBottom

        val yMax = niceCeil(samples.maxOrNull() ?: 1f)

        // 横向网格 + 刻度
        for (i in 0..4) {
            val y = padTop + chartH * i / 4
            canvas.drawLine(padLeft, y, w - padRight, y, gridPaint)
            val label = fmt(yMax * (4 - i) / 4)
            canvas.drawText(label, padLeft + 4f, y - 6f, textPaint)
        }

        if (samples.size >= 2) {
            val stepX = chartW / (maxSamples - 1).coerceAtLeast(1)
            linePath.reset()
            fillPath.reset()
            samples.forEachIndexed { i, v ->
                val x = padLeft + stepX * i
                val y = padTop + chartH * (1f - (v / yMax).coerceIn(0f, 1f))
                if (i == 0) {
                    linePath.moveTo(x, y)
                    fillPath.moveTo(x, padTop + chartH)
                    fillPath.lineTo(x, y)
                } else {
                    linePath.lineTo(x, y)
                    fillPath.lineTo(x, y)
                }
            }
            val lastX = padLeft + stepX * (samples.size - 1)
            fillPath.lineTo(lastX, padTop + chartH)
            fillPath.close()
            canvas.drawPath(fillPath, fillPaint)
            canvas.drawPath(linePath, linePaint)
        }

        val current = samples.lastOrNull()
        val text = if (current == null) context.getString(R.string.chart_waiting) else "${fmt(current)} Mbps"
        canvas.drawText(text, padLeft + 4f, 42f, valuePaint)
    }

    private fun fmt(v: Float): String =
        if (v >= 10f) String.format(Locale.US, "%.0f", v)
        else String.format(Locale.US, "%.1f", v)

    /** 把 y 轴上限归整到 1/2/5 × 10^n */
    private fun niceCeil(v: Float): Float {
        if (v <= 1f) return 1f
        var scale = 1f
        while (v > scale * 10f) scale *= 10f
        return when {
            v <= scale -> scale
            v <= scale * 2f -> scale * 2f
            v <= scale * 5f -> scale * 5f
            else -> scale * 10f
        }
    }
}
