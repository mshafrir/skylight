package local.skylight.bridge

import org.junit.Assert.assertEquals
import org.junit.Test

class UsbInventoryTest {
    private val assignments = mapOf(Side.LEFT to "LEFT-XIAO", Side.RIGHT to "RIGHT-XIAO")

    @Test
    fun matchesBothAssignedBoardsBySerialRegardlessOfUsbOrder() {
        val inventory = UsbInventory(listOf("RIGHT-XIAO", "SPARE-XIAO", "LEFT-XIAO"))

        assertEquals(
            listOf(
                BoardRowState(Side.LEFT, "LEFT-XIAO", connected = true),
                BoardRowState(Side.RIGHT, "RIGHT-XIAO", connected = true)
            ),
            inventory.rows(assignments::get)
        )
    }

    @Test
    fun treatsADuplicateSerialAsAmbiguousWithoutAffectingTheOtherSide() {
        val inventory = UsbInventory(listOf("LEFT-XIAO", "RIGHT-XIAO", "LEFT-XIAO"))

        assertEquals(
            listOf(
                BoardRowState(Side.LEFT, "LEFT-XIAO", connected = false),
                BoardRowState(Side.RIGHT, "RIGHT-XIAO", connected = true)
            ),
            inventory.rows(assignments::get)
        )
    }

    @Test
    fun neverSubstitutesAnUnassignedBoardForAMissingBoard() {
        val inventory = UsbInventory(listOf("SPARE-XIAO"))
        val leftOnly = mapOf(Side.LEFT to "LEFT-XIAO")

        assertEquals(
            listOf(BoardRowState(Side.LEFT, "LEFT-XIAO"), BoardRowState(Side.RIGHT)),
            inventory.rows(leftOnly::get)
        )
    }
}
