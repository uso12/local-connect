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
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.localconnect.speedtest.ble.BlePresenceAdvertiser
import com.localconnect.speedtest.ble.AdvertiserRecoveryPolicy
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
    private val recoveryPolicy = AdvertiserRecoveryPolicy()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        serviceRunning = true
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
        if (hostingSuppressed) {
            // The direct-connect host advertiser is live. Both servers register SERVICE_UUID in
            // the shared GATT database and older stacks list the presence instance first, which
            // made credential reads miss on Mi 10-as-host; going quiet removes the collision and
            // frees the older chipset's advertising slot for the host payload.
            healthHandler.removeCallbacks(healthTick)
            advertiser?.stop()
            Log.i(TAG, "advertiser role=presence state=suppressed reason=hosting")
            return START_STICKY
        }
        // Re-arming on every start keeps the advertised profile fresh after edits.
        armAdvertiser()
        // The health probe preserves the chipset workaround without rebuilding a healthy
        // advertiser every 20 seconds. See [healthTick] for the two recovery signals.
        healthHandler.removeCallbacks(healthTick)
        healthHandler.postDelayed(healthTick, HEALTH_PROBE_MS)
        return START_STICKY
    }

    private val healthHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val healthTick = object : Runnable {
        override fun run() {
            if (hostingSuppressed) return
            advertiser?.let { adv ->
                val snapshot = adv.healthSnapshot()
                recoveryPolicy.recoveryReason(snapshot, SystemClock.elapsedRealtime())?.let { reason ->
                    Log.w(TAG, "advertiser role=presence state=recovering reason=${reason.name.lowercase()}")
                    recoveryPolicy.markRecoveryAttempt(snapshot)
                    armAdvertiser()
                }
            }
            healthHandler.postDelayed(this, HEALTH_PROBE_MS)
        }
    }

    override fun onDestroy() {
        serviceRunning = false
        healthHandler.removeCallbacks(healthTick)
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
        private const val HEALTH_PROBE_MS = 2_000L
        private const val TAG = "LocalConnect.BLE"
        const val ACTION_STOP = "stop"

        fun start(context: Context) {
            ContextCompat.startForegroundService(
                context, Intent(context, PresenceService::class.java),
            )
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, PresenceService::class.java))
        }

        @Volatile
        private var hostingSuppressed = false

        @Volatile
        private var serviceRunning = false

        /**
         * The direct-connect host advertiser and the presence advertiser both register
         * [com.localconnect.speedtest.ble.BleConstants.SERVICE_UUID]; while hosting, presence must
         * go quiet or the peer's credential reads can land on the wrong service instance. The flag
         * survives the service not running yet — it is honored on the next start.
         */
        fun setHostingSuppression(context: Context, suppressed: Boolean) {
            if (hostingSuppressed == suppressed) return
            hostingSuppressed = suppressed
            if (serviceRunning) {
                ContextCompat.startForegroundService(
                    context, Intent(context, PresenceService::class.java),
                )
            }
        }
    }
}
