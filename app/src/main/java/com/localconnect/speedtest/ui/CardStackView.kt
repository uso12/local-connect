package com.localconnect.speedtest.ui

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import kotlin.math.abs

/**
 * A lightweight Tinder-style card stack. The front card drags with rotation; releasing past a
 * threshold flings it off (right = like, left = skip) and reveals the next; otherwise it springs
 * back. Two ghost cards sit behind for depth. Caller supplies the card layout + a binder.
 *
 * Not a RecyclerView — the discover set is tiny (a handful of nearby people) and re-inflating a few
 * views on each advance is cheaper than the machinery.
 */
class CardStackView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {

    var cardLayoutRes: Int = 0
    var binder: (View, Any) -> Unit = { _, _ -> }
    var onLike: (Any) -> Unit = {}
    var onSkip: (Any) -> Unit = {}
    var onEmpty: () -> Unit = {}

    private val items = mutableListOf<Any>()
    private var index = 0

    private var downX = 0f
    private var downY = 0f
    private var dragging = false

    /** Replace the set (e.g. a fresh scan). Keeps it simple: resets to the first card. */
    fun submit(newItems: List<Any>) {
        items.clear()
        items.addAll(newItems)
        index = 0
        relayout()
    }

    private fun relayout() {
        removeAllViews()
        if (index >= items.size) {
            onEmpty()
            return
        }
        // Add back-to-front so the front card is drawn on top and receives touches.
        val depth = minOf(3, items.size - index)
        for (d in depth - 1 downTo 0) {
            val card = LayoutInflater.from(context).inflate(cardLayoutRes, this, false)
            addView(card, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            binder(card, items[index + d])
            if (d == 0) {
                card.translationY = 0f
                card.scaleX = 1f
                card.scaleY = 1f
                attachDrag(card, items[index])
            } else {
                val off = dp(10f) * d
                card.translationY = off
                val s = 1f - 0.05f * d
                card.scaleX = s
                card.scaleY = s
                card.isEnabled = false
            }
        }
    }

    private fun attachDrag(card: View, item: Any) {
        card.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; dragging = false; true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (!dragging && abs(dx) < touchSlop && abs(dy) < touchSlop) return@setOnTouchListener true
                    dragging = true
                    v.translationX = dx
                    v.translationY = dy * 0.35f
                    v.rotation = (dx / 26f).coerceIn(-14f, 14f)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val dx = e.rawX - downX
                    if (!dragging && abs(dx) < touchSlop) {
                        // treated as a tap = like/connect
                        v.performClick()
                        onLike(item)
                        true
                    } else {
                        val threshold = width * 0.32f
                        when {
                            dx > threshold -> flingOff(v, item, toRight = true)
                            dx < -threshold -> flingOff(v, item, toRight = false)
                            else -> springBack(v)
                        }
                        true
                    }
                }
                else -> false
            }
        }
    }

    private fun flingOff(v: View, item: Any, toRight: Boolean) {
        val target = (if (toRight) 1 else -1) * width.toFloat() * 1.4f
        v.animate()
            .translationX(target)
            .rotation(if (toRight) 22f else -22f)
            .alpha(0f)
            .setDuration(260)
            .withEndAction {
                index++
                relayout()
                if (toRight) onLike(item) else onSkip(item)
            }
            .start()
    }

    private fun springBack(v: View) {
        v.animate()
            .translationX(0f).translationY(0f).rotation(0f)
            .setInterpolator(OvershootInterpolator(1.4f))
            .setDuration(280)
            .start()
    }

    private val touchSlop = (8 * resources.displayMetrics.density)
    private fun dp(v: Float) = v * resources.displayMetrics.density
}
