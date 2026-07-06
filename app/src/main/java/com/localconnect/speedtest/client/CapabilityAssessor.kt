package com.localconnect.speedtest.client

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

    fun assess(avgMbps: Double, floorMbps: Double, rttMs: Double?): List<Item> {
        val rtt = rttMs ?: Double.MAX_VALUE
        fun transferSec(mb: Double): Double =
            if (avgMbps > 0.01) mb * 8 / avgMbps else Double.MAX_VALUE

        val rttNote = if (rttMs == null) "（未测延迟，先跑一次延迟测试）" else "RTT ${fmt(rtt)}ms"

        return listOf(
            Item(
                "文字消息",
                floorMbps >= 0.05,
                "需要 ≥0.05 Mbps，几乎任何可连通的信号都满足"
            ),
            Item(
                "实时语音通话",
                floorMbps >= 0.15 && rtt < 300,
                "需要低谷 ≥0.15 Mbps 且 RTT<300ms，$rttNote"
            ),
            Item(
                "图片传输",
                transferSec(5.0) <= 10,
                "5MB 照片约需 ${fmtSec(transferSec(5.0))}"
            ),
            Item(
                "720p 实时视频通话",
                floorMbps >= 2.5 && rtt < 400,
                "需要低谷 ≥2.5 Mbps 且 RTT<400ms"
            ),
            Item(
                "1080p 实时视频通话",
                floorMbps >= 6.0 && rtt < 400,
                "需要低谷 ≥6 Mbps"
            ),
            Item(
                "短视频文件传输",
                transferSec(50.0) <= 30,
                "50MB 视频约需 ${fmtSec(transferSec(50.0))}"
            ),
            Item(
                "AI 多模态素材同步（预留）",
                transferSec(10.0) <= 15,
                "10MB 样本包约需 ${fmtSec(transferSec(10.0))}"
            ),
        )
    }

    fun fmtSec(s: Double): String = when {
        s == Double.MAX_VALUE -> "∞"
        s < 1 -> "<1 秒"
        s < 60 -> String.format(Locale.US, "%.1f 秒", s)
        else -> String.format(Locale.US, "%d 分 %d 秒", (s / 60).toInt(), (s % 60).toInt())
    }

    private fun fmt(v: Double) = String.format(Locale.US, "%.0f", v)
}
