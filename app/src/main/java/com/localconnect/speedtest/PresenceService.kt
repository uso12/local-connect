package com.localconnect.speedtest

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.localconnect.speedtest.ble.BlePresenceAdvertiser
import com.localconnect.speedtest.ble.HostRequestRouter
import com.localconnect.speedtest.model.ProfileStore
import com.localconnect.speedtest.model.UserProfile

/**
 * Foreground service owning the presence advertisement, so "discoverable" survives leaving the
 * radar screen, backgrounding the app, and locking the phone (the bitchat/Bridgefy model).
 *
 * Incoming host requests route: crossed-connect arbitration → foreground consent page → and, when
 * neither is available (app backgrounded), a tappable notification that opens the consent flow.
 */
class PresenceService : Service() {

    private var advertiser: BlePresenceAdvertiser? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            // Stopped from the notification → the persisted toggle must flip too, or the next
            // app launch would silently re-enable advertising.
            getSharedPreferences(MainActivity.PREFS, MODE_PRIVATE)
                .edit().putBoolean(MainActivity.PREF_DISCOVERABLE, false).apply()
            stopSelf()
            return START_NOT_STICKY
        }
        ServiceCompat.startForeground(
            this,
            NOTIF_ID_PRESENCE,
            buildPresenceNotification(),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            } else {
                0
            },
        )
        // Re-arming on every start keeps the advertised profile fresh after edits.
        armAdvertiser()
        // Some chipsets silently stop advertising (e.g. after serving a GATT read to a peer that
        // fetched our profile), which makes us invisible on the other phone's radar even though the
        // toggle is on. Periodically re-arm so the advertisement is never dead for long.
        reArmHandler.removeCallbacks(reArmTick)
        reArmHandler.postDelayed(reArmTick, RE_ARM_MS)
        return START_STICKY
    }

    private val reArmHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val reArmTick = object : Runnable {
        override fun run() {
            armAdvertiser()
            reArmHandler.postDelayed(this, RE_ARM_MS)
        }
    }

    override fun onDestroy() {
        reArmHandler.removeCallbacks(reArmTick)
        advertiser?.stop()
        advertiser = null
        super.onDestroy()
    }

    private fun armAdvertiser() {
        val profile = ProfileStore.load(this)
        val name = profile.name.ifBlank { Build.MODEL ?: getString(R.string.brand_name) }
        val displayName = "${profile.emoji.ifBlank { "😀" }} $name"
        val adv = advertiser
            ?: BlePresenceAdvertiser(this, { }, ::onHostRequested).also { advertiser = it }
        adv.start(displayName, profile.toPreviewJson())
    }

    private fun onHostRequested(deviceAddress: String, requesterJson: String?) {
        // 1. Our own connect flow arbitrates the crossed-tap case.
        if (HostRequestRouter.dispatch(deviceAddress, requesterJson)) return
        // 2. The radar is on screen → in-app consent page.
        if (HostRequestRouter.requestConsent(deviceAddress, requesterJson)) return
        // 3. Backgrounded / locked → notification that opens the consent flow.
        postRequestNotification(requesterJson)
    }

    private fun postRequestNotification(requesterJson: String?) {
        val requesterName = requesterJson
            ?.let { runCatching { UserProfile.fromJson(it).name }.getOrNull() }
            ?.takeIf { it.isNotBlank() }
            ?: getString(R.string.peer_request_unknown)
        val open = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(MainActivity.EXTRA_CONSENT_JSON, requesterJson)
        val notification = NotificationCompat.Builder(this, CHANNEL_REQUESTS)
            .setSmallIcon(R.drawable.ic_heart)
            .setContentTitle(getString(R.string.request_notif_title, requesterName))
            .setContentText(getString(R.string.request_notif_text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setAutoCancel(true)
            .setContentIntent(
                PendingIntent.getActivity(
                    this, 1, open,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .build()
        runCatching {
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
                .notify(NOTIF_ID_REQUEST, notification)
        }
    }

    private fun buildPresenceNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 2,
            Intent(this, PresenceService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_PRESENCE)
            .setSmallIcon(R.drawable.ic_radar)
            .setContentTitle(getString(R.string.presence_notif_title))
            .setContentText(getString(R.string.presence_notif_text))
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(0, getString(R.string.presence_notif_stop), stop)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun createChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_PRESENCE,
                getString(R.string.presence_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_REQUESTS,
                getString(R.string.request_channel_name),
                NotificationManager.IMPORTANCE_HIGH,
            ),
        )
    }

    companion object {
        private const val CHANNEL_PRESENCE = "presence"
        private const val CHANNEL_REQUESTS = "requests"
        private const val NOTIF_ID_PRESENCE = 41
        private const val NOTIF_ID_REQUEST = 42
        private const val RE_ARM_MS = 20_000L
        const val ACTION_STOP = "stop"

        fun start(context: Context) {
            ContextCompat.startForegroundService(
                context, Intent(context, PresenceService::class.java),
            )
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, PresenceService::class.java))
        }
    }
}
