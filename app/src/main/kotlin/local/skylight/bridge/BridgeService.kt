package local.skylight.bridge

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import java.io.IOException
import java.security.GeneralSecurityException
import javax.net.ServerSocketFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal sealed interface BridgeStatus {
    data object Stopped : BridgeStatus
    data object Starting : BridgeStatus
    data object Running : BridgeStatus
    data class Failed(val message: String) : BridgeStatus

    val active: Boolean
        get() = this == Starting || this == Running
}

class BridgeService : Service() {
    private val listeners = mutableListOf<BridgeHttp>()
    private var wakeLock: PowerManager.WakeLock? = null
    private val serviceScope = CoroutineScope(Dispatchers.Main.immediate)
    private lateinit var events: BridgeLog

    override fun onCreate() {
        super.onCreate()
        events = BridgeLog(this)
    }

    @SuppressLint("WakelockTimeout")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (listeners.isNotEmpty()) return START_NOT_STICKY
        if (intent?.action != ACTION_START) {
            return rejectStart(
                startId,
                "Unknown bridge service action.",
                "Startup skipped: unknown service action."
            )
        }
        mutableStatus.value = BridgeStatus.Starting
        val config = BridgeConfig(this)
        val boards = XiaoBoards(this, config)
        val connected = connections(boards)
        if (connected.values.none { it }) {
            return rejectStart(
                startId,
                "Connect and authorize a board before starting.",
                "Startup skipped: no assigned XIAO with USB access."
            )
        }

        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(
                    NOTIFICATION,
                    notification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                )
            } else {
                startForeground(NOTIFICATION, notification())
            }
        } catch (_: SecurityException) {
            return rejectStart(
                startId,
                "Android refused to start the USB bridge. Reconnect and authorize the board.",
                "Startup failed: Android refused the USB foreground service."
            )
        }

        try {
            val startedAt = SystemClock.elapsedRealtime()
            val tls = BridgeTls(this)
            if (tls.configured) {
                listen(BridgeTls.PORT, tls.context().serverSocketFactory, config, boards, startedAt)
            }
            if (config.httpEnabled) {
                listen(
                    BridgeConfig.PORT,
                    ServerSocketFactory.getDefault(),
                    config,
                    boards,
                    startedAt
                )
            }
            check(listeners.isNotEmpty()) { "No bridge listener was configured." }
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SkylightBridge:server")
                .also { it.acquire() }
            mutableStatus.value = BridgeStatus.Running
            events.record("Bridge started.")
            watchUsb(boards, connected)
        } catch (_: IOException) {
            mutableStatus.value =
                BridgeStatus.Failed("Could not open a bridge listener or read its identity.")
            events.record("Startup failed: could not open a bridge listener.")
            stopSelf(startId)
        } catch (_: GeneralSecurityException) {
            mutableStatus.value = BridgeStatus.Failed("The HTTPS identity could not be loaded.")
            events.record("Startup failed: the HTTPS identity could not be loaded.")
            stopSelf(startId)
        } catch (_: RuntimeException) {
            mutableStatus.value = BridgeStatus.Failed(
                "Android could not start the bridge. Reconnect the USB board and try again."
            )
            events.record("Startup failed: Android could not start the bridge.")
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    private fun listen(
        port: Int,
        sockets: ServerSocketFactory,
        config: BridgeConfig,
        boards: XiaoBoards,
        startedAt: Long
    ) {
        listeners += BridgeHttp(
            port,
            token = config::token,
            trustedClient = { config.trustedClient },
            health = { health(config, boards, startedAt) },
            socketFactory = sockets,
            sendPrinterStatus = boards::sendPrinterStatus
        ) { side, command ->
            try {
                boards.send(side, command)
            } catch (failure: BridgeHttp.Failure) {
                val action = command.substringBefore(' ')
                events.record("${side.label} $action failed: ${failure.code}.", usbError = true)
                throw failure
            }
        }
    }

    private fun rejectStart(startId: Int, reason: String, event: String): Int {
        mutableStatus.value = BridgeStatus.Failed(reason)
        events.record(event)
        // Complete the foreground-service launch before stopping, even when no USB grant exists.
        val notification = notification("Bridge could not start")
        when {
            Build.VERSION.SDK_INT >= 34 -> {
                startForeground(
                    NOTIFICATION,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE
                )
            }

            Build.VERSION.SDK_INT >= 29 -> {
                startForeground(
                    NOTIFICATION,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                )
            }

            else -> startForeground(NOTIFICATION, notification)
        }
        stopSelf(startId)
        return START_NOT_STICKY
    }

    private fun connections(boards: XiaoBoards) =
        BoardSlot.entries.associateWith { boards.find(it) != null }

    private fun watchUsb(boards: XiaoBoards, initialConnections: Map<BoardSlot, Boolean>) {
        serviceScope.launch {
            var previous = initialConnections
            while (isActive) {
                delay(5_000L)
                val connected = connections(boards)
                for ((side, online) in connected) {
                    if (previous[side] != online) {
                        val usbStatus = if (online) "connected" else "unavailable"
                        events.record("${side.label} USB $usbStatus.", usbError = !online)
                    }
                }
                previous = connected
            }
        }
    }

    private fun health(config: BridgeConfig, boards: XiaoBoards, startedAt: Long): BridgeHealth {
        val slots = connections(boards).filterKeys {
            it != BoardSlot.PRINTER ||
                config.serial(it) != null
        }
            .entries.associate { (side, connected) ->
                side.route to
                    SlotHealth(assigned = config.serial(side) != null, connected = connected)
            }
        val assigned = slots.values.filter(SlotHealth::assigned)
        return BridgeHealth(
            healthy = assigned.isNotEmpty() && assigned.all(SlotHealth::connected),
            uptimeSeconds = (SystemClock.elapsedRealtime() - startedAt) / 1000,
            slots = slots,
            lastUsbError = events.lastUsbError()
        )
    }

    private fun notification(text: String = "Available to Home Assistant"): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Skylight connection", NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_bridge)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        serviceScope.cancel()
        val wasRunning = status.value == BridgeStatus.Running
        mutableStatus.update { if (it.active) BridgeStatus.Stopped else it }
        listeners.forEach(BridgeHttp::close)
        listeners.clear()
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        if (wasRunning) events.record("Bridge stopped.")
        super.onDestroy()
    }

    override fun onBind(intent: Intent?) = null

    companion object {
        internal const val ACTION_START = "local.skylight.bridge.START"
        private const val CHANNEL = "skylight_bridge"
        private const val NOTIFICATION = 8787

        private val mutableStatus = MutableStateFlow<BridgeStatus>(BridgeStatus.Stopped)
        internal val status = mutableStatus.asStateFlow()

        internal fun clearFailure() {
            mutableStatus.update { if (it is BridgeStatus.Failed) BridgeStatus.Stopped else it }
        }

        internal fun requestStart(context: Context) {
            val previous = status.value
            if (previous.active ||
                !mutableStatus.compareAndSet(previous, BridgeStatus.Starting)
            ) {
                return
            }
            val service = Intent(context, BridgeService::class.java).setAction(ACTION_START)
            try {
                checkNotNull(context.startForegroundService(service))
            } catch (failure: RuntimeException) {
                val message = "Android could not start the bridge."
                mutableStatus.value = BridgeStatus.Failed(message)
                BridgeLog(
                    context
                ).record("Startup failed: Android did not accept the service request.")
                Log.w("SkylightBridge", message, failure)
            }
        }
    }
}
