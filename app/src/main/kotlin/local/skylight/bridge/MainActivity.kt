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
    private var pendingDeviceId: Int? = null
    private var message: String? = null
    private var ui by mutableStateOf(BridgeUiState())
    private var dialog by mutableStateOf<BridgeDialog?>(null)

    private val permissionResult = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != PERMISSION_ACTION) return
            val device =
                IntentCompat.getParcelableExtra(
                    intent,
                    UsbManager.EXTRA_DEVICE,
                    UsbDevice::class.java
                )
                    ?: return
            if (device.deviceId != pendingDeviceId) return
            pendingDeviceId = null
            if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) {
                message = null
                refresh()
                ui.boards.firstOrNull { it.device?.id == device.deviceId && it.canAssign }
                    ?.let(::choose)
            } else {
                showMessage("USB access was declined.")
                events.record("XIAO USB access was declined.", usbError = true)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        config = BridgeConfig(this)
        events = BridgeLog(this)
        boards = XiaoBoards(this, config)
        pendingDeviceId = savedInstanceState?.takeIf { it.containsKey("usb_id") }?.getInt("usb_id")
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
        pendingDeviceId?.let { outState.putInt("usb_id", it) }
    }

    override fun onDestroy() {
        unregisterReceiver(permissionResult)
        super.onDestroy()
    }

    private fun refresh() {
        val inventory = boards.inventory()
        pendingDeviceId?.let { pending ->
            if (inventory.devices.none { it.id == pending }) {
                pendingDeviceId = null
                message = "The USB board disconnected."
            }
        }
        ui = BridgeUiState(
            boards = inventory.rows(config.assignments()),
            address = config.tlsHostname?.let { "https://$it:${BridgeTls.PORT}" }
                ?: networkAddress()?.let { "http://$it:${BridgeConfig.PORT}" },
            startOnBoot = config.startOnBoot,
            warning = message
        )
    }

    private fun networkAddress(): String? {
        val manager = getSystemService<ConnectivityManager>() ?: return null
        return manager.getLinkProperties(manager.activeNetwork)?.linkAddresses
            ?.firstNotNullOfOrNull { (it.address as? Inet4Address)?.hostAddress }
    }

    private fun choose(row: BoardRowState) {
        refresh()
        if (pendingDeviceId != null) return
        val current = ui.boards.firstOrNull {
            it.key == row.key && (row.serial == null || it.serial == row.serial)
        } ?: run {
            showMessage("The USB board disconnected.")
            return
        }
        val device = current.device
        if (device?.hasPermission == false) {
            val attached = boards.devices().singleOrNull { it.deviceId == device.id }
            if (attached == null) {
                showMessage("The USB board disconnected.")
            } else {
                authorize(attached)
            }
            return
        }

        val serial = current.serial ?: return
        val role = current.role
        val canCheckFirmware = current.canAssign && role != null && role != BoardSlot.PRINTER
        if (BridgeService.status.value.active) {
            if (canCheckFirmware && BridgeService.status.value == BridgeStatus.Running) {
                dialog =
                    BridgeDialog.Choose("${role.roleName} · $serial", listOf(versionOption(role)))
            } else {
                showMessage("Stop the bridge before changing USB assignments.")
            }
            return
        }

        val options = buildList {
            if (current.canAssign) {
                val assignments = config.assignments()
                BoardSlot.entries.filter { it != role }.mapTo(this) { target ->
                    val occupant = assignments[target]
                    val label = occupant?.let {
                        "Replace ${target.roleName} · $occupant"
                    } ?: target.roleName
                    BridgeDialog.Option(label) {
                        if (occupant == null) {
                            saveRole(current, target, null)
                        } else {
                            dialog = BridgeDialog.Choose(
                                "Replace ${target.roleName}?",
                                listOf(
                                    BridgeDialog.Option("Assign $serial in place of $occupant") {
                                        saveRole(current, target, occupant)
                                    }
                                )
                            )
                        }
                    }
                }
            }
            if (role != null) {
                add(BridgeDialog.Option("Unassign") { saveRole(current, null, null) })
                if (canCheckFirmware) add(versionOption(role))
            }
        }
        if (options.isNotEmpty()) dialog = BridgeDialog.Choose("XIAO · $serial", options)
    }

    private fun versionOption(side: BoardSlot) = BridgeDialog.Option("Check firmware version") {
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

    private fun authorize(device: UsbDevice) {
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
            pendingDeviceId = null
            showMessage("The USB board disconnected. Plug it back in to try again.")
        }
    }

    private fun saveRole(row: BoardRowState, role: BoardSlot?, expectedOccupant: String?) {
        val serial = row.serial ?: return
        if (BridgeService.status.value.active) {
            showMessage("Stop the bridge before changing USB assignments.")
            return
        }
        if (role != null) {
            val connected = boards.inventory().rows(config.assignments()).any {
                it.key == row.key && it.serial == serial && it.canAssign
            }
            if (!connected) {
                showMessage("Reconnect and authorize the selected XIAO to assign it.")
                return
            }
        }
        try {
            config.setRole(serial, role, expectedOccupant)
            BridgeService.clearFailure()
            showMessage(null)
        } catch (failure: IllegalArgumentException) {
            showMessage(failure.message)
        }
    }

    private fun showMessage(text: String?) {
        message = text
        refresh()
    }

    private fun toggleBridge() {
        val status = BridgeService.status.value
        if (status == BridgeStatus.Starting) return
        message = null
        BridgeService.clearFailure()
        if (status == BridgeStatus.Running) {
            stopService(Intent(this, BridgeService::class.java))
        } else if (BoardSlot.entries.none { boards.find(it) != null }) {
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
