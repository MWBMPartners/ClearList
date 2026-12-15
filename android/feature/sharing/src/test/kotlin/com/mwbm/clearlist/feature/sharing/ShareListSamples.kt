package com.mwbm.clearlist.feature.sharing

import com.mwbm.clearlist.core.data.ActivityEntry
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.model.TripLayout
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.network.ShareInvite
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
}
