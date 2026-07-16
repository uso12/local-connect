package com.localconnect.speedtest.diagnostics

import android.content.Context
import com.localconnect.speedtest.model.TestRecord
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** Small bounded history shared by the legacy test runner and the unified diagnostics surface. */
object DiagnosticsRecordStore {
    private const val PREFS = "diagnostics_records"
    private const val KEY_RECORDS = "records"
    private const val MAX_RECORDS = 20

    fun load(context: Context): List<TestRecord> = runCatching {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_RECORDS, null) ?: return emptyList()
        val array = JSONArray(raw)
        buildList {
            for (index in 0 until minOf(array.length(), MAX_RECORDS)) {
                add(fromJson(array.getJSONObject(index)))
            }
        }
    }.getOrDefault(emptyList())

    fun replace(context: Context, records: List<TestRecord>) {
        val array = JSONArray()
        records.take(MAX_RECORDS).forEach { array.put(toJson(it)) }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_RECORDS, array.toString())
            .apply()
    }

    /** Export deliberately omits free-form notes and never includes network/profile identifiers. */
    fun sanitizedCsv(records: List<TestRecord>): String = buildString {
        appendLine("time,direction,duration_s,avg_mbps,p10_mbps,max_mbps,rtt_avg_ms,rssi_start_dbm,rssi_end_dbm,link_speed_mbps,freq_mhz")
        records.reversed().forEach { record ->
            appendLine(listOf(
                cleanCell(record.time),
                cleanCell(record.direction),
                record.durationS.toString(),
                fmt(record.avgMbps),
                fmt(record.p10Mbps),
                fmt(record.maxMbps),
                record.rttAvgMs?.let(::fmt).orEmpty(),
                record.rssiStartDbm?.toString().orEmpty(),
                record.rssiEndDbm?.toString().orEmpty(),
                record.linkSpeedMbps?.toString().orEmpty(),
                record.freqMhz?.toString().orEmpty(),
            ).joinToString(","))
        }
    }.trimEnd()

    private fun toJson(record: TestRecord) = JSONObject().apply {
        put("time", record.time)
        put("direction", record.direction)
        put("durationS", record.durationS)
        put("avgMbps", record.avgMbps)
        put("p10Mbps", record.p10Mbps)
        put("maxMbps", record.maxMbps)
        putNullable("rttAvgMs", record.rttAvgMs)
        putNullable("rssiStartDbm", record.rssiStartDbm)
        putNullable("rssiEndDbm", record.rssiEndDbm)
        putNullable("linkSpeedMbps", record.linkSpeedMbps)
        putNullable("freqMhz", record.freqMhz)
    }

    private fun fromJson(value: JSONObject) = TestRecord(
        time = value.getString("time"),
        direction = value.getString("direction"),
        durationS = value.getInt("durationS"),
        avgMbps = value.getDouble("avgMbps"),
        p10Mbps = value.getDouble("p10Mbps"),
        maxMbps = value.getDouble("maxMbps"),
        rttAvgMs = value.optNumber("rttAvgMs")?.toDouble(),
        rssiStartDbm = value.optNumber("rssiStartDbm")?.toInt(),
        rssiEndDbm = value.optNumber("rssiEndDbm")?.toInt(),
        linkSpeedMbps = value.optNumber("linkSpeedMbps")?.toInt(),
        freqMhz = value.optNumber("freqMhz")?.toInt(),
        // Notes can contain user-entered names/locations; unified diagnostics never persists them.
        note = "",
    )

    private fun JSONObject.putNullable(key: String, value: Any?) {
        put(key, value ?: JSONObject.NULL)
    }

    private fun JSONObject.optNumber(key: String): Number? = opt(key) as? Number

    private fun cleanCell(value: String): String = value.replace(',', ' ').replace('\n', ' ')

    private fun fmt(value: Double): String = String.format(Locale.US, "%.2f", value)
}
