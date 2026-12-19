package local.skylight.bridge

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.net.ConnectivityManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.net.Inet4Address

class MainActivity : ComponentActivity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var config: BridgeConfig
    private lateinit var events: BridgeLog
    private lateinit var boards: XiaoBoards
    private var pendingSide: Side? = null
    private var pendingDeviceId: Int? = null
    private var message: String? = null
    private var starting = false
    private var ui by mutableStateOf(BridgeUiState())
    private var dialog by mutableStateOf<BridgeDialog?>(null)

    private val refreshTimer = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 1300)
        }
    }
    private val permissionResult = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val side = pendingSide ?: return
            if (intent.action != PERMISSION_ACTION) return
            val device = if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE)
            } ?: return
            if (device.deviceId != pendingDeviceId) return
            pendingSide = null
            pendingDeviceId = null
            if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) {
                bind(side, device)
            } else {
                message = "USB access was declined."
                events.record("${side.label} USB access was declined.", usbError = true)
                refresh()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        config = BridgeConfig(this)
        events = BridgeLog(this)
        boards = XiaoBoards(this, config)
        pendingSide = Side.entries.firstOrNull { it.route == savedInstanceState?.getString("usb_side") }
        pendingDeviceId = pendingSide?.let { savedInstanceState?.getInt("usb_id") }
        registerUsbPermissionReceiver()
        refresh()
        setContent {
            SkylightTheme {
                BridgeScreen(
                    state = ui,
                    onManage = ::choose,
                    onToken = { dialog = BridgeDialog.Token(config.token()) },
                    onEvents = { dialog = BridgeDialog.Events(events.recent()) },
                    onToggle = ::toggleBridge,
                    onToggleBoot = {
                        config.startOnBoot = !config.startOnBoot
                        refresh()
                    }
                )
                dialog?.let {
                    BridgePopup(it, onDismiss = { dialog = null }, onCopy = ::copyToken)
                }
            }
        }
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private fun registerUsbPermissionReceiver() {
        val filter = IntentFilter(PERMISSION_ACTION)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(permissionResult, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            // On older Android versions only an app signed with our key may send this broadcast.
            registerReceiver(permissionResult, filter, USB_RESULT_PERMISSION, null)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pendingSide?.let { outState.putString("usb_side", it.route) }
        pendingDeviceId?.let { outState.putInt("usb_id", it) }
    }

    override fun onStart() {
        super.onStart()
        handler.post(refreshTimer)
    }

    override fun onStop() {
        handler.removeCallbacks(refreshTimer)
        super.onStop()
    }

    override fun onDestroy() {
        unregisterReceiver(permissionResult)
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun refresh() {
        if (BridgeService.running) starting = false
        val rows = Side.entries.map { side ->
            BoardRowState(side, config.serial(side), boards.find(side) != null)
        }
        ui = BridgeUiState(
            boards = rows,
            address = networkAddress()?.let { "http://$it:${BridgeConfig.PORT}" },
            running = BridgeService.running,
            starting = starting,
            startOnBoot = config.startOnBoot,
            warning = BridgeService.error ?: message
        )
    }

    private fun networkAddress(): String? {
        val manager = getSystemService(ConnectivityManager::class.java)
        return manager.getLinkProperties(manager.activeNetwork)?.linkAddresses
            ?.map { it.address }?.filterIsInstance<Inet4Address>()?.firstOrNull()?.hostAddress
    }

    private fun choose(side: Side) {
        if (BridgeService.running || starting) {
            message = "Stop the bridge before changing USB assignments."
            refresh()
            return
        }
        if (pendingSide != null) return
        val devices = boards.devices()
        val current = config.serial(side)
        if (devices.isEmpty() && current == null) {
            message = "No XIAO found. Connect a board with a USB data cable."
            refresh()
            return
        }

        val options = devices.map { device ->
            val serial = boards.serial(device)
            val label = if (serial != null) "XIAO  ·  $serial"
                else "Authorize XIAO on USB device ${device.deviceId}"
            BridgeDialog.Option(label) {
                authorize(side, device)
            }
        }.toMutableList()
        if (current != null) {
            options += BridgeDialog.Option("Forget $current") {
                config.assign(side, null)
                message = null
                refresh()
            }
        }
        dialog = BridgeDialog.Choose(side, options)
    }

    private fun authorize(side: Side, device: UsbDevice) {
        if (boards.manager.hasPermission(device)) {
            bind(side, device)
        } else {
            pendingSide = side
            pendingDeviceId = device.deviceId
            val intent = Intent(PERMISSION_ACTION).setPackage(packageName)
            val result = PendingIntent.getBroadcast(
                this, device.deviceId, intent,
                PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_MUTABLE
            )
            try {
                boards.manager.requestPermission(device, result)
            } catch (_: IllegalArgumentException) {
                pendingSide = null
                pendingDeviceId = null
                message = "The USB board disconnected. Plug it back in to try again."
                refresh()
            }
        }
    }

    private fun bind(side: Side, device: UsbDevice) {
        val serial = boards.serial(device)
        message = when {
            serial == null -> "The board did not provide a USB serial number."
            serial == config.serial(side.other()) -> "This board is already assigned to ${side.other().label}."
            else -> {
                config.assign(side, serial)
                BridgeService.error = null
                null
            }
        }
        refresh()
    }

    private fun toggleBridge() {
        if (starting) return
        message = null
        BridgeService.error = null
        val intent = Intent(this, BridgeService::class.java).setAction(BridgeService.ACTION_START)
        if (BridgeService.running) {
            stopService(intent)
        } else if (ui.boards.none { it.connected }) {
            message = "Assign and authorize a board first."
            events.record("Startup skipped: no assigned XIAO with USB access.")
        } else {
            try {
                starting = true
                startService(intent)
            } catch (_: RuntimeException) {
                starting = false
                message = "Android could not start the bridge."
            }
        }
        refresh()
        handler.postDelayed({
            starting = false
            refresh()
        }, 350)
    }

    private fun copyToken(token: String) {
        val clip = ClipData.newPlainText("Skylight Bridge token", token)
        getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        dialog = null
    }

    companion object {
        private const val PERMISSION_ACTION = "local.skylight.bridge.USB_PERMISSION"
        private const val USB_RESULT_PERMISSION = "local.skylight.bridge.permission.USB_RESULT"
    }
}
