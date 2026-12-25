package com.mwbm.clearlist.di

import com.mwbm.clearlist.core.data.AiScanNoticeStore
import com.mwbm.clearlist.core.data.ClaudeReceiptService
import com.mwbm.clearlist.core.data.NutritionRepository
import com.mwbm.clearlist.core.data.ReceiptAiSettings
import com.mwbm.clearlist.core.data.ReceiptSaver
import com.mwbm.clearlist.core.data.ReceiptScanner
import com.mwbm.clearlist.core.data.ReceiptStore
import com.mwbm.clearlist.core.data.ScanAllowance
import com.mwbm.clearlist.core.database.ClearlistDatabase
import com.mwbm.clearlist.core.database.RoomReceiptStore
import com.mwbm.clearlist.core.featureslogic.PhotoRedaction
import com.mwbm.clearlist.core.network.AnthropicKeyStore
import com.mwbm.clearlist.core.network.AnthropicReceiptClient
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.SupabaseRpc
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import java.time.Clock
import java.time.ZoneId
import javax.inject.Singleton

/**
 * The receipt scanner's reads (M11b): the AI read through `parse-receipt` or the person's own Anthropic key, the
 * month's AI scan allowance (one per process, as iOS has `ScanAllowance.shared`), and the scanner's read with its
 * on-device fallback. Dates on a receipt are days in the device's own time zone, as iOS's `DateFormatter` reads them.
 * The review screen's Save Receipt (M11c) stores on Room, then estimates the receipt's calories in the app's scope, so
 * the lookups outlive the screen.
 */
@Module
@InstallIn(SingletonComponent::class)
object ReceiptScanModule {
    @Provides
    @Singleton
    fun scanAllowance(
        auth: AuthClient,
        rpc: SupabaseRpc,
        @ApplicationScope scope: CoroutineScope,
    ): ScanAllowance = ScanAllowance(auth, rpc::fetchScanBalance, scope)

    /** Settings ▸ Receipt AI: the allowance shown, and the personal key read and saved on the disk's threads. */
    @Provides
    fun receiptAiSettings(
        allowance: ScanAllowance,
        keys: AnthropicKeyStore,
        @IoDispatcher io: CoroutineDispatcher,
        notice: AiScanNoticeStore,
        auth: AuthClient,
    ): ReceiptAiSettings = ReceiptAiSettings(allowance, keys, io, notice) { if (auth.isAuthenticated) auth.accountScope else null }

    /** Plan, paint, send, for a photo another screen sends itself (a recipe's pages). */
    @Provides
    fun photoRedaction(rpc: SupabaseRpc): PhotoRedaction = PhotoRedaction(rpc::redactPlan)

    @Provides
    @Singleton
    fun anthropicReceiptClient(transport: HttpTransport): AnthropicReceiptClient = AnthropicReceiptClient(transport)

    @Provides
    @Singleton
    fun claudeReceiptService(
        auth: AuthClient,
        rpc: SupabaseRpc,
        keys: AnthropicKeyStore,
        anthropic: AnthropicReceiptClient,
        allowance: ScanAllowance,
        clock: Clock,
    ): ClaudeReceiptService =
        ClaudeReceiptService(
            auth,
            { image, redaction -> rpc.parseReceipt(image, redaction = redaction) },
            keys,
            anthropic,
            allowance,
            PhotoRedaction(rpc::redactPlan),
            clock::instant,
            ZoneId::systemDefault,
        )

    @Provides
    @Singleton
    fun receiptScanner(
        ai: ClaudeReceiptService,
        clock: Clock,
    ): ReceiptScanner = ReceiptScanner(ai, clock::instant, ZoneId::systemDefault)

    @Provides
    @Singleton
    fun receiptStore(db: ClearlistDatabase): ReceiptStore = RoomReceiptStore(db)

    @Provides
    @Singleton
    fun receiptSaver(
        store: ReceiptStore,
        nutrition: NutritionRepository,
        @ApplicationScope scope: CoroutineScope,
    ): ReceiptSaver = ReceiptSaver(store, nutrition, scope)
}
