package local.skylight.bridge

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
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
        val saved = Side.entries.associateWith(config::serial)
        try {
            config.updateAssignments(
                mapOf(Side.LEFT to "STORED-LEFT", Side.RIGHT to "STORED-RIGHT")
            )
            repeat(2) {
                ActivityScenario.launch(MainActivity::class.java).use {
                    compose.onNodeWithText("STORED-LEFT").assertIsDisplayed()
                    compose.onNodeWithText("STORED-RIGHT").assertIsDisplayed()
                }
            }
        } finally {
            config.updateAssignments(saved)
        }
    }
}
