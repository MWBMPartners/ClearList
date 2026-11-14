package com.mwbm.clearlist.di

import com.mwbm.clearlist.core.common.DeviceZone
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.GrocerySplitting
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.SharedBills
import com.mwbm.clearlist.core.data.SharedBillsGrocerySplitting
import com.mwbm.clearlist.core.network.AuthClient
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * The grocery split's offer (holiday plan M9.9): over the shared bills, the device's lists (this account's), Settings ▸ Currency and the
 * phone's zone ([DeviceZone], M9b §3.3: the receipt's day and the matching's cutoff are the phone's days, read at each ask). The review
 * screen and Receipt details ask it which lists can take a split and whether one has been made.
 */
@Module
@InstallIn(SingletonComponent::class)
object GrocerySplitModule {
    @Provides
    @Singleton
    fun grocerySplitting(
        bills: SharedBills,
        lists: ListStore,
        auth: AuthClient,
        settings: AppSettings,
        deviceZone: DeviceZone,
    ): GrocerySplitting =
        SharedBillsGrocerySplitting(
            bills,
            lists,
            { auth.account.value.lease.scope },
            { settings[AppSetting.CURRENCY_CODE] },
            deviceZone::current,
        )
}
