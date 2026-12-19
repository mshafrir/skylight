package local.skylight.bridge

import android.content.Context
import androidx.core.content.edit
import java.time.Instant

internal class BridgeLog(context: Context) {
    private val preferences = context.getSharedPreferences("bridge_events", Context.MODE_PRIVATE)

    data class Event(val time: Instant, val message: String)

    fun recent(): List<Event> = synchronized(lock) {
        readEvents()
    }

    private fun readEvents(): List<Event> =
        preferences.getString("events", "").orEmpty().lineSequence().mapNotNull { line ->
            val timestamp = line.substringBefore('\t').toLongOrNull() ?: return@mapNotNull null
            Event(Instant.ofEpochMilli(timestamp), line.substringAfter('\t'))
        }.toList()

    fun lastUsbError(): String? = preferences.getString("last_usb_error", null)

    fun record(message: String, usbError: Boolean = false) = synchronized(lock) {
        val now = Instant.now()
        val entries = readEvents()
        if (usbError && lastUsbError() == message &&
            entries.any { it.message == message && now.isBefore(it.time.plusSeconds(60)) }
        ) {
            return@synchronized
        }
        val updated = (listOf(Event(now, message)) + entries).take(60)
        preferences.edit {
            putString(
                "events",
                updated.joinToString("\n") {
                    "${it.time.toEpochMilli()}\t${it.message}"
                }
            )
            if (usbError) putString("last_usb_error", message)
        }
    }

    private companion object {
        val lock = Any()
    }
}
