package com.localconnect.speedtest.host

import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import com.localconnect.speedtest.databinding.ActivityHostBinding
import com.localconnect.speedtest.util.NetUtils
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class HostActivity : AppCompatActivity() {

    private lateinit var binding: ActivityHostBinding
    private var server: SpeedTestServer? = null
    private val log = StringBuilder()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityHostBinding.inflate(layoutInflater)
        setContentView(binding.root)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        refreshIps()
        binding.buttonRefresh.setOnClickListener { refreshIps() }

        server = SpeedTestServer(
            deviceName = Build.MODEL ?: "Android主机",
            onLog = ::appendLog,
            onSpeed = { mbps ->
                runOnUiThread {
                    binding.textLiveSpeed.text =
                        if (mbps <= 0.0) "空闲" else String.format(Locale.US, "%.1f Mbps", mbps)
                }
            },
        )
        server?.start()
    }

    private fun refreshIps() {
        val ips = NetUtils.localIps()
        binding.textIps.text =
            if (ips.isEmpty()) "未检测到网络接口"
            else ips.joinToString("\n") { "· ${it.first}: ${it.second}" }
        val hotspot = NetUtils.likelyHotspotIp(ips)
        binding.textHotspotIp.text = hotspot?.let { "主机地址（客户端连接这个）: $it" }
            ?: "尚未检测到热点地址——请先在系统设置开启个人热点，再点\"刷新 IP\""
    }

    private fun appendLog(msg: String) {
        runOnUiThread {
            val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
            log.append("[").append(ts).append("] ").append(msg).append('\n')
            binding.textLog.text = log
            binding.scrollLog.post { binding.scrollLog.fullScroll(View.FOCUS_DOWN) }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        server?.stop()
    }
}
