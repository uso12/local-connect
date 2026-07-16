package com.localconnect.speedtest

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.material.button.MaterialButton
import com.localconnect.speedtest.i18n.LocalizedActivity

/**
 * First-launch permission walkthrough (modeled on how bitchat/Bridgefy onboard): explain WHY each
 * permission is needed, grant them in one tap, surface the Bluetooth switch state — and never let
 * the user land on a radar that silently can't work.
 */
class OnboardingActivity : LocalizedActivity() {

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh() }

    private val btEnableLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { refresh() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_onboarding)

        findViewById<MaterialButton>(R.id.buttonGrant).setOnClickListener {
            val missing = missingPermissions()
            if (missing.isEmpty()) refresh() else permissionLauncher.launch(missing.toTypedArray())
        }
        val enableBt = {
            runCatching { btEnableLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }
        }
        findViewById<MaterialButton>(R.id.buttonEnableBt).setOnClickListener { enableBt() }
        findViewById<android.view.View>(R.id.rowBluetooth).setOnClickListener { enableBt() }
        findViewById<MaterialButton>(R.id.buttonBattery).setOnClickListener {
            // Optional but decisive on MIUI-like ROMs: without the exemption the presence
            // foreground service gets killed shortly after the screen locks.
            runCatching {
                @Suppress("BatteryLife")
                startActivity(
                    Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                        .setData(android.net.Uri.parse("package:$packageName")),
                )
            }
        }
        findViewById<MaterialButton>(R.id.buttonEnter).setOnClickListener {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(PREF_DONE, true).apply()
            startActivity(Intent(this, MainActivity::class.java))
            finish()
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        val nearbyOk = nearbyPermissions().all { granted(it) }
        val locationOk = granted(Manifest.permission.ACCESS_FINE_LOCATION)
        val btOn = bluetoothEnabled()
        setStatus(findViewById(R.id.statusNearby), nearbyOk, R.string.onboard_status_missing)
        setStatus(findViewById(R.id.statusLocation), locationOk, R.string.onboard_status_missing)
        findViewById<MaterialButton>(R.id.buttonEnableBt).text =
            getString(if (btOn) R.string.onboard_status_ok else R.string.onboard_bt_enable)
        val batteryExempt = (getSystemService(Context.POWER_SERVICE) as android.os.PowerManager)
            .isIgnoringBatteryOptimizations(packageName)
        findViewById<MaterialButton>(R.id.buttonBattery).text =
            getString(if (batteryExempt) R.string.onboard_status_ok else R.string.onboard_battery_grant)
        // Permissions are the hard gate; Bluetooth/battery can still be flipped later.
        findViewById<MaterialButton>(R.id.buttonEnter).isEnabled = nearbyOk && locationOk
    }

    private fun setStatus(view: TextView, ok: Boolean, missingRes: Int) {
        view.text = getString(if (ok) R.string.onboard_status_ok else missingRes)
        view.setTextColor(getColor(if (ok) R.color.status_success else R.color.status_warning))
    }

    private fun granted(permission: String): Boolean =
        checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun bluetoothEnabled(): Boolean =
        (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter?.isEnabled == true

    private fun nearbyPermissions(): List<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_ADVERTISE,
                Manifest.permission.BLUETOOTH_CONNECT,
            )
        } else {
            emptyList()
        }

    private fun missingPermissions(): List<String> {
        val wanted = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION)
        wanted.addAll(nearbyPermissions())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            wanted.add(Manifest.permission.NEARBY_WIFI_DEVICES)
            wanted.add(Manifest.permission.POST_NOTIFICATIONS)   // consent requests while backgrounded
        }
        return wanted.filter { !granted(it) }
    }

    companion object {
        const val PREFS = "onboarding"
        const val PREF_DONE = "done"
    }
}
