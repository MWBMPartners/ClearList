package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.DeepLink
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.OutgoingShare
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A link that would write produces a pending action and writes nothing until Confirm. Cancel writes nothing.
 * Malformed and unknown links are rejected. The AI & Automation switches do not skip the sheet.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LinkWriteGateTest {
    private val settings = InMemoryAppSettings()
    private val outgoing = OutgoingShare()
    private val backend = FakeBackend()
    private val imported = mutableListOf<DeepLink>()
    private val shortcuts = mutableListOf<DeepLink.Shortcut>()
    private val imports =
        object : LinkedItemImports {
            override suspend fun addItems(link: DeepLink.AddItems) {
                imported += link
            }

            override suspend fun importRecipe(link: DeepLink.Recipe) {
                imported += link
            }
        }

    private fun TestScope.router(
        signedIn: Boolean,
        names: LinkListNames = LinkListNames.UNKNOWN,
        prompts: MutableList<String> = mutableListOf(),
    ): AppLinkRouter {
        val offline = HttpTransport { _, _ -> throw IllegalStateException("no network in this test") }
        val session = if (signedIn) SupabaseSession("jwt", "r", 4_102_444_800, "USER-A") else null
        val auth = AuthClient(SupabaseConfig("https://example.invalid", "anon"), offline, InMemorySessionStore(session), backgroundScope)
        val engine = SharedListSyncEngine(auth, backend, InMemoryStore(), InMemoryPreferenceStore(), backgroundScope)
        val gate =
            DisplayNameGate { join ->
                prompts += "prompt"
                join()
            }
        val invites = InviteRedemption(auth, settings, engine, backgroundScope, gate)
        return AppLinkRouter(settings, outgoing, invites, imports, names) { shortcuts += it }
    }

    @Test
    fun `the sheet says what will happen`() {
        assertEquals("Add 12 items to Groceries", LinkConfirmationCopy.addItems(12, "Groceries", null))
        assertEquals("Add 1 item to Groceries", LinkConfirmationCopy.addItems(1, "Groceries", null))
        assertEquals("Add 12 items from Pancakes to Groceries", LinkConfirmationCopy.addItems(12, "Groceries", "Pancakes"))
        assertEquals("Add 2 items to this list", LinkConfirmationCopy.addItems(2, null, null))
        assertEquals("Join list Holiday shared by Sam", LinkConfirmationCopy.join("Holiday", "Sam"))
        assertEquals("Join list Holiday", LinkConfirmationCopy.join("Holiday", null))
        assertEquals("Join this shared list", LinkConfirmationCopy.join())
        assertEquals("Import this shared recipe", LinkConfirmationCopy.recipe())
        assertEquals("Run the Start Shopping shortcut", LinkConfirmationCopy.shortcut("Start Shopping"))
        assertEquals("Confirm", LinkConfirmationCopy.CONFIRM)
        assertEquals("Cancel", LinkConfirmationCopy.CANCEL)
    }

    @Test
    fun `each write is pending, cancel writes nothing, and confirm writes once`() =
        runTest {
            val router = router(signedIn = true, names = LinkListNames { if (it == "L1") "Groceries" else null })
            val items = (1..12).joinToString(",") { "Item$it" }
            val cases =
                listOf(
                    "clearlist://joinList?token=abc" to "Join this shared list",
                    "https://clearl1st.mwbm.io/join?token=abc" to "Join this shared list",
                    "clearlist://addItems?listId=L1&items=$items" to "Add 12 items to Groceries",
                    "clearlist://recipe?code=XYZ" to "Import this shared recipe",
                    "clearlist://shortcut/StartShopping" to "Run the Start Shopping shortcut",
                )
            for ((link, summary) in cases) {
                router.open(link)
                assertEquals(summary, router.pending.value?.summary, link)
                assertTrue(imported.isEmpty(), link)
                assertTrue(shortcuts.isEmpty(), link)
                assertTrue(backend.calls.isEmpty(), link)
                router.cancel()
                assertNull(router.pending.value)
                assertTrue(imported.isEmpty(), link)
                assertTrue(shortcuts.isEmpty(), link)
                assertTrue(backend.calls.isEmpty(), link)
            }
            router.open("clearlist://addItems?listId=L1&items=Milk,Eggs")
            router.confirm()
            assertEquals(listOf<DeepLink>(DeepLink.AddItems("L1", listOf("Milk", "Eggs"), null)), imported)
            router.open("clearlist://recipe?code=XYZ")
            router.confirm()
            assertEquals(2, imported.size)
            router.open("clearlist://shortcut/ReadGroceryList")
            router.confirm()
            assertEquals(listOf(DeepLink.Shortcut("ReadGroceryList", emptyMap())), shortcuts)
        }

    @Test
    fun `confirmation is required whether or not AI and Automation is on`() =
        runTest {
            val router = router(signedIn = true)
            settings.set(AppSetting.AI_ENABLED, false)
            router.open("clearlist://shortcut/AddToGroceryList?itemNames=milk")
            val off = router.pending.value
            assertIs<PendingLinkAction.Shortcut>(off)
            assertTrue(shortcuts.isEmpty())
            router.cancel()
            settings.set(AppSetting.AI_ENABLED, true)
            settings.set(AppSetting.AI_ADDING_ITEMS, true)
            router.open("clearlist://shortcut/AddToGroceryList?itemNames=milk")
            assertEquals(off, router.pending.value)
            assertTrue(shortcuts.isEmpty())
            router.confirm()
            assertEquals(1, shortcuts.size)
        }

    @Test
    fun `the name prompt is not the confirmation`() =
        runTest {
            val prompts = mutableListOf<String>()
            val router = router(signedIn = true, prompts = prompts)
            router.open("clearlist://joinList?token=t1")
            assertTrue(prompts.isEmpty())
            assertTrue(backend.calls.isEmpty())
            router.confirm()
            runCurrent()
            assertEquals(listOf("prompt"), prompts)
        }

    @Test
    fun `a list link is navigation and a browser shortcut is rejected`() =
        runTest {
            val router = router(signedIn = false)
            assertIs<LinkDecision.OpenList>(LinkIntake.decide("clearlist://list?id=ABC"))
            router.open("clearlist://list?id=ABC")
            assertNull(router.pending.value)
            assertEquals("ABC", settings[AppSetting.OPEN_LIST_ID])
            assertNull(LinkIntake.decide("clearlist://shortcut/StartShopping", fromBrowser = true))
            router.open("clearlist://shortcut/StartShopping", fromBrowser = true)
            assertNull(router.pending.value)
            assertTrue(shortcuts.isEmpty())
        }

    @Test
    fun `malformed and unknown links are rejected`() {
        val rejected =
            listOf(
                "clearlist://settings",
                "clearlist://shortcut/NotAnIntent",
                "clearlist://shortcut/AddToGroceryList",
                "clearlist://addItems?listId=",
                "clearlist://recipe?code=",
                "http://clearl1st.mwbm.io/join?token=abc",
                "http://Clearl1st.mwbm.io/join/extra?token=abc",
                "https://example.com/join?token=abc",
                "https://clearl1st.mwbm.io/get",
                "https://clearl1st.mwbm.io/lists?token=abc",
                "not a link",
                "",
            )
        for (link in rejected) {
            assertNull(LinkIntake.decide(link), link)
        }
        outgoing.suppress("abc123")
        assertNull(LinkIntake.decide("https://clearl1st.mwbm.io/join?token=abc123", isSuppressed = outgoing::isSuppressed))
    }

    @Test
    fun `a booking extra is navigation only when it is a lowercase id`() =
        runTest {
            val router = router(signedIn = true)
            val id = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"
            assertEquals(BookingIntake.Absent, LinkIntake.booking(null, present = false))
            assertEquals(BookingIntake.Rejected, LinkIntake.booking(null, present = true))
            assertEquals(BookingIntake.Rejected, LinkIntake.booking("../etc/passwd", present = true))
            assertEquals(BookingIntake.Rejected, LinkIntake.booking("not-a-uuid", present = true))
            assertEquals(BookingIntake.Rejected, LinkIntake.booking(id.uppercase(), present = true))
            assertEquals(BookingIntake.Open(id), LinkIntake.booking(id, present = true))
            assertEquals(id, router.receive(null, id, true, false, false))
            assertTrue(imported.isEmpty())
            assertNull(router.pending.value)
            assertNull(router.receive("clearlist://addItems?listId=L1&items=Milk", "nope", true, false, false))
            assertTrue(imported.isEmpty())
            assertIs<PendingLinkAction.AddItems>(router.pending.value)
            router.cancel()
            assertTrue(imported.isEmpty())
        }
}
