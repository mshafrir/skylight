package local.skylight.bridge

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.net.ConnectivityManager
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.content.getSystemService
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import java.net.Inet4Address
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

class MainActivity : ComponentActivity() {
    private lateinit var config: BridgeConfig
    private lateinit var events: BridgeLog
    private lateinit var boards: XiaoBoards
    private var pendingSide: Side? = null
    private var pendingDeviceId: Int? = null
    private var message: String? = null
    private var ui by mutableStateOf(BridgeUiState())
    private var dialog by mutableStateOf<BridgeDialog?>(null)

    private val permissionResult = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val side = pendingSide ?: return
            if (intent.action != PERMISSION_ACTION) return
            val device =
                IntentCompat.getParcelableExtra(
                    intent,
                    UsbManager.EXTRA_DEVICE,
                    UsbDevice::class.java
                )
                    ?: return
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
        pendingSide =
            Side.entries.firstOrNull { it.route == savedInstanceState?.getString("usb_side") }
        pendingDeviceId = pendingSide?.let { savedInstanceState?.getInt("usb_id") }
        ContextCompat.registerReceiver(
            this,
            permissionResult,
            IntentFilter(PERMISSION_ACTION),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        refresh()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (isActive) {
                    refresh()
                    delay(1_300L)
                }
            }
        }
        setContent {
            val status by BridgeService.status.collectAsStateWithLifecycle()
            SkylightTheme {
                BridgeScreen(
                    state = ui.copy(status = status),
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
                    BridgePopup(
                        it,
                        onDismiss = { dialog = null },
                        onCopy = ::copyToken,
                        onRotate = { dialog = BridgeDialog.Token(config.rotateToken()) }
                    )
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pendingSide?.let { outState.putString("usb_side", it.route) }
        pendingDeviceId?.let { outState.putInt("usb_id", it) }
    }

    override fun onDestroy() {
        unregisterReceiver(permissionResult)
        super.onDestroy()
    }

    private fun refresh() {
        val inventory = boards.inventory()
        ui = BridgeUiState(
            boards = inventory.rows(config::serial),
            address = config.tlsHostname?.let { "https://$it:${BridgeTls.PORT}" }
                ?: networkAddress()?.let { "http://$it:${BridgeConfig.PORT}" },
            usbPermissionRequired = inventory.permissionRequired,
            startOnBoot = config.startOnBoot,
            warning = message
        )
    }

    private fun networkAddress(): String? {
        val manager = getSystemService<ConnectivityManager>() ?: return null
        return manager.getLinkProperties(manager.activeNetwork)?.linkAddresses
            ?.firstNotNullOfOrNull { (it.address as? Inet4Address)?.hostAddress }
    }

    private fun choose(side: Side) {
        if (pendingSide != null) return
        val current = config.serial(side)
        val status = BridgeService.status.value
        if (status.active) {
            if (status == BridgeStatus.Running && current != null) {
                dialog = BridgeDialog.Choose("${side.label} XIAO", listOf(versionOption(side)))
            } else {
                message = "Stop the bridge before changing USB assignments."
                refresh()
            }
            return
        }
        val devices = boards.devices()
        if (devices.isEmpty() && current == null) {
            message = "No XIAO found. Connect a board with a USB data cable."
            refresh()
            return
        }

        val options = buildList {
            devices.mapTo(this) { device ->
                val label = boards.serial(device)?.let { "XIAO  ·  $it" }
                    ?: "Authorize XIAO on USB device ${device.deviceId}"
                BridgeDialog.Option(label) { authorize(side, device) }
            }
            if (current != null) {
                add(versionOption(side))
                add(
                    BridgeDialog.Option("Forget $current") {
                        config.assign(side, null)
                        message = null
                        refresh()
                    }
                )
            }
        }
        dialog = BridgeDialog.Choose("Assign ${side.label}", options)
    }

    private fun versionOption(side: Side) = BridgeDialog.Option("Check firmware version") {
        val pending = BridgeDialog.Firmware(side)
        dialog = pending
        lifecycleScope.launch {
            val result = try {
                pending.copy(
                    version = runInterruptible(Dispatchers.IO) {
                        boards.firmwareVersion(side)
                    }
                )
            } catch (failure: BridgeHttp.Failure) {
                pending.copy(
                    error = when (failure.code) {
                        "board_unavailable", "usb_permission_required" ->
                            "Connect and authorize the assigned XIAO first."

                        "board_busy" -> "The XIAO is busy. Try again in a moment."

                        "board_response_timeout" -> "The XIAO did not report version information."

                        else -> "USB communication failed. Check the XIAO connection and try again."
                    }
                )
            }
            if (dialog === pending) dialog = result
        }
    }

    private fun authorize(side: Side, device: UsbDevice) {
        if (boards.manager.hasPermission(device)) {
            bind(side, device)
        } else {
            pendingSide = side
            pendingDeviceId = device.deviceId
            val intent = Intent(PERMISSION_ACTION).setPackage(packageName)
            val result = PendingIntent.getBroadcast(
                this,
                device.deviceId,
                intent,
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

            serial == config.serial(
                side.other()
            ) -> "This board is already assigned to ${side.other().label}."

            else -> {
                config.assign(side, serial)
                BridgeService.clearFailure()
                null
            }
        }
        refresh()
    }

    private fun toggleBridge() {
        val status = BridgeService.status.value
        if (status == BridgeStatus.Starting) return
        message = null
        BridgeService.clearFailure()
        if (status == BridgeStatus.Running) {
            stopService(Intent(this, BridgeService::class.java))
        } else if (Side.entries.none { boards.find(it) != null }) {
            message = "Assign and authorize a board first."
            events.record("Startup skipped: no assigned XIAO with USB access.")
        } else {
            BridgeService.requestStart(this)
        }
        refresh()
    }

    private fun copyToken(token: String) {
        val clip = ClipData.newPlainText("Skylight Bridge token", token)
        if (Build.VERSION.SDK_INT >= 33) {
            clip.description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        dialog = null
    }

    companion object {
        private const val PERMISSION_ACTION = "local.skylight.bridge.USB_PERMISSION"
    }
}
