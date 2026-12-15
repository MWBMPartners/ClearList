package com.mwbm.clearlist.feature.listdetail

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.BillBannerStore
import com.mwbm.clearlist.core.data.PersonalBillStore
import com.mwbm.clearlist.core.data.SharedBills
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.Contrast
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.network.AuthClient
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.util.UUID
import javax.inject.Inject

// A list's bills on its screen (holiday plan M7, docs/plans/designs/M7-bills.md §5.2; iOS ViewsListDetailView.swift:1213-1250,
// :1296-1376): More's Scan Bill and Bills (n), the pick banner, and a notification's bill opening. The bill screens themselves
// are `:feature:bills`', which this module doesn't depend on: the app hands the screen its sheets as slots.

/** The newest bill the device's user is on and has picked nothing of (the banner's inputs). */
@Immutable
public data class BillPick(
    val id: UUID,
    val merchant: String?,
)

/** One list of a trip screen's bills and its name, the header of its section in the Bills sheet (seams review S1). */
@Immutable
public data class BillListName(
    val id: UUID,
    val name: String,
)

/** What the list screen offers for bills. */
@Immutable
public data class ListBills(
    /** More ▸ "Bills (n)" shows with at least one. */
    val count: Int = 0,
    /** More ▸ "Scan Bill": the list can have bills made on it by this user. */
    val offersScan: Boolean = false,
    /** More ▸ "Add Expense" (M8 §9.2): wherever bills can be started, and on a shared list once the server has balances. */
    val offersExpense: Boolean = false,
    /** The list has payments, so More ▸ "Balances" is worth opening even with no bill left (iOS `hasSettlements`). */
    val hasSettlements: Boolean = false,
    /** The pick banner's bill, on a shared list. */
    val pick: BillPick? = null,
)

/** Where the list screen reads its bills (the app's stores; tests script it). */
public interface ListBillsSource {
    /** The list's bills now and after every change; a shared list's are the server's (pulled when its screen opens). */
    public fun bills(
        listId: UUID,
        shared: Boolean,
    ): Flow<List<BillSnapshot>>

    /** Whether bills can be made on the list: a personal list always; a shared list once the server has bills, for owners and editors. */
    public fun canCreate(
        listId: UUID,
        shared: Boolean,
    ): Flow<Boolean>

    /**
     * Whether More ▸ Add Expense may be offered where bills can be started: always on a personal list, on a shared one once the
     * server has balances (iOS `expenseShown`, ViewsListDetailView.swift:1336-1340). Off by default (no balances).
     */
    public fun offersExpense(
        listId: UUID,
        shared: Boolean,
    ): Flow<Boolean> = kotlinx.coroutines.flow.flowOf(false)

    /** How many live payments the list holds, now and after every change (iOS `hasSettlements`). */
    public fun settlementCount(
        listId: UUID,
        shared: Boolean,
    ): Flow<Int> = kotlinx.coroutines.flow.flowOf(0)

    /**
     * A shared list's screen appeared: read its cached bills, then probe, pull and flush (iOS `SharedBills.shared.open(listID:)`,
     * ViewsListDetailView.swift:342-345). Without it the cache is read only once a bill screen opens, so offline or before the
     * probe answers the list has no "Bills (n)" and no pick banner.
     */
    public fun open(listId: UUID)

    /** [open] for several lists in one pull: a trip's screen opens its node's scope (iOS `SharedBills.open(listIDs:)`). */
    public fun open(listIds: List<UUID>): Unit = listIds.forEach(::open)

    /** The signed-in user's id, lowercase. */
    public val myUserId: String?

    /** The pick banners the user dismissed. */
    public val dismissed: Flow<Set<UUID>>

    public suspend fun dismiss(bill: UUID)

    /** `clearlist.openBillID`: a notification tap stored the bill to open. */
    public val openBillId: Flow<String>

    public suspend fun clearOpenBill()

    /** A shared bill now, from any list. */
    public fun sharedBill(id: UUID): BillSnapshot?
}

