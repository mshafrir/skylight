package local.skylight.bridge

import android.content.Context
import android.util.Base64
import androidx.core.content.edit
import java.security.SecureRandom

internal enum class Side(val route: String, val label: String) {
    LEFT("left", "LEFT"),
    RIGHT("right", "RIGHT");

    fun other() = if (this == LEFT) RIGHT else LEFT
}

internal class BridgeConfig(context: Context) {
    private val preferences = context.getSharedPreferences("bridge", Context.MODE_PRIVATE)

    var startOnBoot: Boolean
        get() = preferences.getBoolean("start_on_boot", false)
        set(enabled) {
            preferences.edit { putBoolean("start_on_boot", enabled) }
        }

    fun token(): String = synchronized(tokenLock) {
        preferences.getString("token", null) ?: ByteArray(18).let { bytes ->
            SecureRandom().nextBytes(bytes)
            Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
                .also { token -> preferences.edit { putString("token", token) } }
        }
    }

    fun serial(side: Side): String? = preferences.getString("board.${side.route}", null)

    fun assign(side: Side, serial: String?) {
        updateAssignments(mapOf(side to serial))
    }

    fun updateAssignments(changes: Map<Side, String?>) = synchronized(assignmentLock) {
        val activeSerials = Side.entries.mapNotNull { side ->
            if (changes.containsKey(side)) changes[side] else serial(side)
        }
        require(activeSerials.toSet().size == activeSerials.size) {
            "A USB serial number cannot be assigned to both sides."
        }
        preferences.edit {
            changes.forEach { (side, serial) -> putString("board.${side.route}", serial) }
        }
    }

    companion object {
        const val PORT = 8787
        private val tokenLock = Any()
        private val assignmentLock = Any()
    }
}
