package com.mwbm.clearlist.feature.bills

import com.mwbm.clearlist.core.common.DeviceZone
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.GrocerySplit
import com.mwbm.clearlist.core.data.GrocerySplitFlow
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.SharedBills
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.network.SupabaseRest
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.time.ZoneId
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What the grocery split sheet reads beyond the bill stores (iOS `GrocerySplitSheet.match`, ViewsGrocerySplitSheet.swift:289-300): the
 * signed-in user, the list's members and items, the item adders from the server, and the split already on the list. An interface so the
 * sheet's view model is tested with a scripted server; [AppGrocerySplitEnvironment] is the app's.
 */
public interface GrocerySplitEnvironment {
    /** The signed-in user's id, lowercase ("" when signed out). */
    public val myUserId: String

    /** The device user's name as the sync engine knows it. */
    public val myName: String

    /** Settings ▸ Currency: a receipt in no valid currency is split in it. */
    public val deviceCurrency: String

    /** The device's time zone: the receipt's day and the matching's cutoff are the device's days. */
    public val zone: ZoneId

    /** The list's members as the sync engine last loaded them. */
    public suspend fun members(listId: UUID): List<ListShareMember>

    /** The list's items as the device holds them. */
    public suspend fun items(list: ClearList): List<ListItem>

    /** `list_items.user_id` by item (the adders), asked only for the items the assignee rules leave open; any failure throws. */
    public suspend fun itemAdders(
        listId: UUID,
        itemIds: List<UUID>,
    ): Map<UUID, String>

    /** The live bill already splitting [receiptId] on [list] (after the list's pull). */
    public fun existingSplit(
        receiptId: UUID,
        list: ClearList,
    ): BillSnapshot?

    /**
     * As the list's bills change: the split of [receiptId] the server kept instead of the bill [saved] once the server has refused
     * that one (`23505`, another phone split the receipt first), null while [saved] is there ([GrocerySplitFlow.replacement]).
     */
    public fun replacement(
        saved: UUID,
        receiptId: UUID,
        list: ClearList,
    ): Flow<BillSnapshot?>
}

/** [GrocerySplitEnvironment] over the app's stores. */
public class AppGrocerySplitEnvironment
    @Inject
    constructor(
        private val auth: AuthClient,
        private val engine: SharedListSyncEngine,
        private val lists: ListStore,
        private val rest: SupabaseRest,
        private val bills: SharedBills,
        private val settings: AppSettings,
        private val deviceZone: DeviceZone,
    ) : GrocerySplitEnvironment {
        override val myUserId: String get() = auth.currentUserId?.lowercase().orEmpty()

        override val myName: String get() = engine.myName

        override val deviceCurrency: String get() = settings[AppSetting.CURRENCY_CODE]

        override val zone: ZoneId get() = deviceZone.current()

        override suspend fun members(listId: UUID): List<ListShareMember> = engine.membersOf(listId).first()

        override suspend fun items(list: ClearList): List<ListItem> = lists.items(list.key)

        override suspend fun itemAdders(
            listId: UUID,
            itemIds: List<UUID>,
        ): Map<UUID, String> = rest.itemAdders(listId, itemIds)

        override fun existingSplit(
            receiptId: UUID,
            list: ClearList,
        ): BillSnapshot? = GrocerySplit.existingSplit(receiptId, list, bills)

        override fun replacement(
            saved: UUID,
            receiptId: UUID,
            list: ClearList,
        ): Flow<BillSnapshot?> =
            bills.billsByList
                .map { GrocerySplitFlow.replacement(saved, receiptId, list, bills) }
                .distinctUntilChangedBy { it?.id }
    }

@Module
@InstallIn(SingletonComponent::class)
public interface GrocerySplitUiModule {
    @Binds
    @Singleton
    public fun environment(environment: AppGrocerySplitEnvironment): GrocerySplitEnvironment
}
