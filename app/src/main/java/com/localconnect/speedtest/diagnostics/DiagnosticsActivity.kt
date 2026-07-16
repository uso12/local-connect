package com.localconnect.speedtest.diagnostics

import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import com.localconnect.speedtest.BuildConfig
import com.localconnect.speedtest.R
import com.localconnect.speedtest.client.ClientActivity
import com.localconnect.speedtest.client.WifiSignalMonitor
import com.localconnect.speedtest.databinding.ActivityDiagnosticsBinding
import com.localconnect.speedtest.host.HostActivity
import com.localconnect.speedtest.i18n.LocalizedActivity
import com.localconnect.speedtest.nearby.NearbyTransport

/** Privacy-safe overview and single entry point for all transport diagnostics. */
class DiagnosticsActivity : LocalizedActivity() {
    private lateinit var binding: ActivityDiagnosticsBinding
    private lateinit var signalMonitor: WifiSignalMonitor
    private val handler = Handler(Looper.getMainLooper())
    private val signalPoll = object : Runnable {
        override fun run() {
            renderLiveLink()
            handler.postDelayed(this, SIGNAL_POLL_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDiagnosticsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        signalMonitor = WifiSignalMonitor(this)

        binding.buttonBack.setOnClickListener { finish() }
        binding.transportToggle.check(R.id.buttonDiagnosticsWifi)
        binding.transportToggle.addOnButtonCheckedListener { _, _, checked ->
            if (checked) renderLiveLink()
        }
        binding.buttonHostTool.setOnClickListener { openHostTool() }
        binding.buttonClientTool.setOnClickListener { openClientTool() }
        binding.buttonExportDiagnostics.setOnClickListener { exportDiagnostics() }

        val advancedVisibility = if (BuildConfig.DEBUG) View.VISIBLE else View.GONE
        binding.textAdvancedTitle.visibility = advancedVisibility
        binding.textAdvancedHint.visibility = advancedVisibility
        binding.advancedActions.visibility = advancedVisibility
        renderDeviceAndCapabilities()
    }

    override fun onResume() {
        super.onResume()
        renderRecords()
        handler.post(signalPoll)
    }

    override fun onPause() {
        handler.removeCallbacks(signalPoll)
        super.onPause()
    }

    private fun selectedTransport(): String =
        if (binding.buttonDiagnosticsNearby.isChecked) TRANSPORT_NEARBY else TRANSPORT_WIFI_DIRECT

    private fun renderLiveLink() {
        binding.textLiveTransport.text = if (selectedTransport() == TRANSPORT_NEARBY) {
            getString(
                if (NearbyTransport.isConnected()) R.string.diagnostics_nearby_connected
                else R.string.diagnostics_nearby_idle,
            )
        } else {
            signalMonitor.read()?.let { signal ->
                getString(
                    R.string.diagnostics_wifi_signal,
                    signal.rssiDbm,
                    signal.linkSpeedMbps,
                    signal.freqMhz,
                )
            } ?: getString(R.string.diagnostics_wifi_idle)
        }
    }

    private fun renderDeviceAndCapabilities() {
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter
        val wifiDirect = packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT)
        val nearbyAvailable = runCatching {
            packageManager.getApplicationInfo("com.google.android.gms", 0)
        }.isSuccess
        binding.textCapabilities.text = getString(
            R.string.diagnostics_capabilities_value,
            supported(wifiDirect),
            supported(adapter != null),
            supported(adapter?.isMultipleAdvertisementSupported == true),
            supported(nearbyAvailable),
        )
        binding.textBuildInfo.text = getString(
            R.string.diagnostics_build_value,
            BuildConfig.VERSION_NAME,
            BuildConfig.VERSION_CODE,
            BuildConfig.GIT_SHA,
            Build.MANUFACTURER,
            Build.MODEL,
            Build.VERSION.RELEASE,
            Build.VERSION.SDK_INT,
            Build.DISPLAY,
        )
    }

    private fun supported(value: Boolean): String =
        getString(if (value) R.string.diagnostics_supported else R.string.diagnostics_unavailable)

    private fun renderRecords() {
        val records = DiagnosticsRecordStore.load(this)
        binding.textDiagnosticsRecords.text = if (records.isEmpty()) {
            getString(R.string.client_no_records)
        } else {
            records.joinToString("\n") { it.summaryLine(this) }
        }
        binding.buttonExportDiagnostics.isEnabled = records.isNotEmpty()
    }

    private fun openHostTool() {
        startActivity(Intent(this, HostActivity::class.java).apply {
            putExtra(HostActivity.EXTRA_DIAGNOSTICS_TRANSPORT, selectedTransport())
        })
    }

    private fun openClientTool() {
        startActivity(Intent(this, ClientActivity::class.java).apply {
            putExtra(ClientActivity.EXTRA_DIAGNOSTICS_TRANSPORT, selectedTransport())
        })
    }

    private fun exportDiagnostics() {
        val records = DiagnosticsRecordStore.load(this)
        if (records.isEmpty()) return
        val export = buildString {
            appendLine("LocalConnect diagnostics")
            appendLine("version=${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("git_sha=${BuildConfig.GIT_SHA}")
            appendLine("device=${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("android=${Build.VERSION.RELEASE} sdk=${Build.VERSION.SDK_INT}")
            appendLine()
            append(DiagnosticsRecordStore.sanitizedCsv(records))
        }
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, getString(R.string.diagnostics_export_subject))
            putExtra(Intent.EXTRA_TEXT, export)
        }, getString(R.string.diagnostics_export)))
    }

    companion object {
        const val TRANSPORT_WIFI_DIRECT = "wifi_direct"
        const val TRANSPORT_NEARBY = "google_nearby"
        private const val SIGNAL_POLL_MS = 1_000L
    }
}
