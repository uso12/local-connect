package com.localconnect.speedtest.client

import android.content.Context
import com.localconnect.speedtest.R
import java.util.Locale

/**
 * 把实测指标映射到"这样的链路能支撑什么功能"。
 * 实时类功能看低谷速率(p10)和 RTT，传输类功能看平均速率。
 * 阈值为业界常用参考值，可根据实测数据再校准。
 */
object CapabilityAssessor {

    data class Item(
        val name: String,
        val ok: Boolean,
        val note: String,
    )

    fun assess(context: Context, avgMbps: Double, floorMbps: Double, rttMs: Double?): List<Item> {
        val rtt = rttMs ?: Double.MAX_VALUE
        fun transferSec(mb: Double): Double =
            if (avgMbps > 0.01) mb * 8 / avgMbps else Double.MAX_VALUE

        val rttNote = if (rttMs == null) {
            context.getString(R.string.cap_rtt_missing)
        } else {
            context.getString(R.string.cap_rtt_value, fmt(rtt))
        }

        return listOf(
            Item(
                context.getString(R.string.cap_text_messages),
                floorMbps >= 0.05,
                context.getString(R.string.cap_text_messages_note)
            ),
            Item(
                context.getString(R.string.cap_live_voice),
                floorMbps >= 0.15 && rtt < 300,
                context.getString(R.string.cap_live_voice_note, rttNote)
            ),
            Item(
                context.getString(R.string.cap_image_transfer),
                transferSec(5.0) <= 10,
                context.getString(R.string.cap_image_transfer_note, fmtSec(context, transferSec(5.0)))
            ),
            Item(
                context.getString(R.string.cap_video_720p),
                floorMbps >= 2.5 && rtt < 400,
                context.getString(R.string.cap_video_720p_note)
            ),
            Item(
                context.getString(R.string.cap_video_1080p),
                floorMbps >= 6.0 && rtt < 400,
                context.getString(R.string.cap_video_1080p_note)
            ),
            Item(
                context.getString(R.string.cap_short_video),
                transferSec(50.0) <= 30,
                context.getString(R.string.cap_short_video_note, fmtSec(context, transferSec(50.0)))
            ),
            Item(
                context.getString(R.string.cap_ai_sync),
                transferSec(10.0) <= 15,
                context.getString(R.string.cap_ai_sync_note, fmtSec(context, transferSec(10.0)))
            ),
        )
    }

    fun fmtSec(context: Context, s: Double): String = when {
        s == Double.MAX_VALUE -> "∞"
        s < 1 -> context.getString(R.string.cap_less_than_one_sec)
        s < 60 -> context.getString(R.string.cap_seconds, String.format(Locale.US, "%.1f", s))
        else -> context.getString(R.string.cap_minutes_seconds, (s / 60).toInt(), (s % 60).toInt())
    }

    private fun fmt(v: Double) = String.format(Locale.US, "%.0f", v)
}
