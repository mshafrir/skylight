package local.skylight.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class UsbInventoryTest {
    private val assignments = mapOf(BoardSlot.LEFT to "LEFT-XIAO", BoardSlot.RIGHT to "RIGHT-XIAO")

    @Test
    fun listsEveryUsbDeviceAndMatchesRolesBySerialRegardlessOfUsbOrder() {
        val right = AttachedXiao(1, "RIGHT-XIAO")
        val printer = AttachedXiao(2, "PRINTER-XIAO")
        val spare = AttachedXiao(3, "SPARE-XIAO")
        val left = AttachedXiao(4, "LEFT-XIAO")
        val inventory = UsbInventory(listOf(right, printer, spare, left))

        assertEquals(
            listOf(
                BoardRowState(right.serial, BoardSlot.RIGHT, right),
                BoardRowState(printer.serial, BoardSlot.PRINTER, printer),
                BoardRowState(spare.serial, device = spare),
                BoardRowState(left.serial, BoardSlot.LEFT, left)
            ),
            inventory.rows(assignments + (BoardSlot.PRINTER to "PRINTER-XIAO"))
        )
    }

    @Test
    fun duplicateSerialsAreVisibleButCannotTakeOnARole() {
        val left = AttachedXiao(1, "LEFT-XIAO")
        val right = AttachedXiao(2, "RIGHT-XIAO")
        val duplicate = AttachedXiao(3, "LEFT-XIAO")
        val rows = UsbInventory(listOf(left, right, duplicate)).rows(assignments)

        assertEquals(
            listOf(
                BoardRowState(left.serial, device = left, ambiguous = true),
                BoardRowState(right.serial, BoardSlot.RIGHT, right),
                BoardRowState(duplicate.serial, device = duplicate, ambiguous = true),
                BoardRowState(left.serial, BoardSlot.LEFT)
            ),
            rows
        )
        assertFalse(rows.first().canAssign)
    }

    @Test
    fun showsUnauthorizedAndUnidentifiedDevicesAlongsideASavedAssignment() {
        val unauthorized = AttachedXiao(5, null, hasPermission = false)
        val unidentified = AttachedXiao(6, null)
        val rows = UsbInventory(listOf(unauthorized, unidentified))
            .rows(mapOf(BoardSlot.LEFT to "LEFT-XIAO"))

        assertEquals(
            listOf(
                BoardRowState(device = unauthorized),
                BoardRowState(device = unidentified),
                BoardRowState("LEFT-XIAO", BoardSlot.LEFT)
            ),
            rows
        )
        assertFalse(rows[1].hasAction)
    }
}
