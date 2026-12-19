package local.skylight.bridge

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.PowerManager
import java.io.IOException

class BridgeService : Service() {
    private var server: BridgeHttp? = null
    private var wakeLock: PowerManager.WakeLock? = null

    // The bridge is explicitly started and stopped by the user.
    @SuppressLint("WakelockTimeout")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (server != null) return START_NOT_STICKY
        if (intent?.action != ACTION_START) {
            error = "Unknown bridge service action."
            stopSelf(startId)
            return START_NOT_STICKY
        }
        error = null
        val config = BridgeConfig(this)
        val boards = XiaoBoards(this, config)
        if (Side.entries.none { boards.find(it) != null }) {
            error = "Connect and authorize a board before starting."
            stopSelf(startId)
            return START_NOT_STICKY
        }

        try {
            val notification = notification()
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            } else {
                startForeground(NOTIFICATION, notification)
            }
            server = BridgeHttp(BridgeConfig.PORT, config.token(), boards::send)
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SkylightBridge:server")
                .also { it.acquire() }
            running = true
        } catch (_: IOException) {
            error = "Port ${BridgeConfig.PORT} is unavailable."
            stopSelf(startId)
        } catch (_: RuntimeException) {
            error = "Android could not start the bridge. Reconnect the USB board and try again."
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Skylight connection", NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_bridge)
            .setContentTitle(getString(R.string.app_name))
            .setContentText("Available to Home Assistant")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        running = false
        server?.close()
        server = null
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?) = null

    companion object {
        internal const val ACTION_START = "local.skylight.bridge.START"
        private const val CHANNEL = "skylight_bridge"
        private const val NOTIFICATION = 8787
        @Volatile internal var running = false
            private set
        @Volatile internal var error: String? = null
    }
}
