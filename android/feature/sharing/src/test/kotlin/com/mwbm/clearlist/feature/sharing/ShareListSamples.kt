package com.mwbm.clearlist.feature.sharing

import com.mwbm.clearlist.core.data.ActivityEntry
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.model.TripLayout
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.network.ShareInvite
import com.mwbm.clearlist.core.network.TripAiConsent
import com.mwbm.clearlist.core.network.TripAiMode
import com.mwbm.clearlist.core.network.TripAiState
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/**
 * The share sheet's states as the iOS references show them (tools/ios_gallery_sharing.patch's `ShareGallery`): the
 * gallery's "Things to do with the LOML" (8 items, #FF2D55), owned by Sam with Alex (editor, online) and Jo (viewer),
 * an editor link made here and a view-only one made elsewhere, both expiring in seven days less ten seconds, and three
 * lines of activity 2 minutes, an hour and a day old.
 */
internal object ShareListSamples {
    val now: Instant = Instant.parse("2026-10-28T09:41:00Z")
    val zone: ZoneId = ZoneId.of("Europe/London")

    const val OWNER = "00000000-0000-4000-8000-0000000000aa"
    const val ALEX = "00000000-0000-4000-8000-0000000000bb"
    const val JO = "00000000-0000-4000-8000-0000000000cc"

    val loml: ClearList =
        ClearList(
            id = UUID.fromString("00000000-0000-4000-8000-000000000001"),
            name = "Things to do with the LOML",
            emoji = "❤️",
            listType = ListType.TODO,
            accentColorHex = "#FF2D55",
        )
    val owned: ClearList = loml.copy(isSharedRemotely = true, sharedAccountScope = OWNER, shareRole = ShareRole.OWNER, shareOwnerId = OWNER)
    val joined: ClearList =
        loml.copy(
            isSharedRemotely = true,
            sharedAccountScope = ALEX,
            shareRole = ShareRole.EDITOR,
            shareOwnerId = OWNER,
        )

    val members: List<ListShareMember> =
        listOf(
            ListShareMember("m-a", "gallery", OWNER, "owner", "Sam"),
            ListShareMember("m-b", "gallery", ALEX, "editor", "Alex"),
            ListShareMember("m-c", "gallery", JO, "viewer", "Jo"),
        )

    private val expiry = now.plusSeconds(7 * 86_400L - 10)
    val invites: List<InviteRow> =
        listOf(
            InviteRow(
                ShareInvite("gallery-a", "gallery", "editor", expiry.toString()),
                "https://clearl1st.mwbm.io/join?token=0123456789abcdef0123456789abcdef",
                expiry,
            ),
            InviteRow(ShareInvite("gallery-b", "gallery", "viewer", expiry.toString()), null, expiry),
        )

    val activity: List<ActivityEntry> =
        listOf(
            ActivityEntry("Alex", ActivityEntry.Kind.AddedItem("🥛", "Milk"), now.minusSeconds(120)),
            ActivityEntry("Jo", ActivityEntry.Kind.CheckedItem("🍞", "Bread"), now.minusSeconds(3_600)),
            ActivityEntry("Alex", ActivityEntry.Kind.Joined, now.minusSeconds(86_400)),
        )

    fun signedOut(): ShareListState = ShareListState.LOADING.copy(loaded = true, list = loml, itemCount = 8)

    fun notShared(): ShareListState = signedOut().copy(isSignedIn = true, myUserId = OWNER)

    fun owner(): ShareListState =
        notShared().copy(list = owned, invites = invites, members = members, onlineUserIds = setOf(ALEX), recentActivity = activity)

    fun member(): ShareListState = owner().copy(list = joined, myUserId = ALEX, invites = emptyList())

    /** A trip's root, as its Share opens the sheet: 12 plans across its stops. */
    val lisbon: ClearList =
        loml.copy(id = UUID.fromString("00000000-0000-4000-8000-000000000002"), name = "Lisbon", layout = TripLayout.ITINERARY)

    fun tripNotShared(): ShareListState = notShared().copy(list = lisbon, itemCount = 12)

    fun tripOwner(): ShareListState =
        owner().copy(
            list = lisbon.copy(isSharedRemotely = true, sharedAccountScope = OWNER, shareRole = ShareRole.OWNER, shareOwnerId = OWNER),
        )

    fun tripMember(): ShareListState =
        member().copy(
            list = lisbon.copy(isSharedRemotely = true, sharedAccountScope = ALEX, shareRole = ShareRole.EDITOR, shareOwnerId = OWNER),
        )

    // Trip admins (AI trips A3): the trip's AI planning as its sheet reads it, over [members] (Sam owns it, Alex is an admin, Jo views).

    private fun id(raw: String): UUID = UUID.fromString(raw)

    fun aiState(
        admins: List<UUID> = listOf(id(ALEX)),
        always: Boolean = false,
        available: Boolean = true,
        canManage: Boolean = true,
        isOwner: Boolean = true,
    ): TripAiState =
        TripAiState(
            tripId = lisbon.id,
            mode = TripAiMode.SHARED,
            available = available,
            isOwner = isOwner,
            canManage = canManage,
            ownerId = id(OWNER),
            adminIds = admins,
            memberCount = 3,
            consent = TripAiConsent(always, if (always) now else null),
            serverTime = now,
        )

    /** The owner's People: Sam "Owner · Admin", Alex "Admin", Jo a viewer; "AI Planning Privacy" with Revoke while Sam always allows. */
    fun tripAdmins(): ShareListState = tripOwner().copy(ai = TripAiShareUi(true, aiState(always = true)), invites = emptyList())

    /** Alex's People: an admin who isn't the owner. */
    fun tripAdminView(): ShareListState =
        tripMember().copy(ai = TripAiShareUi(true, aiState(isOwner = false)), invites = emptyList(), recentActivity = emptyList())

    /** Jo's People: a viewer sees the badges and no actions. */
    fun tripViewerView(): ShareListState =
        tripMember().copy(
            myUserId = JO,
            ai = TripAiShareUi(true, aiState(canManage = false, isOwner = false)),
            invites = emptyList(),
            recentActivity = emptyList(),
        )
}
