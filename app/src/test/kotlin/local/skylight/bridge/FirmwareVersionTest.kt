package local.skylight.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FirmwareVersionTest {
    @Test
    fun readsRailVersionAndBuildTimeFromTheVersionReply() {
        val response = "RAILtest> {{(getVersion)}{App:2.22.1}{RAIL:2.22.1}" +
            "{Multiprotocol:False}{Built:Dec  8 2026 13:42:10}}"

        assertEquals(
            FirmwareVersion("2.22.1", "Dec  8 2026 13:42:10"),
            decodeFirmwareVersion(response)
        )
    }

    @Test
    fun retainsTheRailVersionWhenTheBuildTimeIsMissing() {
        assertEquals(
            FirmwareVersion("2.22.1", null),
            decodeFirmwareVersion("{{(getVersion)}{App:2.22.1}{RAIL:2.22.1}}")
        )
    }

    @Test
    fun ignoresOtherCommandsAndIncompleteReplies() {
        assertNull(decodeFirmwareVersion("{{(status)}{RAIL:2.22.1}}"))
        assertNull(decodeFirmwareVersion("{{(getVersion)}{RAIL:2.22.1}"))
        assertNull(decodeFirmwareVersion("{{(getVersion)}{error:Unknown command}}"))
    }
}
