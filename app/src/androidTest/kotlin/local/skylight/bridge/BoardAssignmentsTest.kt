package local.skylight.bridge

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BoardAssignmentsTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    @Test
    fun assignmentsAppearAfterTheActivityIsClosedAndRelaunched() {
        val config = BridgeConfig(ApplicationProvider.getApplicationContext())
        val saved = BoardSlot.entries.associateWith(config::serial)
        try {
            config.updateAssignments(
                mapOf(
                    BoardSlot.LEFT to "STORED-LEFT",
                    BoardSlot.RIGHT to "STORED-RIGHT",
                    BoardSlot.PRINTER to "STORED-PRINTER"
                )
            )
            repeat(2) {
                ActivityScenario.launch(MainActivity::class.java).use {
                    compose.onNodeWithText("STORED-LEFT").assertIsDisplayed()
                    compose.onNodeWithText("STORED-RIGHT").assertIsDisplayed()
                    compose.onNodeWithText("STORED-PRINTER").performScrollTo().assertIsDisplayed()
                }
            }
        } finally {
            config.updateAssignments(saved)
        }
    }

    @Test
    fun movingABoardToAnOccupiedRoleRequiresTheExpectedSerialAndClearsItsOldRole() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val config = BridgeConfig(context)
        val saved = config.assignments()
        try {
            config.updateAssignments(
                mapOf(
                    BoardSlot.LEFT to "MOVE",
                    BoardSlot.RIGHT to "REPLACE",
                    BoardSlot.PRINTER to "KEEP"
                )
            )
            assertThrows(IllegalArgumentException::class.java) {
                config.setRole("MOVE", BoardSlot.RIGHT, "STALE")
            }
            assertEquals("MOVE", config.serial(BoardSlot.LEFT))
            assertEquals("REPLACE", config.serial(BoardSlot.RIGHT))

            config.setRole("MOVE", BoardSlot.RIGHT, "REPLACE")
            val reloaded = BridgeConfig(context)
            assertNull(reloaded.serial(BoardSlot.LEFT))
            assertEquals("MOVE", reloaded.serial(BoardSlot.RIGHT))
            assertEquals("KEEP", reloaded.serial(BoardSlot.PRINTER))

            reloaded.setRole("MOVE", null)
            assertNull(config.serial(BoardSlot.RIGHT))
        } finally {
            config.updateAssignments(saved)
        }
    }
}
