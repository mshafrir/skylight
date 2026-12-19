package local.skylight.bridge

import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.SystemClock
import com.hoho.android.usbserial.driver.CdcAcmSerialDriver
import com.hoho.android.usbserial.driver.UsbSerialPort
import java.io.ByteArrayOutputStream
import java.io.IOException
import org.json.JSONException
import org.json.JSONObject

internal class XiaoBoards(context: Context, private val config: BridgeConfig) {
    val manager: UsbManager = context.getSystemService(UsbManager::class.java)
    private val boardLocks = Side.entries.associateWith { Any() }

    fun devices(): List<UsbDevice> = manager.deviceList.values
        .filter { it.vendorId == 0x2886 && it.productId == 0x0062 }
        .sortedBy { it.deviceId }

    fun serial(device: UsbDevice): String? {
        if (!manager.hasPermission(device)) return null
        return try {
            device.serialNumber?.takeUnless(String::isBlank)
        } catch (_: SecurityException) {
            null
        }
    }

    fun find(side: Side): UsbDevice? {
        val assigned = config.serial(side) ?: return null
        return devices().singleOrNull { serial(it) == assigned }
    }

    fun send(side: Side, command: String): String = synchronized(boardLocks.getValue(side)) {
        val device = find(side) ?: throw BridgeHttp.Failure(503, "board_unavailable")
        exchange(device, command)
    }

    private fun exchange(device: UsbDevice, command: String): String {
        val connection = try {
            manager.openDevice(device)
        } catch (_: SecurityException) {
            throw BridgeHttp.Failure(503, "usb_permission_required")
        } ?: throw BridgeHttp.Failure(503, "board_unavailable")

        var port: UsbSerialPort? = null
        try {
            val serial = CdcAcmSerialDriver(device).ports.first()
            port = serial
            serial.open(connection)
            serial.setParameters(115200, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
            serial.dtr = true
            serial.write("\r\n".toByteArray(Charsets.US_ASCII), 300)
            val buffer = ByteArray(512)
            val flushAt = SystemClock.elapsedRealtime() + 125
            while (SystemClock.elapsedRealtime() < flushAt) serial.read(buffer, 30)
            serial.write("velux skylight $command\r\n".toByteArray(Charsets.US_ASCII), 500)
            return receive(serial, buffer, command)
        } catch (_: IOException) {
            throw BridgeHttp.Failure(502, "serial_io_failed")
        } catch (_: RuntimeException) {
            throw BridgeHttp.Failure(502, "serial_io_failed")
        } finally {
            try {
                port?.close()
            } catch (_: IOException) {
                // The port may already be closed if the board was unplugged.
            } finally {
                connection.close()
            }
        }
    }

    private fun receive(port: UsbSerialPort, buffer: ByteArray, command: String): String {
        val deadline = SystemClock.elapsedRealtime() + 5500
        val action = command.substringBefore(' ')
        val expectedType = if (action == "status") "velux_status" else "velux_state"
        val line = ByteArrayOutputStream(256)
        while (SystemClock.elapsedRealtime() < deadline && !Thread.currentThread().isInterrupted) {
            val length = port.read(buffer, 100)
            for (index in 0 until length) {
                if (buffer[index] != '\n'.code.toByte() && line.size() < 2048) {
                    line.write(buffer[index].toInt())
                    continue
                }
                val candidate = line.toString(Charsets.UTF_8.name()).trim()
                line.reset()
                if (!candidate.startsWith("{\"event\":")) continue
                try {
                    val event = JSONObject(candidate)
                    val type = event.optString("event")
                    if (type ==
                        "velux_error"
                    ) {
                        throw BridgeHttp.Failure(502, "board_rejected_command")
                    }
                    if (type == expectedType && event.optString("device") == "skylight" &&
                        event.optString("action") == action
                    ) {
                        return JSONObject()
                            .put("event", type)
                            .put("device", "skylight")
                            .put("action", action)
                            .put("position", event.getInt("position"))
                            .put("paired", event.getBoolean("paired"))
                            .toString() + "\n"
                    }
                } catch (_: JSONException) {
                    // A firmware diagnostic or partial line is not a command response.
                }
            }
        }
        throw BridgeHttp.Failure(504, "board_response_timeout")
    }
}
