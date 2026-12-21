package local.skylight.bridge

import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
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
                        BoardSlot.LEFT,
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
        val device = AttachedXiao(21, null, hasPermission = false)
        val inventory = mutableStateOf(UsbInventory(listOf(device)))
        var selected: BoardRowState? = null
        showBridge(inventory) { selected = it }

        compose.onNodeWithText("USB access needed").assertIsDisplayed()
        compose.onNodeWithText("Authorize USB").performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { assertEquals(device, selected?.device) }
        compose.onNodeWithText("Unavailable").assertIsDisplayed()
        compose.onNodeWithText("Connected").assertDoesNotExist()
    }

    @Test
    fun selectsAnUnassignedDeviceByItsUsbIdentity() {
        val device = AttachedXiao(8, "SPARE-XIAO")
        val inventory = mutableStateOf(UsbInventory(listOf(device, AttachedXiao(9, LEFT_SERIAL))))
        var selected: BoardRowState? = null
        showBridge(inventory) { selected = it }

        compose.onNodeWithText("Unassigned").assertIsDisplayed()
        compose.onNodeWithText("Assign role").performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { assertEquals(BoardRowState("SPARE-XIAO", device = device), selected) }
    }

    @Test
    fun unpluggingABoardKeepsItsAssignmentAndShowsItAsUnavailable() {
        val inventory = mutableStateOf(UsbInventory(listOf(AttachedXiao(4, LEFT_SERIAL))))
        showBridge(inventory)
        compose.onNodeWithText("Connected").assertIsDisplayed()

        compose.runOnIdle { inventory.value = UsbInventory(emptyList()) }

        compose.onNodeWithText(LEFT_SERIAL).assertIsDisplayed()
        compose.onNodeWithText("Unavailable").assertIsDisplayed()
        compose.onNodeWithText("Connected").assertDoesNotExist()
        compose.onNodeWithText("Saved assignments").assertIsDisplayed()

        compose.runOnIdle { inventory.value = UsbInventory(listOf(AttachedXiao(5, LEFT_SERIAL))) }
        compose.onNodeWithText("Connected").assertIsDisplayed()
        compose.onNodeWithText("Left skylight").assertIsDisplayed()
    }

    private fun showBridge(inventory: State<UsbInventory>, onManage: (BoardRowState) -> Unit = {}) {
        compose.setContent {
            val usb = inventory.value
            SkylightTheme {
                BridgeScreen(
                    state = BridgeUiState(
                        boards = usb.rows(mapOf(BoardSlot.LEFT to LEFT_SERIAL))
                    ),
                    onManage = onManage,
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
