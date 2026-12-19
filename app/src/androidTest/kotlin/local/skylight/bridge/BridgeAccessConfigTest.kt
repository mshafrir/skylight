package local.skylight.bridge

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.net.InetAddress
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BridgeAccessConfigTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val preferencesName = "test-bridge-access-${UUID.randomUUID()}"
    private val context = object : ContextWrapper(app) {
        override fun getSharedPreferences(name: String, mode: Int) =
            app.getSharedPreferences(preferencesName, mode)
    }

    @After
    fun deleteTestPreferences() {
        app.deleteSharedPreferences(preferencesName)
    }

    @Test
    fun validatesAndPersistsTheTrustedClient() {
        val config = BridgeConfig(context)
        config.restrictClient("192.0.2.10")
        assertEquals("192.0.2.10", BridgeConfig(context).trustedClient?.hostAddress)

        for (invalid in listOf(
            "",
            "ha.local",
            "127.1",
            "256.0.0.1",
            "192.0.2.10/24",
            ":::",
            "fe80::1%eth0"
        )) {
            assertThrows(IllegalArgumentException::class.java) { config.restrictClient(invalid) }
            assertEquals("192.0.2.10", config.trustedClient?.hostAddress)
        }

        config.restrictClient("2001:db8::10")
        assertEquals(InetAddress.getByName("2001:db8::10"), BridgeConfig(context).trustedClient)
        config.restrictClient("::ffff:192.0.2.10")
        assertEquals("192.0.2.10", BridgeConfig(context).trustedClient?.hostAddress)
        config.restrictClient(null)
        assertEquals(null, BridgeConfig(context).trustedClient)
    }

    @Test
    fun rotationReplacesThePersistedToken() {
        val config = BridgeConfig(context)
        val original = config.token()
        val rotated = config.rotateToken()

        assertNotEquals(original, rotated)
        assertEquals(rotated, BridgeConfig(context).token())
    }
}
