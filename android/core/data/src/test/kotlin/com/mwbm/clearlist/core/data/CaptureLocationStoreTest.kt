package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.PlaceMatch
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

/** iOS `WhenWhereTests`: the month a photo's position is kept holds with no other photo taken. */
class CaptureLocationStoreTest {
    @Test
    fun `an old capture place goes on reading and at launch`() {
        val prefs = InMemoryPreferenceStore()
        val store = CaptureLocationStore(prefs, "a")
        val item = UUID.randomUUID()
        val then = Instant.ofEpochSecond(1_800_000_000)
        val later = then.plusSeconds(31 * 86_400L)
        store.add(
            CaptureLocationStore.Record("c1", item.toString(), PlaceMatch.Fix(54.5, -3.2, 8.0, 0), then.epochSecond),
            then,
        )
        assertNotNull(store.record("c1", then))
        assertNull(store.record("c1", later))
        assertNull(store.forItem(item, later))
        CaptureLocationStore.prune(prefs, later)
        assertEquals(emptySet<String>(), prefs.keys("clearlist.capturePlaces."))
    }
}
