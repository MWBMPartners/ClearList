package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.data.SharedBillsTest.BillDevice
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.SAM
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.body
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.obj
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.stubReply
import com.mwbm.clearlist.core.featureslogic.PaymentProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Payment links (holiday plan M8, docs/plans/designs/M8-balances.md §5.1, §5.2; API_CONTRACT §1.8, §3.19): [PaymentLinksRepository]
 * over the scripted server ([BalancesServer]): co-members' handles by the RPC, in memory only, per list, for ten minutes; your own
 * handles by their own `clearlist_profiles` row. Ports of iOS `PaymentLinkTests`' service half
 * (ClearlistTests/PaymentLinkTests.swift), under the same names as sentences; its pure half is `:core:features-logic`'s
 * `PaymentLinkTest`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PaymentLinksRepositoryTest {
    private val alex = "00000000-0000-4000-8000-0000000000a1"

    private suspend fun TestScope.withDevice(
        balances: Boolean?,
        block: suspend (BillDevice) -> Unit,
    ) {
        val device = BillDevice(this)
        try {
            device.server.hasBalances = balances
            device.start()
            block(device)
        } finally {
            device.remove()
        }
    }

    private fun calls(device: BillDevice) = device.server.log.filter { it.path == "/rest/v1/rpc/clearlist_payment_links" }

    /** iOS PaymentLinkTests.coMembersLinksAreCachedPerListAndForgottenOnSignOut. */
    @Test
    fun `co-members' links are cached per list and forgotten on sign-out`() =
        runTest {
            withDevice(true) { device ->
                val clock = device.clock
                val links = PaymentLinksRepository(device.auth, device.rest, { device.bills.balancesAvailable.value }) { clock.now }
                val list = UUID.randomUUID()
                val other = UUID.randomUUID()
                device.server.paymentLinkRows =
                    listOf(
                        obj("user_id" to SAM.uppercase(), "monzo" to "sam-smith", "paypal" to null, "revolut" to "sam123"),
                        // Never a link from a bad handle.
                        obj("user_id" to alex, "monzo" to "Not a handle!", "paypal" to null, "revolut" to null),
                        obj("user_id" to device.me, "monzo" to null, "paypal" to "me1", "revolut" to null),
                    )
                val read = links.links(list)
                assertEquals(PaymentHandles(monzo = "sam-smith", revolut = "sam123"), read?.get(SAM))
                assertNull(read?.get(alex))
                assertEquals("me1", read?.get(device.me)?.paypal)
                assertEquals(listOf(PaymentProvider.MONZO, PaymentProvider.REVOLUT), read?.get(SAM)?.providers)
                assertTrue(
                    calls(device).size == 1 &&
                        body(calls(device)[0]) == obj("p_list" to list.toString()) &&
                        calls(device)[0].method == "POST",
                )
                // In memory, per list, for 10 minutes.
                links.links(list)
                assertEquals(1, calls(device).size)
                links.links(other)
                assertEquals(2, calls(device).size)
                clock.now = clock.now.plusSeconds(599)
                links.links(list)
                assertEquals(2, calls(device).size)
                clock.now = clock.now.plusSeconds(1)
                links.links(list)
                links.links(other)
                assertEquals(4, calls(device).size, "Both read again once ten minutes have passed")
                // Forgotten for a list the user is no longer on, and on sign-out or an account switch.
                links.forget(listOf(list))
                assertTrue(links.cachedLinks(list) == null && links.cachedLinks(other) != null)
                links.resetForAccountTransition()
                assertNull(links.cachedLinks(other))
                // Off the list (403 42501): none for that list.
                device.server.role = "revoked"
                val refused = links.links(list)
                assertTrue(refused == null && links.cachedLinks(list)?.isEmpty() == true)
                // The network: none, and asked again next time.
                device.server.role = "owner"
                device.server.offline = true
                val offline = links.links(other)
                assertTrue(offline == null && links.cachedLinks(other) == null)
                device.server.offline = false
                // A server without the RPC (404 PGRST202): none for the session.
                device.server.missingRPCs = setOf("clearlist_payment_links")
                val missing = links.links(other)
                assertTrue(missing == null && links.isAvailable.value == false)
                device.server.missingRPCs = emptySet()
                val count = calls(device).size
                links.links(UUID.randomUUID())
                assertEquals(count, calls(device).size, "Not asked again this session")
            }
        }

    /** iOS PaymentLinkTests.ownLinksPatchOnlyTheSignedInRow. */
    @Test
    fun `own links patch only the signed-in row`() =
        runTest {
            withDevice(true) { device ->
                val links = PaymentLinksRepository(device.auth, device.rest, { true })
                device.server.clearLog()
                links.loadMine()
                assertTrue(links.mineState.value == PaymentLinksRepository.MineState.Loaded && links.mine.value.isEmpty)
                val get = device.server.log.first { it.path == "/rest/v1/clearlist_profiles" }
                assertTrue(get.method == "GET" && get.query == "id=eq.${device.me}&select=pay_monzo,pay_paypal,pay_revolut")
                // A pasted link is reduced to the handle; one provider per request, the signed-in row only.
                device.server.clearLog()
                assertEquals(
                    PaymentLinksRepository.SaveResult.Saved,
                    links.set(PaymentProvider.MONZO, " https://monzo.me/Sam-Smith/23.40 "),
                )
                val patch = device.server.writes.first()
                assertTrue(patch.method == "PATCH" && patch.path == "/rest/v1/clearlist_profiles" && patch.query == "id=eq.${device.me}")
                assertTrue(patch.prefer == "return=representation" && body(patch) == obj("pay_monzo" to "sam-smith"))
                assertTrue(
                    links.mine.value.monzo == "sam-smith" &&
                        device.server.profile["pay_monzo"] == kotlinx.serialization.json.JsonPrimitive("sam-smith"),
                )
                // Not a handle: nothing is sent.
                device.server.clearLog()
                assertEquals(PaymentLinksRepository.SaveResult.Invalid, links.set(PaymentProvider.PAYPAL, "not a handle!"))
                assertEquals(PaymentLinksRepository.SaveResult.Invalid, links.set(PaymentProvider.REVOLUT, "https://example.com/sam123"))
                assertTrue(device.server.writes.isEmpty())
                // Cleared: an explicit null.
                assertEquals(PaymentLinksRepository.SaveResult.Saved, links.set(PaymentProvider.MONZO, "   "))
                assertTrue(body(device.server.writes.first())["pay_monzo"] == JsonNull && links.mine.value.monzo == null)
                // A CHECK refusing it, or no row matched: "Couldn't save your payment link. Try again."
                device.server.intercept = { sent ->
                    if (sent.method == "PATCH") {
                        stubReply(
                            400,
                            obj(
                                "code" to "23514",
                                "message" to "violates check constraint \"clearlist_profiles_pay_paypal_format\"",
                            ),
                        )
                    } else {
                        null
                    }
                }
                assertEquals(PaymentLinksRepository.SaveResult.Failed, links.set(PaymentProvider.PAYPAL, "sam1"))
                device.server.intercept = { sent -> if (sent.method == "PATCH") stubReply(200, JsonArray(emptyList())) else null }
                assertEquals(PaymentLinksRepository.SaveResult.Failed, links.set(PaymentProvider.PAYPAL, "sam1"))
                device.server.intercept = null
                // The server's own-row policy: another user's row is never changed (nothing matches).
                val reply =
                    device.rest.billRequest(
                        "/rest/v1/clearlist_profiles?id=eq.$SAM",
                        "PATCH",
                        obj("pay_monzo" to "sam-smith"),
                        "return=representation",
                    )
                assertTrue(BillWire.parseRows(reply.body).isEmpty())
            }
            // A server without the M8 migration: "Payment links aren't available yet."
            withDevice(false) { old ->
                val oldLinks = PaymentLinksRepository(old.auth, old.rest, { false })
                oldLinks.loadMine()
                assertEquals(PaymentLinksRepository.MineState.Unavailable, oldLinks.mineState.value)
                assertEquals(PaymentLinksRepository.SaveResult.Unavailable, oldLinks.set(PaymentProvider.MONZO, "sam-smith"))
                assertNotNull(oldLinks)
            }
        }
}
