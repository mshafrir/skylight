package local.skylight.bridge

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject

/** Receives explicit management broadcasts from callers holding android.permission.DUMP. */
class BridgeAdminReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_MANAGE) return
        val config = BridgeConfig(context)
        val boards = XiaoBoards(context, config)

        try {
            val result = when (intent.getStringExtra("command")) {
                "status" -> status(config, boards)

                "boot" -> {
                    @Suppress("DEPRECATION")
                    val enabled = intent.extras?.get("enabled") as? Boolean
                    requireNotNull(enabled) { "Provide --ez enabled true or --ez enabled false." }
                    config.startOnBoot = enabled
                    status(config, boards)
                }

                "configure" -> {
                    checkStopped()
                    val changes = Side.entries.mapNotNull { side ->
                        intent.getStringExtra(side.route)?.let { serial ->
                            require(SERIAL_PATTERN.matches(serial)) {
                                "Invalid USB serial number for ${side.route}."
                            }
                            side to serial
                        }
                    }.toMap()
                    require(changes.isNotEmpty()) { "Provide a left or right USB serial number." }
                    config.updateAssignments(changes)
                    status(config, boards)
                }

                "unassign" -> {
                    checkStopped()
                    val side = Side.entries.singleOrNull {
                        it.route == intent.getStringExtra("side")
                    }
                    requireNotNull(side) { "Choose side left or right." }
                    config.assign(side, null)
                    status(config, boards)
                }

                "authorize" -> authorize(context, intent, boards)

                "token" -> JSONObject().put("token", config.token())

                else -> throw IllegalArgumentException(
                    "Choose status, boot, configure, unassign, authorize, or token."
                )
            }
            if (isOrderedBroadcast) setResult(0, result.toString(), null)
        } catch (failure: IllegalArgumentException) {
            reportError(failure.message ?: "Invalid management request.")
        } catch (failure: IllegalStateException) {
            reportError(failure.message ?: "The bridge cannot process this request.")
        } catch (_: SecurityException) {
            reportError("Android refused the USB permission request.")
        }
    }

    private fun checkStopped() {
        check(!BridgeService.status.value.active) {
            "Stop the bridge before changing USB assignments."
        }
    }

    private fun status(config: BridgeConfig, boards: XiaoBoards): JSONObject {
        val slots = JSONObject()
        for (side in Side.entries) {
            slots.put(
                side.route,
                JSONObject()
                    .put("serial", config.serial(side) ?: JSONObject.NULL)
                    .put("connected", boards.find(side) != null)
            )
        }
        val devices = JSONArray()
        for (device in boards.devices()) {
            devices.put(
                JSONObject()
                    .put("id", device.deviceId)
                    .put("serial", boards.serial(device) ?: JSONObject.NULL)
                    .put("authorized", boards.manager.hasPermission(device))
            )
        }
        val status = BridgeService.status.value
        return JSONObject()
            .put("running", status == BridgeStatus.Running)
            .put("start_on_boot", config.startOnBoot)
            .put("port", BridgeConfig.PORT)
            .put("slots", slots)
            .put("usb", devices)
            .put("error", (status as? BridgeStatus.Failed)?.message ?: JSONObject.NULL)
    }

    private fun authorize(context: Context, intent: Intent, boards: XiaoBoards): JSONObject {
        val devices = boards.devices()
        val device = if (intent.hasExtra("device_id")) {
            devices.singleOrNull { it.deviceId == intent.getIntExtra("device_id", -1) }
                ?: throw IllegalArgumentException("That XIAO device ID is not connected.")
        } else {
            devices.singleOrNull { !boards.manager.hasPermission(it) }
                ?: devices.singleOrNull()
                ?: throw IllegalArgumentException(
                    "Use status to find a XIAO and specify device_id."
                )
        }

        val authorized = boards.manager.hasPermission(device)
        if (!authorized) {
            // Android records the grant. This explicit callback does not alter slot assignments.
            val callback = Intent(
                context,
                BridgeAdminReceiver::class.java
            ).setAction(ACTION_USB_RESULT)
            val result = PendingIntent.getBroadcast(
                context,
                device.deviceId,
                callback,
                PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_MUTABLE
            )
            boards.manager.requestPermission(device, result)
        }
        return JSONObject().put("device_id", device.deviceId).put("authorized", authorized)
            .put("prompt_requested", !authorized)
    }

    private fun reportError(message: String) {
        if (isOrderedBroadcast) setResult(1, JSONObject().put("error", message).toString(), null)
    }

    companion object {
        private const val ACTION_MANAGE = "local.skylight.bridge.MANAGE"
        private const val ACTION_USB_RESULT = "local.skylight.bridge.ADMIN_USB_RESULT"
        private val SERIAL_PATTERN = Regex("[A-Za-z0-9._-]{1,128}")
    }
}
