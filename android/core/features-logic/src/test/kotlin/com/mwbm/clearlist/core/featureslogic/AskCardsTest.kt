package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.network.AskFailure
import com.mwbm.clearlist.core.network.AskProposal
import com.mwbm.clearlist.core.network.AskResult
import com.mwbm.clearlist.core.network.AskStatus
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Ask ClearList's rules with no screen (iOS `AskTests`). */
class AskCardsTest {
    private fun proposal(json: String) = AskProposal(Json.parseToJsonElement(json).jsonObject)

    @Test
    fun `questions and requests of three words or more ask, items don't`() {
        assertTrue(AskRouting.wantsAsk("what is left?"))
        assertTrue(AskRouting.wantsAsk("plan my week"))
        assertFalse(AskRouting.wantsAsk("make sauce"))
        assertFalse(AskRouting.wantsAsk("plan B"))
        assertFalse(AskRouting.wantsAsk("milk?"))
    }

    @Test
    fun `Ask is offered only when available and the wording is this build's`() {
        assertFalse(AskConsent.offersAsk(null))
        assertFalse(AskConsent.offersAsk(AskStatus(available = false, consent = true, consentVersion = 1)))
        assertFalse(AskConsent.offersAsk(AskStatus(available = true, consent = true, consentVersion = 2)))
        assertTrue(AskConsent.offersAsk(AskStatus(available = true, consent = false, consentVersion = 1)))
    }

    @Test
    fun `an unknown kind or no proposals is not enough`() {
        assertTrue(AskReply.make(AskResult("r", "abstain", "")) is AskReply.NotEnough)
        assertTrue(AskReply.make(AskResult("r", "action_proposals", "")) is AskReply.NotEnough)
        assertTrue(AskReply.make(AskResult("r", "answer", "Yes")) is AskReply.Answer)
    }

    @Test
    fun `server states say what happens next, and only a server write refetches`() {
        assertTrue(AskStep.from("done").refetches)
        assertTrue(AskStep.from("pending").refetches)
        assertFalse(AskStep.from("device").refetches)
        assertEquals(AskStep.Closed(AskText(AskWord.READ_ONLY)), AskStep.from("read_only"))
        assertEquals(AskStep.Closed(AskText(AskWord.NOT_APPLIED)), AskStep.from("new_state"))
        assertEquals(AskText(AskWord.CHANGED_SINCE), AskStep.undone("changed", 0))
    }

    @Test
    fun `a shared change says others will see it, one with nowhere to go can't be approved`() {
        val shared = proposal("""{"action":"item.add","params":{"items":["Tea"]},"risk":"shared","needsApproval":true}""")
        assertEquals(AskText(AskWord.SHARED_NOTICE), AskProposalText.make(shared) { null }.sharedNotice)
        val unknown = proposal("""{"action":"payment.send","params":{},"risk":"shared","needsApproval":true}""")
        val words = AskProposalText.make(unknown) { null }
        assertEquals(AskText(AskWord.UPDATE_APP), words.unsupported)
        assertNull(words.sharedNotice)
    }

    @Test
    fun `a card about one item names its list`() {
        val item = """"target":{"type":"item","id":"i","revision":"1","shared":false}"""
        for (action in listOf("item.mark", "reminder.propose", "assignment.propose")) {
            val words =
                AskProposalText.make(proposal("""{"action":"$action",$item,"params":{}}""")) { bound ->
                    AskProposalText.Subject("Milk", list = "Flat shop").takeIf { bound.type == "item" }
                }
            assertEquals(AskText(AskWord.ON_LIST, listOf("Flat shop")), words.lines.first(), action)
        }
    }

    @Test
    fun `edits drop blank lines and send an empty optional field as null`() {
        val add = proposal("""{"action":"item.add","params":{"items":["Tea"]}}""")
        val items = AskProposalText.fields(add).single()
        assertEquals(listOf("Jam", "Rye"), AskProposalText.edited(add, listOf(items.copy(value = " Jam \n\n Rye"))).lines("items"))
        val reminder = proposal("""{"action":"reminder.propose","params":{"title":"Bins","day":"2027-01-02","time":"08:00"}}""")
        val time = AskProposalText.fields(reminder).last()
        val edited = AskProposalText.edited(reminder, listOf(time.copy(value = "")))
        assertEquals(
            JsonNull,
            edited.raw
                .getValue("params")
                .jsonObject
                .getValue("time"),
        )
    }

    @Test
    fun `a revision changes with what it was made from`() {
        assertEquals(AskRevision.make(listOf("a", "b")), AskRevision.make(listOf("a", "b")))
        assertFalse(AskRevision.make(listOf("a", "b")) == AskRevision.make(listOf("ab", "")))
        assertEquals(25, AskRevision.make(listOf("a")).length)
    }

    @Test
    fun `failures from the server keep or renew the question as they should`() {
        assertEquals(AskFailure.SignedOut, AskFailure.from(401, ""))
        assertEquals(AskFailure.LimitReached, AskFailure.from(429, """{"code":"limit_reached"}"""))
        assertEquals(AskFailure.RateLimited(12), AskFailure.from(429, """{"code":"rate_limited","retryAfter":12}"""))
        assertEquals(AskFailure.Unreachable, AskFailure.from(404, "Not found"))
        assertEquals(AskFailure.TryAgain, AskFailure.from(502, ""))
        assertEquals(AskFailure.Retry.NEW_QUESTION, AskFailure.AlreadyAnswered.retry)
        assertEquals(AskFailure.Retry.NONE, AskFailure.LimitReached.retry)
        assertTrue(AskFailure.from(503, """{"code":"ask_unavailable"}""").hidesAsk)
    }
}
