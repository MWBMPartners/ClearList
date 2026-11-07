package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.AiExport
import com.mwbm.clearlist.core.featureslogic.Analytics
import com.mwbm.clearlist.core.featureslogic.AnalyticsCalendar
import com.mwbm.clearlist.core.featureslogic.ListDetail
import kotlinx.coroutines.flow.first
import java.time.Instant

/**
 * The AI export made when it's asked for (inventory §5.25): iOS writes J2's [AiExport] blob to the App Group for its
 * Shortcuts action "Export Analytics Data" (`GetFullAnalyticsExportIntent`, AppIntentsGetFullAnalyticsExportIntent.swift)
 * each time the lists or receipts change; Android has no App Group, so AI & Automation ▸ AI Shortcuts Pack's Share Data
 * for AI, and the Export Analytics Data App Action, make it now and hand it to the share sheet. As the intent does, it
 * needs AI & Automation with Read Spending & Analytics and Read Lists ("Full data export"), and holds the account's open
 * lists in Home's order with their items (iOS `activeLists`), and the receipts' parts (iOS `receiptData(includingAI:
 * true)`) with the last three months' products' nutrition rows from the cache. The spending summary and the receipt
 * sections are also what the spending intents read ([StoreIntentData]).
 */
public class AiDataExport(
    private val ai: AiSettings,
    private val settings: AppSettings,
    private val lists: ListStore,
    private val receipts: AnalyticsStore,
    private val nutrition: NutritionRepository,
    /** The account whose lists go in (its scope now). */
    private val accountScope: () -> String,
    private val clock: () -> Instant = Instant::now,
    private val calendar: () -> AnalyticsCalendar = { AnalyticsCalendar() },
) {
    /**
     * The JSON (iOS `AIExportBlob`). Throws [AiPermissionException] in iOS's words when AI & Automation, Read Lists or
     * Read Spending & Analytics is off.
     */
    public suspend fun export(): String {
        ai.require(ai.canReadSpending && ai.canReadLists, ACTION)
        val scope = accountScope()
        val open = ListDetail.inHomeOrder(lists.activeLists(scope).first())
        val items = lists.visibleItems(scope).first()
        val now = clock()
        return AiExport.blob(open.map { it to items[it.key].orEmpty() }, receiptSections(now), now).toString()
    }

    /** This month's, last month's and this week's totals and this month's trips (iOS's Siri spending summary). */
    public suspend fun spendingSummary(): AiExport.SpendingSummary =
        AiExport.spendingSummary(receipts.receipts().first(), settings[AppSetting.CURRENCY_CODE], clock(), calendar())

    /** The export's receipt sections (spending, the quarter's nutrition, recent purchases, price histories), now. */
    public suspend fun receiptSections(): AiExport.ReceiptSections = receiptSections(clock())

    private suspend fun receiptSections(now: Instant): AiExport.ReceiptSections {
        val all = receipts.receipts().first()
        val reckoning = calendar()
        val quarter = Analytics.receipts(all, now.atZone(reckoning.zone).minusMonths(3).toInstant(), now)
        val cache = nutrition.cachedEntries(Analytics.nutritionKeys(quarter))
        return AiExport.receiptSections(all, cache, settings[AppSetting.CURRENCY_CODE], now, reckoning)
    }

    public companion object {
        /** iOS `AISettings.require(…, for: "Full data export")`. */
        public const val ACTION: String = "Full data export"
    }
}
