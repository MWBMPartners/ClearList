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
import kotlin.test.assertFalse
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
        return AppLinkRouter(settings, outgoing, invites, imports, names, shortcuts = { shortcuts += it })
    }

    private val groceries = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"
    private val pantry = "bbbbbbbb-cccc-4ddd-8eee-ffffffffffff"

    private suspend fun AppLinkRouter.confirmShown() {
        pending.value?.let { confirm(it) }
    }

    @Test
    fun `the sheet says what will happen`() {
        assertEquals("Add 12 items to \u201CGroceries\u201D", LinkConfirmationCopy.addItems(12, "Groceries", null))
        assertEquals("Add 1 item to \u201CGroceries\u201D", LinkConfirmationCopy.addItems(1, "Groceries", null))
        assertEquals(
            "Add 12 items from \u201CPancakes\u201D to \u201CGroceries\u201D",
            LinkConfirmationCopy.addItems(12, "Groceries", "Pancakes"),
        )
        assertEquals("Add 2 items to this list", LinkConfirmationCopy.addItems(2, null, null))
        assertEquals("Join this shared list", LinkConfirmationCopy.JOIN)
        assertEquals("Export your analytics data", LinkConfirmationCopy.EXPORT)
        assertEquals("Import this shared recipe", LinkConfirmationCopy.recipe("XYZ"))
        assertEquals("Import a recipe from \u201Crecipes.example\u201D", LinkConfirmationCopy.recipe("https://recipes.example/pancakes"))
        assertEquals("Run the \u201CStart Shopping\u201D shortcut", LinkConfirmationCopy.shortcut("Start Shopping"))
        assertEquals("Cancel", LinkConfirmationCopy.CANCEL)
        assertEquals("Join", LinkConfirmationCopy.button(PendingLinkAction.Join("t", LinkConfirmationCopy.JOIN)))
        assertEquals(
            "Add 1 item",
            LinkConfirmationCopy.button(PendingLinkAction.AddItems(DeepLink.AddItems(groceries, listOf("Milk"), null), "s")),
        )
        assertEquals(
            "Add 12 items",
            LinkConfirmationCopy.button(
                PendingLinkAction.AddItems(DeepLink.AddItems(groceries, List(12) { "Item$it" }, null), "s"),
            ),
        )
        assertEquals("Import recipe", LinkConfirmationCopy.button(PendingLinkAction.Recipe(DeepLink.Recipe("c"), "s")))
        assertEquals(
            "Run shortcut",
            LinkConfirmationCopy.button(PendingLinkAction.Shortcut(DeepLink.Shortcut("StartShopping", emptyMap()), "s")),
        )
        assertEquals(
            "Export",
            LinkConfirmationCopy.button(PendingLinkAction.Shortcut(DeepLink.Shortcut("GetFullAnalyticsExport", emptyMap()), "s")),
        )
    }

    @Test
    fun `untrusted sheet text is one quoted line`() {
        assertEquals("Add 1 item to \u201CMilk Buy gold\u201D", LinkConfirmationCopy.addItems(1, "Milk\nBuy gold", null))
        assertEquals("\u201CHello\u201D", LinkConfirmationCopy.quote("Hello\u202E"))
        assertEquals("\u201CAB\u201D", LinkConfirmationCopy.quote("A\u202EB"))
        assertEquals("\u201CHello\u201D", LinkConfirmationCopy.quote("Hello\u2066"))
        assertEquals("\u201CAB\u201D", LinkConfirmationCopy.quote("A\u200BB"))
        assertEquals("\u201CAB\u201D", LinkConfirmationCopy.quote("A\u200CB"))
        assertEquals("\u201CAB\u201D", LinkConfirmationCopy.quote("A\uFEFFB"))
        assertEquals("\u201CAB\u201D", LinkConfirmationCopy.quote("A\u200DB"))
        val family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67"
        assertEquals("\u201C$family\u201D", LinkConfirmationCopy.quote(family))
        val quoted = checkNotNull(LinkConfirmationCopy.quote("a".repeat(80)))
        assertTrue(quoted.endsWith("…\u201D"))
        assertEquals(LinkConfirmationCopy.QUOTED_LIMIT + 2, quoted.length)
        assertFalse(quoted.contains('\n'))
    }

    @Test
    fun `each write is pending, cancel writes nothing, and confirm writes once`() =
        runTest {
            val router = router(signedIn = true, names = LinkListNames { if (it == groceries) "Groceries" else null })
            val items = (1..12).joinToString(",") { "Item$it" }
            val cases =
                listOf(
                    "clearlist://joinList?token=abc" to "Join this shared list",
                    "https://clearl1st.mwbm.io/join?token=abc" to "Join this shared list",
                    "clearlist://addItems?listId=$groceries&items=$items" to "Add 12 items to \u201CGroceries\u201D",
                    "clearlist://recipe?code=XYZ" to "Import this shared recipe",
                    "clearlist://shortcut/AddToGroceryList?itemNames=milk" to
                        "Run the \u201CAdd to Grocery List\u201D shortcut with 1 item",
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
            router.open("clearlist://addItems?listId=$groceries&items=Milk,Eggs")
            router.confirmShown()
            assertEquals(listOf<DeepLink>(DeepLink.AddItems(groceries, listOf("Milk", "Eggs"), null)), imported)
            assertEquals(groceries, settings[AppSetting.OPEN_LIST_ID])
            router.open("clearlist://recipe?code=XYZ")
            router.confirmShown()
            assertEquals(2, imported.size)
            router.open("clearlist://shortcut/AddToGroceryList?itemNames=milk")
            router.confirmShown()
            assertEquals(listOf(DeepLink.Shortcut("AddToGroceryList", mapOf("itemNames" to "milk"))), shortcuts)
            router.open("clearlist://shortcut/ReadGroceryList")
            assertNull(router.pending.value)
            assertEquals(listOf(DeepLink.Shortcut("ReadGroceryList", emptyMap())), shortcuts.drop(1))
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
            router.confirmShown()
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
            router.confirmShown()
            runCurrent()
            assertEquals(listOf("prompt"), prompts)
        }

    @Test
    fun `a list link is navigation and a browser shortcut is rejected`() =
        runTest {
            val router = router(signedIn = false)
            assertIs<LinkDecision.OpenList>(LinkIntake.decide("clearlist://list?id=$groceries"))
            val upper = LinkIntake.decide("clearlist://list?id=${groceries.uppercase()}")
            assertEquals(groceries, (upper as LinkDecision.OpenList).link.listId)
            val added = LinkIntake.decide("clearlist://addItems?listId=${groceries.uppercase()}&items=Milk")
            val add = (added as LinkDecision.Pending).action as PendingLinkAction.AddItems
            assertEquals(groceries, add.link.listId)
            assertNull(LinkIntake.decide("clearlist://list?id=ABC"))
            router.open("clearlist://list?id=$groceries")
            assertNull(router.pending.value)
            assertEquals(groceries, settings[AppSetting.OPEN_LIST_ID])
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
                "clearlist://list?id=ABC",
                "clearlist://list?id=1-2-3-4-5",
                "clearlist://addItems?listId=L1&items=Milk",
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
            val router = router(signedIn = true, names = LinkListNames { "Groceries" })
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
            assertNull(router.receive("clearlist://addItems?listId=$groceries&items=Milk", "nope", true, false, false))
            assertTrue(imported.isEmpty())
            assertIs<PendingLinkAction.AddItems>(router.pending.value)
            router.cancel()
            assertTrue(imported.isEmpty())
        }

    @Test
    fun `an oversized add-items link is refused whole`() {
        val many = (1..101).joinToString(",") { "Item$it" }
        assertNull(LinkIntake.decide("clearlist://addItems?listId=$groceries&items=$many"))
        val long = "a".repeat(LinkConfirmationCopy.MAX_ITEM_LENGTH + 1)
        assertNull(LinkIntake.decide("clearlist://addItems?listId=$groceries&items=$long"))
        val kept = "a".repeat(LinkConfirmationCopy.MAX_ITEM_LENGTH)
        assertIs<LinkDecision.Pending>(LinkIntake.decide("clearlist://addItems?listId=$groceries&items=$kept"))
    }

    @Test
    fun `a second add-items link replaces the first and the old confirm writes nothing`() =
        runTest {
            val router = router(signedIn = true, names = LinkListNames { if (it == groceries) "Groceries" else "Pantry" })
            router.open("clearlist://addItems?listId=$groceries&items=Milk")
            val milk = checkNotNull(router.pending.value)
            assertEquals("Add 1 item to \u201CGroceries\u201D", milk.summary)
            router.open("clearlist://addItems?listId=$pantry&items=A,B")
            val second = checkNotNull(router.pending.value)
            assertEquals("Add 2 items to \u201CPantry\u201D", second.summary)
            assertFalse(router.confirm(milk))
            assertTrue(imported.isEmpty())
            assertEquals(second, router.pending.value)
            assertTrue(router.confirm(second))
            assertEquals(listOf<DeepLink>(DeepLink.AddItems(pantry, listOf("A", "B"), null)), imported)
            assertEquals(pantry, settings[AppSetting.OPEN_LIST_ID])
        }

    @Test
    fun `opening a list clears a pending write and background drops the sheet`() =
        runTest {
            val router = router(signedIn = true, names = LinkListNames { "Groceries" })
            router.open("clearlist://addItems?listId=$groceries&items=Milk")
            router.open("clearlist://list?id=$pantry")
            assertNull(router.pending.value)
            assertEquals(pantry, settings[AppSetting.OPEN_LIST_ID])
            assertTrue(imported.isEmpty())
            router.open("clearlist://joinList?token=t9")
            assertEquals("t9", settings[AppSetting.PENDING_INVITE_TOKEN])
            router.open("clearlist://list?id=$pantry")
            assertNull(router.pending.value)
            assertEquals("t9", settings[AppSetting.PENDING_INVITE_TOKEN])
            router.abandon()
            assertNull(router.pending.value)
            assertEquals("t9", settings[AppSetting.PENDING_INVITE_TOKEN])
            router.presentStoredInvite()
            assertEquals("t9", (router.pending.value as PendingLinkAction.Join).token)
            assertTrue(backend.calls.isEmpty())
        }

    @Test
    fun `a missing list is a notice and cancel writes no list data`() =
        runTest {
            val router = router(signedIn = true)
            router.open("clearlist://joinList?token=t1")
            assertEquals("t1", settings[AppSetting.PENDING_INVITE_TOKEN])
            router.cancel()
            assertEquals("", settings[AppSetting.PENDING_INVITE_TOKEN])
            assertTrue(backend.calls.isEmpty())
            router.open("clearlist://addItems?listId=$groceries&items=Milk")
            assertNull(router.pending.value)
            assertEquals(LinkWriteNotice.LIST_MISSING, router.linkNotice.value)
            assertTrue(imported.isEmpty())
            assertEquals("", settings[AppSetting.OPEN_LIST_ID])
        }

    @Test
    fun `a view-only list and a failed lookup add nothing, and an empty name still writes`() =
        runTest {
            val viewOnly =
                object : LinkListNames {
                    override suspend fun name(listId: String): String? = null

                    override suspend fun access(listId: String): ListAccess = ListAccess.ViewOnly
                }
            val viewing = router(signedIn = true, names = viewOnly)
            viewing.open("clearlist://addItems?listId=$groceries&items=Milk")
            assertNull(viewing.pending.value)
            assertEquals(LinkWriteNotice.VIEW_ONLY, viewing.linkNotice.value)
            assertTrue(imported.isEmpty())

            val failed =
                object : LinkListNames {
                    override suspend fun name(listId: String): String? = null

                    override suspend fun access(listId: String): ListAccess = ListAccess.Unavailable
                }
            val broken = router(signedIn = true, names = failed)
            broken.open("clearlist://addItems?listId=$groceries&items=Milk")
            assertNull(broken.pending.value)
            assertEquals(LinkWriteNotice.LOOKUP_FAILED, broken.linkNotice.value)
            assertTrue(imported.isEmpty())

            val blank =
                object : LinkListNames {
                    override suspend fun name(listId: String): String? = null

                    override suspend fun access(listId: String): ListAccess = ListAccess.Writable(null)
                }
            val unnamed = router(signedIn = true, names = blank)
            unnamed.open("clearlist://addItems?listId=$groceries&items=Milk")
            val shown = checkNotNull(unnamed.pending.value)
            assertEquals("Add 1 item to this list", shown.summary)
            assertTrue(unnamed.confirm(shown))
            assertEquals(listOf<DeepLink>(DeepLink.AddItems(groceries, listOf("Milk"), null)), imported)
        }

    @Test
    fun `a stored invite is offered again, replaced by a join, and dropped on cancel, expiry, or an account change`() =
        runTest {
            val router = router(signedIn = true, names = LinkListNames { "Groceries" })
            router.open("clearlist://joinList?token=first")
            router.open("clearlist://addItems?listId=$groceries&items=Milk")
            assertEquals("first", settings[AppSetting.PENDING_INVITE_TOKEN])
            assertEquals("Add 1 item to \u201CGroceries\u201D", router.pending.value?.summary)
            router.open("clearlist://joinList?token=second")
            assertEquals("second", settings[AppSetting.PENDING_INVITE_TOKEN])
            val shown = checkNotNull(router.pending.value)
            router.cancel()
            assertEquals("", settings[AppSetting.PENDING_INVITE_TOKEN])
            assertNull(router.pending.value)
            assertFalse(router.confirm(shown))
            router.open("clearlist://joinList?token=aged")
            settings.set(AppSetting.PENDING_INVITE_SAVED_AT, 1L)
            router.abandon()
            router.presentStoredInvite()
            assertNull(router.pending.value)
            assertEquals("", settings[AppSetting.PENDING_INVITE_TOKEN])
            router.open("clearlist://joinList?token=zero")
            settings.set(AppSetting.PENDING_INVITE_SAVED_AT, 0L)
            router.abandon()
            router.presentStoredInvite()
            assertNull(router.pending.value)
            assertEquals("", settings[AppSetting.PENDING_INVITE_TOKEN])
            router.open("clearlist://joinList?token=future")
            settings.set(AppSetting.PENDING_INVITE_SAVED_AT, 4_102_444_800L)
            router.abandon()
            router.presentStoredInvite()
            assertNull(router.pending.value)
            assertEquals("", settings[AppSetting.PENDING_INVITE_TOKEN])
            router.open("clearlist://joinList?token=kept")
            router.accountChanged()
            assertEquals("", settings[AppSetting.PENDING_INVITE_TOKEN])
            assertNull(router.pending.value)
            assertTrue(backend.calls.isEmpty())
        }

    @Test
    fun `the first account shown keeps a launching link, and a later account drops it`() =
        runTest {
            val router = router(signedIn = true, names = LinkListNames { "Groceries" })
            val guard = FirstLeaseGuard("guest") { router.accountChanged() }
            router.open("clearlist://addItems?listId=$groceries&items=Milk")
            guard.shown("user-a")
            assertEquals("Add 1 item to \u201CGroceries\u201D", router.pending.value?.summary)
            guard.shown("guest")
            router.open("clearlist://joinList?token=stay")
            guard.shown("user-b")
            assertEquals("stay", settings[AppSetting.PENDING_INVITE_TOKEN])
            guard.shown("user-c")
            assertEquals("", settings[AppSetting.PENDING_INVITE_TOKEN])
            assertNull(router.pending.value)
        }

    @Test
    fun `confirming twice writes once, and a booking extra clears the sheet`() =
        runTest {
            val router = router(signedIn = true, names = LinkListNames { "Groceries" })
            router.open("clearlist://addItems?listId=$groceries&items=Milk")
            val shown = checkNotNull(router.pending.value)
            assertTrue(router.confirm(shown))
            assertFalse(router.confirm(shown))
            assertEquals(1, imported.size)
            router.open("clearlist://addItems?listId=$groceries&items=Eggs")
            router.receive(null, groceries, true, false, false)
            assertNull(router.pending.value)
            assertEquals(1, imported.size)
        }

    @Test
    fun `export analytics waits for Export, and cancel opens nothing`() =
        runTest {
            val router = router(signedIn = true)
            router.open(AppIntent.GET_FULL_ANALYTICS_EXPORT.link())
            val shown = checkNotNull(router.pending.value)
            assertEquals("Export your analytics data", shown.summary)
            assertEquals("Export", LinkConfirmationCopy.button(shown))
            router.cancel()
            assertTrue(shortcuts.isEmpty())
            router.open(AppIntent.GET_FULL_ANALYTICS_EXPORT.link())
            router.confirmShown()
            assertEquals(1, shortcuts.size)
            router.open(AppIntent.READ_GROCERY_LIST.link())
            assertNull(router.pending.value)
            assertEquals(2, shortcuts.size)
        }

    @Test
    fun `an oversized link or shortcut is refused whole, including a long combining run`() {
        val many = (1..101).joinToString(",") { "Item$it" }
        assertNull(LinkIntake.decide("clearlist://addItems?listId=$groceries&items=$many"))
        assertNull(LinkIntake.decide("clearlist://shortcut/AddToGroceryList?itemNames=$many"))
        val atGraphemes = "a".repeat(LinkConfirmationCopy.MAX_ITEM_LENGTH)
        val overGraphemes = "a".repeat(LinkConfirmationCopy.MAX_ITEM_LENGTH + 1)
        assertNull(LinkIntake.decide("clearlist://addItems?listId=$groceries&items=$overGraphemes"))
        assertTrue(LinkConfirmationCopy.acceptableNames(listOf(atGraphemes)))
        assertFalse(LinkConfirmationCopy.acceptableNames(listOf(overGraphemes)))
        val atUnits = "a" + "\u0301".repeat(LinkConfirmationCopy.MAX_ITEM_UTF16 - 1)
        val zalgo = "a" + "\u0301".repeat(LinkConfirmationCopy.MAX_ITEM_UTF16)
        assertEquals(1, LinkConfirmationCopy.graphemeCount(atUnits))
        assertEquals(LinkConfirmationCopy.MAX_ITEM_UTF16, atUnits.length)
        assertTrue(LinkConfirmationCopy.acceptableNames(listOf(atUnits)))
        assertEquals(1, LinkConfirmationCopy.graphemeCount(zalgo))
        assertEquals(LinkConfirmationCopy.MAX_ITEM_UTF16 + 1, zalgo.length)
        assertFalse(LinkConfirmationCopy.acceptableNames(listOf(zalgo)))
        val atCount = List(LinkConfirmationCopy.MAX_LINK_ITEMS) { "a" }
        assertTrue(LinkConfirmationCopy.acceptableNames(atCount))
        assertFalse(LinkConfirmationCopy.acceptableNames(atCount + "a"))
        val atTotal = List(40) { "b".repeat(LinkConfirmationCopy.MAX_ITEM_LENGTH) }
        assertEquals(LinkConfirmationCopy.MAX_ITEMS_UTF16, atTotal.sumOf { it.length })
        assertTrue(LinkConfirmationCopy.acceptableNames(atTotal))
        val overTotal = atTotal + "b"
        assertTrue(overTotal.sumOf { it.length } > LinkConfirmationCopy.MAX_ITEMS_UTF16)
        assertFalse(LinkConfirmationCopy.acceptableNames(overTotal))
        val decision = LinkIntake.decide("clearlist://shortcut/AddToGroceryList?itemNames=milk,eggs")
        assertEquals(
            "Run the \u201CAdd to Grocery List\u201D shortcut with 2 items",
            (decision as LinkDecision.Pending).action.summary,
        )
    }

    @Test
    fun `a signed-out invite is dropped at startup when its time is missing or in the future`() =
        runTest {
            val router = router(signedIn = false)
            settings.set(AppSetting.PENDING_INVITE_TOKEN, "missing")
            settings.set(AppSetting.PENDING_INVITE_SAVED_AT, 0L)
            router.presentStoredInvite()
            assertEquals("", settings[AppSetting.PENDING_INVITE_TOKEN])
            assertNull(router.pending.value)
            settings.set(AppSetting.PENDING_INVITE_TOKEN, "later")
            settings.set(AppSetting.PENDING_INVITE_SAVED_AT, 4_102_444_800L)
            router.presentStoredInvite()
            assertEquals("", settings[AppSetting.PENDING_INVITE_TOKEN])
            assertNull(router.pending.value)
            assertTrue(backend.calls.isEmpty())
        }

    @Test
    fun `a new shortcut is confirmed unless it is marked read-only`() {
        val reads =
            setOf(
                AppIntent.READ_GROCERY_LIST,
                AppIntent.GROCERY_COUNT,
                AppIntent.GROCERY_SPENDING,
                AppIntent.START_SHOPPING,
                AppIntent.READ_LIST,
                AppIntent.GET_LIST_SUMMARY,
                AppIntent.GET_SPENDING_DATA,
                AppIntent.GET_ITEM_PRICE_HISTORY,
                AppIntent.GET_NUTRITION_PROFILE,
            )
        assertEquals(reads, AppIntent.entries.filter { !it.writes }.toSet())
        assertTrue(AppIntent.GET_FULL_ANALYTICS_EXPORT.writes)
        assertEquals(AppIntent.entries.toSet(), reads + AppIntent.entries.filter { it.writes }.toSet())
    }
}
