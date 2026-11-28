package com.mwbm.clearlist.feature.bills

import com.mwbm.clearlist.core.data.BillSyncError
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/** iOS `BillEditorFormTests.refusalsReachTheScreensOfTheirListAndBill` (`BillSyncError.concerns(listID:billID:)`). */
class BillScreensPortTest {
    @Test
    fun `refusals reach the screens of their list and bill`() {
        val list = UUID.randomUUID()
        val bill = UUID.randomUUID()
        val forBill = BillSyncError(listId = list, billId = bill, message = "x")
        val forList = BillSyncError(listId = list, billId = null, message = "y")
        assertTrue(forBill.concerns(listId = list, billId = bill) && forBill.concerns(listId = list, billId = null))
        assertFalse("another bill's claim screen", forBill.concerns(listId = list, billId = UUID.randomUUID()))
        assertTrue(forList.concerns(listId = list, billId = bill) && forList.concerns(listId = list, billId = null))
        assertFalse(
            "personal bills have none",
            forBill.concerns(listId = UUID.randomUUID(), billId = bill) || forBill.concerns(listId = null, billId = null),
        )
    }
}
