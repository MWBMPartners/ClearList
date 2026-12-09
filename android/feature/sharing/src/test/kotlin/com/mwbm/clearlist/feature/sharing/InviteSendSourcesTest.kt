package com.mwbm.clearlist.feature.sharing

import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A new invite link going straight to the share sheet, against the Swift it comes from (ViewsShareListSheet.swift
 * `shareNow`, `createInvite` and `send(_:)`; F3 §5, docs/plans/designs/F3-fewer-taps-everywhere.md), so a change on
 * iOS fails here until Android follows.
 */
class InviteSendSourcesTest {
    private val swift: String by lazy { IosSources.swift("ViewsShareListSheet.swift") }
    private val kotlin: String by lazy {
        File("src/main/kotlin/com/mwbm/clearlist/feature/sharing")
            .walkTopDown()
            .filter { it.extension == "kt" }
            .joinToString("\n") { it.readText() }
    }

    @Test
    fun `Share This List and New Invite Link send the new link at once, on both`() {
        assertTrue("invites = [invite]\n                send(invite)" in swift)
        assertTrue("invites = ShareInviteList.inserting(invite, into: invites)\n                send(invite)" in swift)
        assertTrue("OutgoingShare.present(urlString: link, message: \"Tap to join \\(list.name) on ClearList:\")" in swift)
        assertTrue("toSend = invite.id" in kotlin.substringAfter("private fun shareNow()").substringBefore("public fun createInvite"))
        assertTrue("toSend = invite.id" in kotlin.substringAfter("public fun createInvite").substringBefore("public fun revoke"))
        assertTrue("viewModel.sendTaken()\n            actions.send(toSend)" in kotlin)
    }
}
