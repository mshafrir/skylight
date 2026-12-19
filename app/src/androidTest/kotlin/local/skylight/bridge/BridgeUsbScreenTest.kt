package local.skylight.bridge

import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BridgeUsbScreenTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun showsTheReportedRailVersionAndBuildTimestamp() {
        compose.setContent {
            SkylightTheme {
                BridgePopup(
                    BridgeDialog.Firmware(
                        Side.LEFT,
                        FirmwareVersion("2.22.1", "Dec  8 2026 13:42:10")
                    ),
                    onDismiss = {},
                    onCopy = {},
                    onRotate = {}
                )
            }
        }

        compose.onNodeWithText("LEFT firmware").assertIsDisplayed()
        compose.onNodeWithText("RAIL version 2.22.1").assertIsDisplayed()
        compose.onNodeWithText("Build timestamp Dec  8 2026 13:42:10").assertIsDisplayed()
    }

    @Test
    fun explainsHowToAuthorizeAnUnidentifiedBoard() {
        val inventory = mutableStateOf(UsbInventory(emptyList(), permissionRequired = true))
        showBridge(inventory)

        compose.onNodeWithText("A XIAO needs USB access.", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Assign USB or Manage USB", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Unavailable").assertIsDisplayed()
        compose.onNodeWithText("Connected").assertDoesNotExist()
    }

    @Test
    fun unpluggingABoardKeepsItsAssignmentAndShowsItAsUnavailable() {
        val inventory = mutableStateOf(UsbInventory(listOf(LEFT_SERIAL)))
        showBridge(inventory)
        compose.onNodeWithText("Connected").assertIsDisplayed()

        compose.runOnIdle { inventory.value = UsbInventory(emptyList()) }

        compose.onNodeWithText(LEFT_SERIAL).assertIsDisplayed()
        compose.onNodeWithText("Unavailable").assertIsDisplayed()
        compose.onNodeWithText("Connected").assertDoesNotExist()
        compose.onNodeWithText("A XIAO needs USB access.", substring = true).assertDoesNotExist()

        compose.runOnIdle { inventory.value = UsbInventory(listOf(LEFT_SERIAL)) }
        compose.onNodeWithText("Connected").assertIsDisplayed()
    }

    private fun showBridge(inventory: State<UsbInventory>) {
        compose.setContent {
            val usb = inventory.value
            SkylightTheme {
                BridgeScreen(
                    state = BridgeUiState(
                        boards = usb.rows { side -> LEFT_SERIAL.takeIf { side == Side.LEFT } },
                        usbPermissionRequired = usb.permissionRequired
                    ),
                    onManage = {},
                    onToken = {},
                    onEvents = {},
                    onToggle = {},
                    onToggleBoot = {}
                )
            }
        }
    }

    private companion object {
        const val LEFT_SERIAL = "TEST-LEFT"
    }
}
