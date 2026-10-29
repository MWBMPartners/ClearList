package com.mwbm.clearlist.di

import com.mwbm.clearlist.core.data.ClaudeReceiptService
import com.mwbm.clearlist.core.data.ReceiptScanner
import com.mwbm.clearlist.core.data.ScanAllowance
import com.mwbm.clearlist.core.network.AnthropicKeyStore
import com.mwbm.clearlist.core.network.AnthropicReceiptClient
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.SupabaseRpc
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import java.time.Clock
import java.time.ZoneId
import javax.inject.Singleton

/**
 * The receipt scanner's reads (M11b): the AI read through `parse-receipt` or the person's own Anthropic key, the
 * month's AI scan allowance (one per process, as iOS has `ScanAllowance.shared`), and the scanner's read with its
 * on-device fallback. Dates on a receipt are days in the device's own time zone, as iOS's `DateFormatter` reads them.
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
        ClaudeReceiptService(auth, { rpc.parseReceipt(it) }, keys, anthropic, allowance, clock::instant, ZoneId::systemDefault)

    @Provides
    @Singleton
    fun receiptScanner(
        ai: ClaudeReceiptService,
        clock: Clock,
    ): ReceiptScanner = ReceiptScanner(ai, clock::instant, ZoneId::systemDefault)
}
