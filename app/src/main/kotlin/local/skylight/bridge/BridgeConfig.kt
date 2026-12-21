package local.skylight.bridge

import android.content.Context
import android.system.Os
import android.system.OsConstants
import android.util.Base64
import androidx.core.content.edit
import java.net.InetAddress
import java.security.SecureRandom

internal enum class BoardSlot(val route: String, val label: String, val roleName: String = label) {
    LEFT("left", "LEFT", "Left skylight"),
    RIGHT("right", "RIGHT", "Right skylight"),
    PRINTER("printer", "Printer light")
}

internal class BridgeConfig(context: Context) {
    private val preferences = context.getSharedPreferences("bridge", Context.MODE_PRIVATE)

    var startOnBoot: Boolean
        get() = preferences.getBoolean("start_on_boot", false)
        set(enabled) {
            preferences.edit { putBoolean("start_on_boot", enabled) }
        }

    var tlsHostname: String?
        get() = preferences.getString("tls_hostname", null)
        set(hostname) {
            preferences.edit { putString("tls_hostname", hostname) }
        }

    var httpEnabled: Boolean
        get() = preferences.getBoolean("http_enabled", true)
        set(enabled) {
            preferences.edit { putBoolean("http_enabled", enabled) }
        }

    fun token(): String = synchronized(tokenLock) {
        preferences.getString("token", null) ?: generateToken()
    }

    fun rotateToken(): String = synchronized(tokenLock) { generateToken() }

    private fun generateToken(): String = ByteArray(18).let { bytes ->
        SecureRandom().nextBytes(bytes)
        Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
            .also { token -> preferences.edit { putString("token", token) } }
    }

    val trustedClient: InetAddress?
        get() = preferences.getString("trusted_client", null)?.let(::parseAddress)

    fun restrictClient(address: String?) {
        val client = address?.let(::parseAddress)
        preferences.edit { putString("trusted_client", client?.hostAddress) }
    }

    private fun parseAddress(address: String): InetAddress {
        val family = if (':' in address) OsConstants.AF_INET6 else OsConstants.AF_INET
        require(address.length in 1..45 && ADDRESS_CHARS.matches(address)) {
            "Provide one literal IPv4 or IPv6 address."
        }
        val parsed = requireNotNull(Os.inet_pton(family, address)) {
            "Provide one literal IPv4 or IPv6 address."
        }
        // Normalize IPv4-mapped IPv6 addresses the same way as Java's socket peer addresses.
        return InetAddress.getByAddress(parsed.address)
    }

    fun serial(side: BoardSlot): String? = preferences.getString("board.${side.route}", null)

    fun assignments(): Map<BoardSlot, String?> = synchronized(assignmentLock) {
        BoardSlot.entries.associateWith(::serial)
    }

    fun setRole(usbSerial: String, role: BoardSlot?, expectedOccupant: String? = null) =
        synchronized(assignmentLock) {
            require(role == null || serial(role) == expectedOccupant) {
                "The role changed. Select the board again."
            }
            val changes = BoardSlot.entries.filter { serial(it) == usbSerial }
                .associateWith<BoardSlot, String?> { null }.toMutableMap()
            if (role != null) changes[role] = usbSerial
            updateAssignments(changes)
        }

    fun assign(side: BoardSlot, serial: String?) {
        updateAssignments(mapOf(side to serial))
    }

    fun updateAssignments(changes: Map<BoardSlot, String?>) = synchronized(assignmentLock) {
        val activeSerials = BoardSlot.entries.mapNotNull { side ->
            if (changes.containsKey(side)) changes[side] else serial(side)
        }
        require(activeSerials.toSet().size == activeSerials.size) {
            "A USB serial number can only be assigned to one slot."
        }
        preferences.edit {
            changes.forEach { (side, serial) -> putString("board.${side.route}", serial) }
        }
    }

    companion object {
        const val PORT = 8787
        private val ADDRESS_CHARS = Regex("[a-fA-F0-9:.]+")
        private val tokenLock = Any()
        private val assignmentLock = Any()
    }
}
