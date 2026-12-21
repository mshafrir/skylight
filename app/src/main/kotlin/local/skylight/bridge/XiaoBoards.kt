package local.skylight.bridge

import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.SystemClock
import com.hoho.android.usbserial.driver.CdcAcmSerialDriver
import com.hoho.android.usbserial.driver.UsbSerialPort
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

internal data class AttachedXiao(
    val id: Int,
    val serial: String?,
    val hasPermission: Boolean = true
)

internal data class UsbInventory(val devices: List<AttachedXiao>) {
    fun rows(assignments: Map<BoardSlot, String?>): List<BoardRowState> {
        val counts = devices.mapNotNull(AttachedXiao::serial).groupingBy { it }.eachCount()
        val bySerial = assignments.entries.filter { it.value != null }.associate {
            it.value to
                it.key
        }
        val attached = devices.map { device ->
            val ambiguous = (counts[device.serial] ?: 0) > 1
            BoardRowState(
                device.serial,
                bySerial[device.serial].takeUnless {
                    ambiguous
                },
                device,
                ambiguous
            )
        }
        val saved = assignments.mapNotNull { (role, serial) ->
            serial?.takeIf { counts[it] != 1 }?.let { BoardRowState(it, role) }
        }
        return attached + saved
    }
}

internal class XiaoBoards(context: Context, private val config: BridgeConfig) {
    val manager: UsbManager = context.getSystemService(UsbManager::class.java)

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

    fun find(side: BoardSlot): UsbDevice? {
        val assigned = config.serial(side) ?: return null
        return devices().singleOrNull { serial(it) == assigned }
    }

    fun inventory(): UsbInventory = UsbInventory(
        devices().map { device ->
            AttachedXiao(device.deviceId, serial(device), manager.hasPermission(device))
        }
    )

    fun send(side: BoardSlot, command: String): SkylightReply = boardLocks.getValue(side).withLock {
        val action = command.substringBefore(' ')
        exchange(assignedDevice(side), "velux skylight $command", 5_500L) { line ->
            if (line.startsWith('{')) decodeSkylightReply(line, action) else null
        }
    }

    fun firmwareVersion(side: BoardSlot): FirmwareVersion {
        val lock = boardLocks.getValue(side)
        if (!lock.tryLock()) throw BridgeHttp.Failure(503, "board_busy")
        try {
            return exchange(
                assignedDevice(side),
                "getVersion",
                1_500L,
                decode = ::decodeFirmwareVersion
            )
        } finally {
            lock.unlock()
        }
    }

    fun sendPrinterStatus(status: PrinterLightStatus) =
        boardLocks.getValue(BoardSlot.PRINTER).withLock {
            exchange(
                assignedDevice(BoardSlot.PRINTER),
                status.command,
                800L,
                lineEnding = "\n"
            ) { line ->
                Unit.takeIf { line == status.command }
            }
        }

    private fun assignedDevice(side: BoardSlot): UsbDevice =
        find(side) ?: throw BridgeHttp.Failure(503, "board_unavailable")

    private fun <T : Any> exchange(
        device: UsbDevice,
        command: String,
        timeoutMillis: Long,
        lineEnding: String = "\r\n",
        decode: (String) -> T?
    ): T {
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
            serial.write("$command$lineEnding".toByteArray(Charsets.US_ASCII), 500)
            return receive(serial, buffer, timeoutMillis, decode)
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

    private fun <T : Any> receive(
        port: UsbSerialPort,
        buffer: ByteArray,
        timeoutMillis: Long,
        decode: (String) -> T?
    ): T {
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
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
                decode(candidate)?.let { return it }
            }
        }
        throw BridgeHttp.Failure(504, "board_response_timeout")
    }

    private companion object {
        // The activity and foreground service both use these USB ports.
        val boardLocks = BoardSlot.entries.associateWith { ReentrantLock() }
    }
}
