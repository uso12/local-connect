package com.localconnect.speedtest.host

import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import com.localconnect.speedtest.databinding.ActivityHostBinding
import com.localconnect.speedtest.nearby.NearbyTransport
import com.localconnect.speedtest.transport.TransportMode
import com.localconnect.speedtest.util.NetUtils
import com.localconnect.speedtest.wifidirect.WifiDirectTransport
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class HostActivity : AppCompatActivity() {

    private lateinit var binding: ActivityHostBinding
    private var server: SpeedTestServer? = null
    private var wifiDirect: WifiDirectTransport? = null
    private val log = StringBuilder()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityHostBinding.inflate(layoutInflater)
        setContentView(binding.root)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        refreshIps()
        binding.buttonRefresh.text = "Start / refresh selected transport"
        binding.buttonRefresh.setOnClickListener {
            refreshIps()
            restartTransport()
        }
        binding.radioGroupTransport.setOnCheckedChangeListener { _, _ -> restartTransport() }

        restartTransport()
    }

    private fun restartTransport() {
        stopTransport()
        renderSpeed(0.0)
        when (selectedMode()) {
            TransportMode.WIFI_DIRECT -> startWifiDirectHost()
            TransportMode.GOOGLE_NEARBY -> startNearbyHost()
        }
    }

    private fun startWifiDirectHost() {
        appendLog("Starting Wi-Fi Direct host transport.")
        binding.textHotspotIp.text = "Wi-Fi Direct host: creating P2P group."
        startTcpServer()
        wifiDirect = WifiDirectTransport(
            context = this,
            onLog = ::appendLog,
            onGroupOwnerIp = { ip ->
                runOnUiThread {
                    binding.textHotspotIp.text = "Wi-Fi Direct group owner address: $ip"
                }
            },
        ).also { it.startHost() }
    }

    private fun startNearbyHost() {
        appendLog("Starting Google Nearby host transport.")
        binding.textHotspotIp.text = "Google Nearby P2P_STAR advertising. No IP address is used."
        NearbyTransport.startHost(
            context = this,
            name = Build.MODEL ?: "Android Host",
            log = ::appendLog,
            speed = ::renderSpeed,
        )
    }

    private fun startTcpServer() {
        server = SpeedTestServer(
            deviceName = Build.MODEL ?: "Android Host",
            onLog = ::appendLog,
            onSpeed = ::renderSpeed,
        )
        server?.start()
    }

    private fun stopTransport() {
        server?.stop()
        server = null
        wifiDirect?.stop()
        wifiDirect = null
        NearbyTransport.stop()
    }

    private fun selectedMode(): TransportMode =
        if (binding.radioGoogleNearby.isChecked) TransportMode.GOOGLE_NEARBY else TransportMode.WIFI_DIRECT

    private fun refreshIps() {
        val ips = NetUtils.localIps()
        binding.textIps.text =
            if (ips.isEmpty()) "No IPv4 network interface detected."
            else ips.joinToString("\n") { "- ${it.first}: ${it.second}" }
        val hotspot = NetUtils.likelyHotspotIp(ips)
        if (selectedMode() == TransportMode.WIFI_DIRECT) {
            binding.textHotspotIp.text = hotspot?.let { "Current likely host address: $it" }
                ?: "No host address yet. Start Wi-Fi Direct to create a P2P group."
        }
    }

    private fun appendLog(msg: String) {
        runOnUiThread {
            val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
            log.append("[").append(ts).append("] ").append(msg).append('\n')
            binding.textLog.text = log
            binding.scrollLog.post { binding.scrollLog.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private fun renderSpeed(mbps: Double) {
        runOnUiThread {
            binding.textLiveSpeed.text =
                if (mbps <= 0.0) "Idle" else String.format(Locale.US, "%.1f Mbps", mbps)
        }
    }

    override fun onDestroy() {
        stopTransport()
        super.onDestroy()
    }
}
