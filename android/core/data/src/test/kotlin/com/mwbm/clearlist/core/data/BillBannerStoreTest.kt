package com.mwbm.clearlist.core.data

import kotlinx.coroutines.test.runTest
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The pick banners dismissed (iOS `BillEditorFormTests.theBannerJustDismissedStaysDismissed`, N3): the newest 300 are kept, in order. */
class BillBannerStoreTest {
    @Test
    fun `the banner just dismissed stays dismissed`() =
        runTest {
            val settings = InMemoryAppSettings()
            repeat(BillBannerStore.LIMIT) { BillBannerStore.dismiss(settings, UUID.fromString("ffffffff-0000-4000-8000-%012d".format(it))) }
            val newest = UUID.fromString("00000000-0000-4000-8000-000000000001")
            BillBannerStore.dismiss(settings, newest)
            val ordered = BillBannerStore.decode(settings[AppSetting.DISMISSED_BILL_BANNERS]).toList()
            assertTrue(newest in BillBannerStore.dismissed(settings))
            assertEquals(BillBannerStore.LIMIT, ordered.size)
            assertEquals(newest, ordered.last())
            // The set form (older call sites) counts new ids as the newest too.
            val later = UUID.fromString("00000000-0000-4000-8000-000000000002")
            BillBannerStore.save(settings, BillBannerStore.dismissed(settings) + later)
            assertTrue(later in BillBannerStore.dismissed(settings) && newest in BillBannerStore.dismissed(settings))
            assertEquals(later, BillBannerStore.decode(settings[AppSetting.DISMISSED_BILL_BANNERS]).last())
        }

    @Test
    fun `dismissing one again moves it to the newest`() =
        runTest {
            val settings = InMemoryAppSettings()
            val a = UUID.randomUUID()
            val b = UUID.randomUUID()
            BillBannerStore.dismiss(settings, a)
            BillBannerStore.dismiss(settings, b)
            BillBannerStore.dismiss(settings, a)
            assertEquals(listOf(b, a), BillBannerStore.decode(settings[AppSetting.DISMISSED_BILL_BANNERS]).toList())
        }
}
