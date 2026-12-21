package local.skylight.bridge

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

@Serializable
internal data class BridgeError(val error: String)

@Serializable
internal data class BridgeHealth(
    val healthy: Boolean,
    @SerialName("uptime_seconds") val uptimeSeconds: Long,
    val slots: Map<String, SlotHealth>,
    @SerialName("last_usb_error") val lastUsbError: String?
)

@Serializable
internal data class SlotHealth(val assigned: Boolean, val connected: Boolean)

internal enum class PrinterLightStatus(val route: String, val command: String) {
    IDLE("idle", "I"),
    ACTIVE("active", "A"),
    PAUSED("paused", "P"),
    FINISHED("finished", "F"),
    ERROR("error", "E"),
    UNKNOWN("unknown", "U")
}

@Serializable
internal data class SkylightReply(
    val event: String,
    val device: String,
    val action: String,
    val position: Int,
    val paired: Boolean
)

internal fun decodeSkylightReply(line: String, action: String): SkylightReply? {
    val event = try {
        Json.parseToJsonElement(line) as? JsonObject
    } catch (_: SerializationException) {
        null
    } ?: return null

    val type = event.primitive("event")?.content
    if (type == "velux_error") throw BridgeHttp.Failure(502, "board_rejected_command")

    val expectedType = if (action == "status") "velux_status" else "velux_state"
    if (type != expectedType || event.primitive("device")?.content != "skylight" ||
        event.primitive("action")?.content != action
    ) {
        return null
    }

    val rawPosition = event.primitive("position") ?: return null
    val position = rawPosition.intOrNull
        ?: rawPosition.doubleOrNull?.takeIf { it.isFinite() }?.toInt()
        ?: return null
    val paired = event.primitive("paired")?.content?.lowercase()?.toBooleanStrictOrNull()
        ?: return null
    return SkylightReply(expectedType, "skylight", action, position, paired)
}

private fun JsonObject.primitive(key: String): JsonPrimitive? = this[key] as? JsonPrimitive
