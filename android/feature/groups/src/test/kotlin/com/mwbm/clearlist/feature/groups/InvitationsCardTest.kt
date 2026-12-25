package com.mwbm.clearlist.feature.groups

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.featureslogic.AttentionInvites
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.UUID

/** The Groups tab's Invitations on screen: its rows, what each tap does, and that it scrolls with the tab. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi")
class InvitationsCardTest {
    @get:Rule
    val compose = createComposeRule()

    private val tapped = mutableListOf<InvitationRow>()
    private val dismissed = mutableListOf<InvitationRow>()

    @Test
    fun `each row is told, tapped and dismissed`() {
        val state = InvitationSamples.state
        compose.setContent { ClearlistTheme { InvitationsCard(state, tapped::add, dismissed::add) } }
        compose.onNodeWithText("Invitation waiting").assertIsDisplayed()
        compose.onNodeWithText("You opened an invite link and haven't joined yet.").assertIsDisplayed()
        compose.onNodeWithText("The invite link ran out before anyone used it.").assertIsDisplayed()
        compose.onNodeWithTag("groups-invitation-Family").assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithTag("groups-invitation-dismiss-opened").assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(listOf(state.rows[1]), tapped)
        assertEquals(listOf(state.rows[0]), dismissed)
    }

    @Test
    fun `with nothing to say it isn't there`() {
        compose.setContent { ClearlistTheme { InvitationsCard(InvitationsState(), {}, {}) } }
        compose.onNodeWithTag("groups-invitations").assertDoesNotExist()
    }

    @Test
    fun `it shows when it arrives after the groups, and scrolls away with them`() {
        val groups = (1..20).map { GroupsHomeRow(UUID(1, it.toLong()), "Folder $it", "🏠", 0, 0, emptyList(), people = null) }
        val arrived = mutableStateOf(false)
        compose.setContent {
            ClearlistTheme {
                GroupsHomeFrame(
                    GroupsHomeState(groups = groups, loaded = true),
                    {},
                    {},
                    {},
                    invitations =
                        if (arrived.value) {
                            { InvitationsCard(InvitationSamples.state, {}, {}) }
                        } else {
                            null
                        },
                )
            }
        }
        compose.onNodeWithTag("groups-invitations").assertDoesNotExist()
        arrived.value = true
        compose.waitForIdle()
        compose.onNodeWithTag("groups-invitations").assertIsDisplayed()
        compose.onNodeWithTag("groups-home-list").performScrollToIndex(groups.size)
        compose.onNodeWithTag("groups-invitations").assertDoesNotExist()
    }

    @Test
    fun `with no groups it sits above the empty tab`() {
        compose.setContent {
            ClearlistTheme {
                GroupsHomeFrame(GroupsHomeState(loaded = true), {}, {}, {}, invitations = {
                    InvitationsCard(InvitationSamples.state, {}, {})
                })
            }
        }
        compose.onNodeWithTag("groups-invitations").assertIsDisplayed()
        compose.onNodeWithText("No Folders Yet").assertIsDisplayed()
    }
}

internal object InvitationSamples {
    val state =
        InvitationsState(
            rows =
                listOf(
                    InvitationRow(AttentionInvites.Kind.OPENED),
                    InvitationRow(AttentionInvites.Kind.EXPIRING, "a", UUID(0, 1), "Family", "🏖️"),
                    InvitationRow(AttentionInvites.Kind.EXPIRED, "b", UUID(0, 2), "Neighbourhood allotment volunteers", "🥕"),
                ),
            signedIn = true,
        )
}
