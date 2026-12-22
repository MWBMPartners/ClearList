package com.mwbm.clearlist.feature.trip

import com.mwbm.clearlist.core.featureslogic.TripAccess
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The cancel-by row offers no Add or Change on a view-only shared trip (iOS `CancelByButtonTests`). */
class CancelByButtonTest {
    @Test
    fun `only someone who may change the trip is offered the button`() {
        for (hasDate in listOf(false, true)) {
            for (role in listOf("viewer", "revoked", "something new", null)) {
                assertNull(role, cancelByButton(hasDate, TripAccess(true, role).canEdit))
            }
            val offered = if (hasDate) R.string.cancel_by_change else R.string.cancel_by_add
            for (access in listOf(
                TripAccess(false, null),
                TripAccess(true, "owner"),
                TripAccess(true, "editor"),
                TripAccess(true, "member"),
            )) {
                assertEquals(offered, cancelByButton(hasDate, access.canEdit))
            }
        }
    }
}
