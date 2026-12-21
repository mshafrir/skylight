package local.skylight.bridge

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.io.IOException
import java.security.GeneralSecurityException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Receives explicit management broadcasts from callers holding android.permission.DUMP. */
class BridgeAdminReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_MANAGE) return
        val config = BridgeConfig(context)
        val boards = XiaoBoards(context, config)
        val tls = BridgeTls(context)

        try {
            val result = when (intent.getStringExtra("command")) {
                "status" -> status(config, boards, tls)

                "boot" -> {
                    @Suppress("DEPRECATION")
                    val enabled = intent.extras?.get("enabled") as? Boolean
                    requireNotNull(enabled) { "Provide --ez enabled true or --ez enabled false." }
                    config.startOnBoot = enabled
                    status(config, boards, tls)
                }

                "configure" -> {
                    checkStopped()
                    val changes = BoardSlot.entries.mapNotNull { side ->
                        intent.getStringExtra(side.route)?.let { serial ->
                            require(SERIAL_PATTERN.matches(serial)) {
                                "Invalid USB serial number for ${side.route}."
                            }
                            side to serial
                        }
                    }.toMap()
                    require(changes.isNotEmpty()) {
                        "Provide a left, right, or printer USB serial number."
                    }
                    config.updateAssignments(changes)
                    status(config, boards, tls)
                }

                "unassign" -> {
                    checkStopped()
                    val side = BoardSlot.entries.singleOrNull {
                        it.route == intent.getStringExtra("side")
                    }
                    requireNotNull(side) { "Choose left, right, or printer." }
                    config.assign(side, null)
                    status(config, boards, tls)
                }

                "authorize" -> authorize(context, intent, boards)

                "restrict_client" -> {
                    val address = requireNotNull(intent.getStringExtra("address")) {
                        "Provide --es address with a literal IP address or the value any."
                    }
                    config.restrictClient(address.takeUnless { it == "any" })
                    status(config, boards, tls)
                }

                "install_tls" -> {
                    val hostname = tls.install()
                    config.tlsHostname = hostname
                    Json.encodeToString(TlsInstall(hostname, BridgeTls.PORT))
                }

                "remove_tls" -> {
                    check(config.httpEnabled) { "Enable HTTP before removing the HTTPS identity." }
                    tls.remove()
                    config.tlsHostname = null
                    status(config, boards, tls)
                }

                "http" -> {
                    @Suppress("DEPRECATION")
                    val enabled = intent.extras?.get("enabled") as? Boolean
                    requireNotNull(enabled) { "Provide --ez enabled true or --ez enabled false." }
                    check(enabled || tls.configured) {
                        "Install and verify an HTTPS identity before disabling HTTP."
                    }
                    config.httpEnabled = enabled
                    status(config, boards, tls)
                }

                "rotate_token" -> {
                    config.rotateToken()
                    status(config, boards, tls)
                }

                "token" -> Json.encodeToString(AccessToken(config.token()))

                else -> throw IllegalArgumentException(
                    "Choose status, boot, configure, unassign, authorize, restrict_client, " +
                        "install_tls, remove_tls, http, rotate_token, or token."
                )
            }
            if (isOrderedBroadcast) setResult(0, result, null)
        } catch (failure: IllegalArgumentException) {
            reportError(failure.message ?: "Invalid management request.")
        } catch (failure: IllegalStateException) {
            reportError(failure.message ?: "The bridge cannot process this request.")
        } catch (_: IOException) {
            reportError("Could not read or store the staged PKCS#12 identity.")
        } catch (_: GeneralSecurityException) {
            reportError("The staged HTTPS certificate or private key could not be loaded.")
        } catch (_: SecurityException) {
            reportError("Android refused the USB permission request.")
        }
    }

    private fun checkStopped() {
        check(!BridgeService.status.value.active) {
            "Stop the bridge before changing USB assignments."
        }
    }

    private fun status(config: BridgeConfig, boards: XiaoBoards, tls: BridgeTls): String {
        val slots = BoardSlot.entries.associate { side ->
            side.route to AdminSlot(config.serial(side), boards.find(side) != null)
        }
        val devices = boards.devices().map { device ->
            AdminUsbDevice(
                id = device.deviceId,
                serial = boards.serial(device),
                authorized = boards.manager.hasPermission(device)
            )
        }
        val status = BridgeService.status.value
        return Json.encodeToString(
            AdminStatus(
                running = status == BridgeStatus.Running,
                startOnBoot = config.startOnBoot,
                port = BridgeConfig.PORT,
                httpEnabled = config.httpEnabled,
                httpsPort = BridgeTls.PORT.takeIf { tls.configured },
                trustedClient = config.trustedClient?.hostAddress,
                slots = slots,
                usb = devices,
                error = (status as? BridgeStatus.Failed)?.message
            )
        )
    }

    private fun authorize(context: Context, intent: Intent, boards: XiaoBoards): String {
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
        return Json.encodeToString(UsbAuthorization(device.deviceId, authorized, !authorized))
    }

    private fun reportError(message: String) {
        if (isOrderedBroadcast) setResult(1, Json.encodeToString(BridgeError(message)), null)
    }

    @Serializable
    private data class AdminStatus(
        val running: Boolean,
        @SerialName("start_on_boot") val startOnBoot: Boolean,
        val port: Int,
        @SerialName("http_enabled") val httpEnabled: Boolean,
        @SerialName("https_port") val httpsPort: Int?,
        @SerialName("trusted_client") val trustedClient: String?,
        val slots: Map<String, AdminSlot>,
        val usb: List<AdminUsbDevice>,
        val error: String?
    )

    @Serializable
    private data class AdminSlot(val serial: String?, val connected: Boolean)

    @Serializable
    private data class AdminUsbDevice(val id: Int, val serial: String?, val authorized: Boolean)

    @Serializable
    private data class UsbAuthorization(
        @SerialName("device_id") val deviceId: Int,
        val authorized: Boolean,
        @SerialName("prompt_requested") val promptRequested: Boolean
    )

    @Serializable
    private data class TlsInstall(val hostname: String, val port: Int)

    @Serializable
    private data class AccessToken(val token: String)

    companion object {
        private const val ACTION_MANAGE = "local.skylight.bridge.MANAGE"
        private const val ACTION_USB_RESULT = "local.skylight.bridge.ADMIN_USB_RESULT"
        private val SERIAL_PATTERN = Regex("[A-Za-z0-9._-]{1,128}")
    }
}
