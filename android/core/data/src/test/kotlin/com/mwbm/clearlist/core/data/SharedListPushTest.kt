package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.DeepLink
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.OutgoingShare
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.test.runTest
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * A bill alert (holiday plan M7 §4.1, §4.3, §8.3): FCM's `data: {listID, billID}` names the bill, and a tap opens the list
 * with the bill to open on it, as iOS stores `clearlist.openBillID` before `clearlist.openListID` (ClearlistApp.swift:45-56).
 */
class SharedListPushTest {
    private val list = UUID.fromString("11111111-1111-4111-8111-111111111111")
    private val bill = UUID.fromString("22222222-2222-4222-8222-2222222222b1")

    @Test
    fun `bill alerts open the bill`() =
        runTest {
            val data = mapOf("listID" to list.toString(), "billID" to bill.toString().uppercase())
            assertEquals(
                SharedListPush("🍽️ Dinner", "Sam scanned a receipt — pick what you had", list, bill),
                SharedListPush.of(data, "🍽️ Dinner", "Sam scanned a receipt — pick what you had"),
            )
            // Other kinds name no bill; a bill that isn't an id, or without its list, is none.
            assertNull(SharedListPush.of(mapOf("listID" to list.toString()), "🛒 Groceries", "Jo collected 3 items")?.billId)
            assertNull(SharedListPush.of(mapOf("listID" to list.toString(), "billID" to "not-a-bill"), "t", "b")?.billId)
            assertNull(SharedListPush.of(mapOf("billID" to bill.toString()), "t", "b")?.billId)

            // A notification FCM showed in the background opens the app with its data as extras: the list, with its bill.
            val link = "clearlist://list?id=${list.toString().uppercase()}&bill=${bill.toString().lowercase()}"
            assertEquals(link, SharedListPush.openLink(data + ("google.message_id" to "0:1")))
            assertEquals(link, SharedListPush.link(list, bill))
            assertEquals("clearlist://list?id=${list.toString().uppercase()}", SharedListPush.link(list, null))
            assertEquals(DeepLink.OpenList(list.toString().uppercase(), bill.toString()), DeepLink.parse(link))
            assertEquals(
                DeepLink.OpenList(list.toString().uppercase(), null),
                DeepLink.parse("clearlist://list?id=${list.toString().uppercase()}&bill=x"),
            )

            // Opening it stores the bill for the list's screen, then asks Home for the list.
            val settings = InMemoryAppSettings()
            val offline = HttpTransport { _, _ -> throw IllegalStateException("no network in this test") }
            val auth =
                AuthClient(
                    SupabaseConfig("https://example.invalid", "anon"),
                    offline,
                    InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, "USER-A")),
                    backgroundScope,
                )
            val engine = SharedListSyncEngine(auth, FakeBackend(), InMemoryStore(), InMemoryPreferenceStore(), backgroundScope)
            val router = AppLinkRouter(settings, OutgoingShare(), InviteRedemption(auth, settings, engine, backgroundScope))
            router.open(link)
            assertEquals(bill.toString(), settings[AppSetting.OPEN_BILL_ID])
            assertEquals(list.toString().uppercase(), settings[AppSetting.OPEN_LIST_ID])
            // A plain list's link leaves the bill alone.
            settings.set(AppSetting.OPEN_BILL_ID, "")
            router.open(SharedListPush.link(list, null))
            assertEquals("", settings[AppSetting.OPEN_BILL_ID])
        }

    /** The pick banners dismissed on this device, by bill (iOS `BillBannerStore`, ViewsBillsListView.swift:218-230). */
    @Test
    fun `dismissed bill banners are kept by id, the newest few hundred`() =
        runTest {
            val settings = InMemoryAppSettings()
            assertEquals(emptySet(), BillBannerStore.dismissed(settings))
            BillBannerStore.save(settings, setOf(bill, list))
            assertEquals(setOf(bill, list), BillBannerStore.dismissed(settings))
            assertEquals("$list,$bill", settings[AppSetting.DISMISSED_BILL_BANNERS])
            assertEquals(setOf(bill), BillBannerStore.decode("not-an-id, ${bill.toString().uppercase()}"))
            val many = (0 until 400).map { UUID(0, it.toLong()) }.toSet()
            assertEquals(BillBannerStore.LIMIT, BillBannerStore.decode(BillBannerStore.encode(many)).size)
            assertEquals(UUID(0, 399), BillBannerStore.decode(BillBannerStore.encode(many)).last())
        }

    /**
     * Approvals (docs/groups/DESIGN.md D33, lead decision P6): the "pending" alert to admins and the "reviewed" alert to whoever
     * ticked arrive as the same shared-list push as any other kind, whatever its kind, with the list named, whether FCM shows it or
     * a sealed one is opened here. A tap opens the list.
     */
    @Test
    fun `approval alerts are ordinary list pushes that open the list`() {
        val data = mapOf("listID" to list.toString())
        for ((title, body) in listOf(
            "🧹 Chores" to "Alex ticked Take out the bins. Tap to approve.",
            "🧹 Chores" to "Sam approved your tick",
        )) {
            val push = SharedListPush.of(data, title, body)
            assertEquals(SharedListPush(title, body, list), push)
        }
        assertEquals(
            "clearlist://list?id=$list",
            SharedListPush.openLink(data + ("google.message_id" to "0:1")),
        )
    }
}
