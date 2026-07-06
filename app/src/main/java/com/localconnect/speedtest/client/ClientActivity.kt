package com.localconnect.speedtest.client

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.localconnect.speedtest.databinding.ActivityClientBinding
import com.localconnect.speedtest.model.TestRecord
import com.localconnect.speedtest.util.NetUtils
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

class ClientActivity : AppCompatActivity() {

    private lateinit var binding: ActivityClientBinding
    private lateinit var monitor: WifiSignalMonitor

    private val records = mutableListOf<TestRecord>()
    private var lastPing: SpeedTestClient.PingStats? = null

    @Volatile
    private var currentSignal: WifiSignalMonitor.Signal? = null
    private var testing = false

    private val signalHandler = Handler(Looper.getMainLooper())
    private val signalPoll = object : Runnable {
        override fun run() {
            currentSignal = monitor.read()
            renderSignal(currentSignal)
            signalHandler.postDelayed(this, 1000)
        }
    }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityClientBinding.inflate(layoutInflater)
        setContentView(binding.root)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        monitor = WifiSignalMonitor(this)
        requestPermissionsIfNeeded()

        binding.buttonDiscover.setOnClickListener { discover() }
        binding.buttonPing.setOnClickListener { launchTest { doPing(it) } }
        binding.buttonDownload.setOnClickListener { launchTest { doThroughput(it, isDownload = true) } }
        binding.buttonUpload.setOnClickListener { launchTest { doThroughput(it, isDownload = false) } }
        binding.buttonFull.setOnClickListener {
            launchTest { ip ->
                doPing(ip)
                doThroughput(ip, isDownload = true)
                doThroughput(ip, isDownload = false)
            }
        }
        binding.buttonExport.setOnClickListener { exportCsv() }

