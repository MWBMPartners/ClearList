package com.mwbm.clearlist.di

import android.content.Context
import com.mwbm.clearlist.core.common.DeviceZone
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.BillCache
import com.mwbm.clearlist.core.data.BillOutbox
import com.mwbm.clearlist.core.data.BillScanner
import com.mwbm.clearlist.core.data.BillStores
import com.mwbm.clearlist.core.data.FxRates
import com.mwbm.clearlist.core.data.PaymentLinksRepository
import com.mwbm.clearlist.core.data.PersonalBillStore
import com.mwbm.clearlist.core.data.ScanAllowance
import com.mwbm.clearlist.core.data.SharedBills
import com.mwbm.clearlist.core.database.ClearlistDatabase
import com.mwbm.clearlist.core.database.RoomBillStore
import com.mwbm.clearlist.core.featureslogic.PhotoRedaction
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.SupabaseRest
import com.mwbm.clearlist.core.network.SupabaseRpc
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import java.io.File
import java.time.Clock
import java.time.ZoneId
import javax.inject.Singleton

/**
 * Bills (holiday plan M7, docs/plans/designs/M7-bills.md §6): shared-list bills ([SharedBills], one per process as iOS
 * has `SharedBills.shared`, on the main-thread scope the sync engine shares), their outbox in `filesDir/bill-outbox.json`
 * and their read cache in `cacheDir/bills` (neither is backed up: backup_rules.xml lists what is); personal bills on Room
 * ([RoomBillStore]); which of the two a list's bills use ([BillStores]); and the bill scanner, whose AI read spends one of
 * the month's receipt scans ([ScanAllowance]) and whose hint is Settings ▸ Currency.
 */
@Module
@InstallIn(SingletonComponent::class)
object BillsModule {
    @Provides
    @Singleton
    fun sharedBills(
        auth: AuthClient,
        rest: SupabaseRest,
        rpc: SupabaseRpc,
        @ApplicationScope scope: CoroutineScope,
        @ApplicationContext context: Context,
        clock: Clock,
        deviceZone: DeviceZone,
    ): SharedBills =
        SharedBills(
            auth,
            rest,
            rpc,
            scope,
            BillOutbox(File(context.filesDir, BillOutbox.FILE_NAME)),
            BillCache(File(context.cacheDir, BillCache.DIRECTORY_NAME)),
            now = clock::instant,
            deviceZone = deviceZone,
        )

    /** Co-members' payment links (memory only) and your own handles (holiday plan M8 §5). */
    @Provides
    @Singleton
    fun paymentLinksRepository(
        auth: AuthClient,
        rest: SupabaseRest,
        bills: SharedBills,
        clock: Clock,
    ): PaymentLinksRepository = PaymentLinksRepository(auth, rest, { bills.balancesAvailable.value }, clock::instant)

    /** The ECB's daily rates, cached in `cacheDir/fx-rates.json` (public data: not backed up, kept on sign-out; M8 §4.4). */
    @Provides
    @Singleton
    fun fxRates(
        auth: AuthClient,
        rpc: SupabaseRpc,
        @ApplicationScope scope: CoroutineScope,
        @ApplicationContext context: Context,
        clock: Clock,
    ): FxRates = FxRates(auth, rpc, File(context.cacheDir, FxRates.FILE_NAME), scope, clock::instant)

    @Provides
    @Singleton
    fun personalBillStore(
        db: ClearlistDatabase,
        clock: Clock,
    ): PersonalBillStore = RoomBillStore(db, clock::instant)

    @Provides
    @Singleton
    fun billStores(
        shared: SharedBills,
        personal: PersonalBillStore,
    ): BillStores = BillStores(shared, personal)

    @Provides
    @Singleton
    fun billScanner(
        auth: AuthClient,
        rpc: SupabaseRpc,
        allowance: ScanAllowance,
        settings: AppSettings,
        clock: Clock,
    ): BillScanner =
        BillScanner(
            auth,
            { image, hint, redaction -> rpc.parseBill(image, hint, redaction) },
            allowance,
            PhotoRedaction(rpc::redactPlan),
            { settings[AppSetting.CURRENCY_CODE] },
            clock::instant,
            ZoneId::systemDefault,
        )
}
