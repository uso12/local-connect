package com.localconnect.speedtest.model

import android.content.Context
import com.localconnect.speedtest.R
import java.util.Locale

/** 一次吞吐测试的完整记录，用于列表展示与 CSV 导出（配合现实实验：距离/遮挡写进 note）。 */
data class TestRecord(
    val time: String,
    val direction: String,   // 下载 / 上传
    val durationS: Int,
    val avgMbps: Double,
    val p10Mbps: Double,     // 低谷速率（第10百分位），实时功能看这个
    val maxMbps: Double,
    val rttAvgMs: Double?,
    val rssiStartDbm: Int?,
    val rssiEndDbm: Int?,
    val linkSpeedMbps: Int?,
    val freqMhz: Int?,
    val note: String,
) {
    fun summaryLine(context: Context): String {
        val sb = StringBuilder()
        sb.append(context.getString(R.string.client_record_line, time, direction, durationS, fmt(avgMbps), fmt(p10Mbps)))
        rssiStartDbm?.let { sb.append(context.getString(R.string.client_record_rssi, it)) }
        if (note.isNotBlank()) sb.append("  ($note)")
        return sb.toString()
    }

    fun csvRow(): String = listOf(
        time,
        direction,
        durationS.toString(),
        fmt(avgMbps),
        fmt(p10Mbps),
        fmt(maxMbps),
        rttAvgMs?.let { fmt(it) } ?: "",
        rssiStartDbm?.toString() ?: "",
        rssiEndDbm?.toString() ?: "",
        linkSpeedMbps?.toString() ?: "",
        freqMhz?.toString() ?: "",
        note.replace(",", "，").replace("\n", " "),
    ).joinToString(",")

    private fun fmt(v: Double) = String.format(Locale.US, "%.2f", v)

    companion object {
        const val CSV_HEADER =
            "time,direction,duration_s,avg_mbps,p10_mbps,max_mbps,rtt_avg_ms," +
                "rssi_start_dbm,rssi_end_dbm,link_speed_mbps,freq_mhz,note"
    }
}