/** [ListBillsSource] over the app's bill stores. */
public class AppListBillsSource
    @Inject
    constructor(
        private val shared: SharedBills,
        private val personal: PersonalBillStore,
        private val auth: AuthClient,
        private val settings: AppSettings,
    ) : ListBillsSource {
        override fun bills(
            listId: UUID,
            shared: Boolean,
        ): Flow<List<BillSnapshot>> = if (shared) this.shared.observeBills(listId) else personal.observeBills(listId)

        override fun canCreate(
            listId: UUID,
            shared: Boolean,
        ): Flow<Boolean> =
            if (!shared) {
                kotlinx.coroutines.flow.flowOf(true)
            } else {
                combine(this.shared.isAvailable, this.shared.billsByList) { _, _ -> Unit }.map { this.shared.canCreate(listId) }
            }

        override fun offersExpense(
            listId: UUID,
            shared: Boolean,
        ): Flow<Boolean> = if (!shared) kotlinx.coroutines.flow.flowOf(true) else this.shared.balancesAvailable.map { it == true }

        override fun settlementCount(
            listId: UUID,
            shared: Boolean,
        ): Flow<Int> =
            if (shared) {
                this.shared.settlementsByList.map { it[listId].orEmpty().size }
            } else {
                // A personal list's payments, again after every change to them (the M8 milestone review: reading them only when
                // the list's bills changed left Balances off the menu after the last bill went, and on after its last payment did).
                personalSettlementCount(personal, listId)
            }

        override fun open(listId: UUID): Unit = shared.open(listId)

        override fun open(listIds: List<UUID>): Unit = shared.open(listIds)

        override val myUserId: String? get() = auth.currentUserId?.lowercase()

        override val dismissed: Flow<Set<UUID>> = settings.flow(AppSetting.DISMISSED_BILL_BANNERS).map(BillBannerStore::decode)

        override suspend fun dismiss(bill: UUID): Unit = BillBannerStore.dismiss(settings, bill)

        override val openBillId: Flow<String> = settings.flow(AppSetting.OPEN_BILL_ID)

        override suspend fun clearOpenBill(): Unit = settings.set(AppSetting.OPEN_BILL_ID, "")

        override fun sharedBill(id: UUID): BillSnapshot? = shared.billNow(id)
    }

/** How many personal payments [listId] holds, now and after every change to any of them (Room's flow of the payments). */
internal fun personalSettlementCount(
    store: PersonalBillStore,
    listId: UUID,
): Flow<Int> = store.observeSettlements().map { all -> all.count { it.listId == listId } }.distinctUntilChanged()

@Module
@InstallIn(SingletonComponent::class)
public interface ListBillsModule {
    @Binds
    public fun listBills(source: AppListBillsSource): ListBillsSource
}

/**
 * "Pick what you had at Dishoom" with Pick and a close button (iOS `billPickBanner`, ViewsListDetailView.swift): a
 * shared list's open bill the user is on and has picked nothing of. `bill-pick-banner`.
 */
@Composable
public fun BillPickBanner(
    pick: BillPick,
    accent: androidx.compose.ui.graphics.Color,
    onPick: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val merchant = pick.merchant
    val text =
        if (merchant.isNullOrEmpty()) {
            stringResource(
                R.string.bill_pick_banner,
            )
        } else {
            stringResource(R.string.bill_pick_banner_at, merchant)
        }
    Row(
        Modifier
            .fillMaxWidth()
            .background(colors.surface)
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .testTag("bill-pick-banner"),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol("person.2.crop.square.stack", 17f, accent)
        BasicText(
            text,
            Modifier.weight(1f),
            style = AppFont.app(AppTextStyle.SUBHEADLINE, FontWeight.SemiBold).copy(color = colors.text),
        )
        Box(
            Modifier
                .heightIn(min = 32.dp)
                .background(accent, RoundedCornerShape(50))
                .clickable(role = Role.Button, onClick = onPick)
                .padding(horizontal = 14.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            BasicText(
                stringResource(R.string.bill_pick),
                // White or black on the list's colour, whichever reads.
                style = AppFont.app(AppTextStyle.SUBHEADLINE, FontWeight.SemiBold).copy(color = Contrast.textOn(accent)),
            )
        }
        Box(
            Modifier
                .widthIn(min = 32.dp)
                .heightIn(min = 32.dp)
                .clickable(role = Role.Button, onClick = onDismiss),
            contentAlignment = Alignment.Center,
        ) { Symbol("xmark", 13f, colors.textSecondary, contentDescription = stringResource(R.string.bill_pick_dismiss)) }
    }
}
