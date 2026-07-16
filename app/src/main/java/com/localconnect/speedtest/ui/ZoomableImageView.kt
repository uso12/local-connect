package com.localconnect.speedtest.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Matrix
import android.graphics.RectF
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import androidx.appcompat.widget.AppCompatImageView

/**
 * Full-screen photo viewer that keeps the original aspect ratio (fit-center at rest) and supports
 * pinch-to-zoom, double-tap zoom, and bounded panning. Replaces the old dialog that stretched
 * portrait photos because it used MATCH_PARENT×WRAP_CONTENT + adjustViewBounds.
 *
 * A single tap (no drag/zoom) invokes [onSingleTap] so the host can dismiss the viewer.
 */
class ZoomableImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0,
) : AppCompatImageView(context, attrs, defStyle) {

    var onSingleTap: (() -> Unit)? = null

    private val matrix_ = Matrix()
    private val baseMatrix = Matrix()   // fit-center at rest
    private val values = FloatArray(9)

    private var minScale = 1f
    private var maxScale = 4f

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val current = currentScale()
            var factor = detector.scaleFactor
            // clamp so we never zoom past [minScale, maxScale]
            if (current * factor < minScale) factor = minScale / current
            if (current * factor > maxScale) factor = maxScale / current
            matrix_.postScale(factor, factor, detector.focusX, detector.focusY)
            clampToBounds()
            imageMatrix = matrix_
            return true
        }
    })

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (currentScale() <= minScale * 1.01f) return false
            matrix_.postTranslate(-dx, -dy)
            clampToBounds()
            imageMatrix = matrix_
            return true
        }

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            return performClick()
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            val target = if (currentScale() > minScale * 1.5f) minScale else minScale * 2.5f
            val factor = target / currentScale()
            matrix_.postScale(factor, factor, e.x, e.y)
            clampToBounds()
            imageMatrix = matrix_
            return true
        }
    })

    init {
        scaleType = ScaleType.MATRIX
    }

    override fun setImageBitmap(bm: android.graphics.Bitmap?) {
        super.setImageBitmap(bm)
        post { resetToFit() }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        resetToFit()
    }

    private fun resetToFit() {
        val d = drawable ?: return
        if (width == 0 || height == 0) return
        val dw = d.intrinsicWidth.toFloat()
        val dh = d.intrinsicHeight.toFloat()
        if (dw <= 0 || dh <= 0) return
        val scale = min(width / dw, height / dh)
        val dxCenter = (width - dw * scale) / 2f
        val dyCenter = (height - dh * scale) / 2f
        baseMatrix.reset()
        baseMatrix.postScale(scale, scale)
        baseMatrix.postTranslate(dxCenter, dyCenter)
        matrix_.set(baseMatrix)
        minScale = 1f
        maxScale = 4f
        imageMatrix = matrix_
    }

    /** Scale relative to the fit-center base (base = 1.0). */
    private fun currentScale(): Float {
        matrix_.getValues(values)
        val sx = values[Matrix.MSCALE_X]
        baseMatrix.getValues(values)
        val baseSx = values[Matrix.MSCALE_X]
        return if (baseSx == 0f) 1f else sx / baseSx
    }

    private fun displayRect(): RectF {
        val d = drawable ?: return RectF()
        val r = RectF(0f, 0f, d.intrinsicWidth.toFloat(), d.intrinsicHeight.toFloat())
        matrix_.mapRect(r)
        return r
    }

    /** Keep the image within the viewport: center when smaller than the view, edge-lock when larger. */
    private fun clampToBounds() {
        val r = displayRect()
        var dx = 0f
        var dy = 0f
        if (r.width() <= width) {
            dx = (width - r.width()) / 2f - r.left
        } else {
            if (r.left > 0) dx = -r.left
            if (r.right < width) dx = width - r.right
        }
        if (r.height() <= height) {
            dy = (height - r.height()) / 2f - r.top
        } else {
            if (r.top > 0) dy = -r.top
            if (r.bottom < height) dy = height - r.bottom
        }
        matrix_.postTranslate(dx, dy)
    }

    // GestureDetector calls performClick only after confirming this was not a drag/double-tap;
    // lint cannot follow that callback edge and otherwise asks us to click on every ACTION_UP.
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        onSingleTap?.invoke()
        return true
    }

    private fun min(a: Float, b: Float) = if (a < b) a else b
}
