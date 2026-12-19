package local.skylight.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class BridgeProtocolTest {
    @Test
    fun readsStatusWithExtraFieldsAndLegacyPrimitiveStrings() {
        val line = """
            {
                "event": "velux_status",
                "device": "skylight",
                "action": "status",
                "position": "37",
                "paired": "TRUE",
                "diagnostic": {"firmware": "fixture"}
            }
        """.trimIndent()
        assertEquals(
            SkylightReply("velux_status", "skylight", "status", 37, true),
            decodeSkylightReply(line, "status")
        )
        assertNull(decodeSkylightReply(line, "close"))
    }

    @Test
    fun ignoresMalformedAndIncompleteResponses() {
        assertNull(decodeSkylightReply("""{"event":""", "status"))
        assertNull(
            decodeSkylightReply(
                """{"event":"velux_status","device":"skylight","action":"status","paired":true}""",
                "status"
            )
        )
    }

    @Test
    fun reportsBoardRejection() {
        val failure = assertThrows(BridgeHttp.Failure::class.java) {
            decodeSkylightReply("""{"event":"velux_error"}""", "status")
        }
        assertEquals(502, failure.status)
        assertEquals("board_rejected_command", failure.code)
    }
}