        // 预填网关地址：连接主机热点时网关通常就是主机
        NetUtils.gatewayIp(this)?.let { binding.editIp.setText(it) }
    }

    override fun onResume() {
        super.onResume()
        signalHandler.post(signalPoll)
    }

    override fun onPause() {
        super.onPause()
        signalHandler.removeCallbacks(signalPoll)
    }

    // ---------- 权限 ----------

    private fun requestPermissionsIfNeeded() {
        val wanted = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            wanted.add(Manifest.permission.NEARBY_WIFI_DEVICES)
        }
        val missing = wanted.filter {
            checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) permissionLauncher.launch(missing.toTypedArray())
    }

    // ---------- 信号显示 ----------

    private fun renderSignal(sig: WifiSignalMonitor.Signal?) {
        if (sig == null) {
            binding.textRssi.text = "--"
            binding.textRssi.setTextColor(Color.parseColor("#94A3B8"))
            binding.textLevel.text = "未连接"
            binding.textLink.text = "--"
            binding.textFreq.text = "--"
            return
        }
        binding.textRssi.text = "${sig.rssiDbm} dBm"
        binding.textRssi.setTextColor(rssiColor(sig.rssiDbm))
        val filled = if (sig.maxLevel <= 0) 0
        else ((sig.level.toDouble() / sig.maxLevel) * 4).roundToInt().coerceIn(0, 4) + 1
        binding.textLevel.text = "▰".repeat(filled) + "▱".repeat(5 - filled)
        binding.textLink.text = "${sig.linkSpeedMbps} Mbps"
        binding.textFreq.text = when {
            sig.freqMhz in 2400..2500 -> "2.4 GHz"
            sig.freqMhz in 4900..5925 -> "5 GHz"
            sig.freqMhz > 5925 -> "6 GHz"
            else -> "${sig.freqMhz} MHz"
        }
    }

    private fun rssiColor(rssi: Int): Int = Color.parseColor(
        when {
            rssi >= -55 -> "#22C55E" // 极好
            rssi >= -67 -> "#84CC16" // 良好
            rssi >= -75 -> "#EAB308" // 一般
            rssi >= -82 -> "#F97316" // 较差
            else -> "#EF4444"        // 很差
        }
    )

    // ---------- 主机发现 ----------

    private fun discover() {
        if (testing) return
        binding.textConnStatus.text = "正在搜索主机…"
        binding.buttonDiscover.isEnabled = false
        lifecycleScope.launch {
            val ip = NetUtils.discoverHost(this@ClientActivity)
            binding.buttonDiscover.isEnabled = true
            if (ip != null) {
                binding.editIp.setText(ip)
                binding.textConnStatus.text = "已发现主机: $ip"
            } else {
                val gw = NetUtils.gatewayIp(this@ClientActivity)
                if (gw != null) {
                    binding.editIp.setText(gw)
                    binding.textConnStatus.text = "未收到主机响应，已填入网关地址 $gw（可直接测试）"
                } else {
                    binding.textConnStatus.text = "未发现主机——请确认本机已连接主机的热点"
                }
            }
        }
    }

    // ---------- 测试 ----------

    private fun launchTest(block: suspend (String) -> Unit) {
        if (testing) return
        val ip = binding.editIp.text.toString().trim()
        if (ip.isEmpty()) {
            Toast.makeText(this, "请先填写或自动发现主机 IP", Toast.LENGTH_SHORT).show()
            return
        }
        setTesting(true)
        lifecycleScope.launch {
            try {
                block(ip)
            } catch (e: Exception) {
                binding.textConnStatus.text = "测试失败: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                setTesting(false)
            }
        }
    }

    private fun setTesting(t: Boolean) {
        testing = t
        listOf(
            binding.buttonPing, binding.buttonDownload,
            binding.buttonUpload, binding.buttonFull, binding.buttonDiscover,
        ).forEach { it.isEnabled = !t }
    }

    private suspend fun doPing(ip: String) {
        binding.textConnStatus.text = "延迟测试中…"
        val stats = SpeedTestClient(ip).ping()
        lastPing = stats
        binding.textPingResult.text =
            "延迟: 平均 ${fmt1(stats.avgMs)} ms（最小 ${fmt1(stats.minMs)} / " +
                "最大 ${fmt1(stats.maxMs)} / 抖动 ${fmt1(stats.jitterMs)}）"
        binding.textConnStatus.text = "延迟测试完成"
    }

    private suspend fun doThroughput(ip: String, isDownload: Boolean) {
        val duration = selectedDuration()
        val direction = if (isDownload) "下载" else "上传"
        val ticks = mutableListOf<Double>()
        val rssiStart = currentSignal?.rssiDbm

        binding.chart.reset(duration * 5)
        binding.textConnStatus.text = "${direction}测试中… (${duration}s)"
        binding.textStats.text = ""

        val onTick = { mbps: Double, _: Long, elapsed: Double ->
            ticks.add(mbps)
            runOnUiThread {
                binding.chart.addSample(mbps.toFloat())
                binding.textStats.text =
                    "$direction  ${fmt1(elapsed)} / $duration s   当前 ${fmt1(mbps)} Mbps"
            }
        }

        val client = SpeedTestClient(ip)
        val avg = if (isDownload) client.download(duration, onTick)
        else client.upload(duration, onTick)

        val p10 = percentile(ticks, 10.0)
        val maxV = ticks.maxOrNull() ?: avg
        val sig = currentSignal
        val record = TestRecord(
            time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date()),
            direction = direction,
            durationS = duration,
            avgMbps = avg,
            p10Mbps = p10,
            maxMbps = maxV,
            rttAvgMs = lastPing?.avgMs,
            rssiStartDbm = rssiStart,
            rssiEndDbm = sig?.rssiDbm,
            linkSpeedMbps = sig?.linkSpeedMbps,
            freqMhz = sig?.freqMhz,
            note = binding.editNote.text.toString().trim(),
        )
        records.add(0, record)
        renderRecords()

        binding.textStats.text =
            "${direction}完成: 平均 ${fmt1(avg)}  低谷 ${fmt1(p10)}  峰值 ${fmt1(maxV)} Mbps"
        binding.textConnStatus.text = "${direction}测试完成"
        if (isDownload) renderAssessment(avg, p10)
    }

    private fun selectedDuration(): Int = when (binding.radioGroupDuration.checkedRadioButtonId) {
        binding.radio5.id -> 5
        binding.radio20.id -> 20
        else -> 10
    }

    // ---------- 结果展示 ----------

    private fun renderAssessment(avg: Double, p10: Double) {
        val items = CapabilityAssessor.assess(avg, p10, lastPing?.avgMs)
        binding.textAssessment.text = items.joinToString("\n") {
            (if (it.ok) "✅ " else "❌ ") + it.name + "\n      " + it.note
        }
    }

    private fun renderRecords() {
        binding.textRecords.text =
            if (records.isEmpty()) "暂无记录"
            else records.joinToString("\n") { it.summaryLine() }
        binding.buttonExport.isEnabled = records.isNotEmpty()
    }

    private fun exportCsv() {
        if (records.isEmpty()) return
        val csv = TestRecord.CSV_HEADER + "\n" +
            records.reversed().joinToString("\n") { it.csvRow() }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "LocalConnect 测速记录")
            putExtra(Intent.EXTRA_TEXT, csv)
        }
        startActivity(Intent.createChooser(intent, "导出 CSV"))
    }

    // ---------- 工具 ----------

    private fun percentile(values: List<Double>, p: Double): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.sorted()
        val idx = ((p / 100.0) * (sorted.size - 1)).roundToInt().coerceIn(0, sorted.size - 1)
        return sorted[idx]
    }

    private fun fmt1(v: Double) = String.format(Locale.US, "%.1f", v)
}
