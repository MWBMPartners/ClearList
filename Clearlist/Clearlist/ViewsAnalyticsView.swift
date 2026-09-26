//
//  ViewsAnalyticsView.swift
//  Clearlist
//
//  Created by Xavi Manasse on 25/02/2026.
//

import SwiftUI
import SwiftData
import Charts

// MARK: - Analytics View

struct AnalyticsView: View {

    @Environment(\.modelContext) private var modelContext

    @Query(sort: \Receipt.receiptDate, order: .reverse)
    private var allReceipts: [Receipt]

    @Query(sort: \LoyaltyCard.createdAt) private var loyaltyCards: [LoyaltyCard]
    @Query(sort: \HouseholdMember.createdAt) private var householdMembers: [HouseholdMember]
    @Query(sort: \TrackedBasket.createdAt, order: .reverse) private var trackedBaskets: [TrackedBasket]

    @State private var selectedPeriod: TimePeriod = .threeMonths
    @State private var selectedInterval: TimeInterval_ = .weekly
    @State private var selectedSection: AnalyticsSection = .overview
    @State private var showReceiptScanner = false
    @State private var showExportSheet = false
    @State private var showHouseholdSpending = false
    @State private var itemSearchText = ""
    @State private var snapshot = AnalyticsSnapshot()
    @State private var itemLookup: ItemLookup?

    private let accentColor = Color(hex: "#2DD4BF")

    /// Cheap fingerprint of the inputs the analytics depend on. Reading these
    /// scalar attributes also registers observation, so edits re-key the tasks.
    private var dataToken: Int {
        var hasher = Hasher()
        hasher.combine(allReceipts.count)
        for receipt in allReceipts {
            hasher.combine(receipt.id)
            hasher.combine(receipt.receiptDate)
            hasher.combine(receipt.total)
            hasher.combine(receipt.loyaltyCardId)
            hasher.combine(receipt.householdMemberId)
            hasher.combine(receipt.nutritionDataAvailable)
        }
        for card in loyaltyCards {
            hasher.combine(card.id)
            hasher.combine(card.cardName)
            hasher.combine(card.emoji)
            hasher.combine(card.accentColorHex)
            hasher.combine(card.pointsName)
            hasher.combine(card.pointsPerPound)
            hasher.combine(card.pointValue)
        }
        for member in householdMembers {
            hasher.combine(member.id)
            hasher.combine(member.name)
            hasher.combine(member.emoji)
            hasher.combine(member.colorHex)
        }
        return hasher.finalize()
    }

    var body: some View {
        let token = dataToken
        let sectionKey = SectionKey(section: selectedSection, period: selectedPeriod, dataToken: token)
        let seriesKey = SeriesKey(
            section: selectedSection, period: selectedPeriod,
            interval: selectedInterval, dataToken: token
        )
        let lookupKey = ItemLookupKey(text: itemSearchText, period: selectedPeriod, dataToken: token)

        ScrollView {
            LazyVStack(spacing: 16) {
                AIHintBanner(
                    message: "Ask Siri about your spending — try \"My spending summary in Clearlist\"",
                    dismissKey: "clearlist.ai.hint.analytics.dismissed"
                )

                sectionPicker

                // Household toggle
                if householdMembers.count >= 2 {
                    householdToggle
                }

                switch selectedSection {
                case .overview:       overviewSection
                case .spending:       spendingSection
                case .categories:     categoriesSection
                case .stores:         storesSection
                case .items:          itemsSection
                case .nutrition:      nutritionSection
                case .loyaltyPoints:  loyaltyPointsSection
                case .household:      householdSection
                }

                Color.clear.frame(height: 20)
            }
            .padding(.horizontal, 16)
            .padding(.top, 8)
        }
        .background(Color.systemGroupedBackground)
        .navigationTitle("Analytics")
        .toolbar {
            #if canImport(UIKit)
            ToolbarItem(placement: .topBarTrailing) {
                HStack(spacing: 16) {
                    Button { showExportSheet = true } label: {
                        Image(systemName: "square.and.arrow.up")
                    }
                    .accessibilityLabel("Export Spending")
                    NavigationLink {
                        ReceiptsHistoryView()
                    } label: {
                        Image(systemName: "doc.text")
                    }
                    .accessibilityLabel("Receipts")
                }
            }
            #else
            ToolbarItem(placement: .automatic) {
                HStack(spacing: 16) {
                    Button { showExportSheet = true } label: {
                        Image(systemName: "square.and.arrow.up")
                    }
                    .accessibilityLabel("Export Spending")
                    NavigationLink {
                        ReceiptsHistoryView()
                    } label: {
                        Image(systemName: "doc.text")
                    }
                    .accessibilityLabel("Receipts")
                }
            }
            #endif
        }
        .sheet(isPresented: $showReceiptScanner) {
            #if canImport(UIKit)
            ReceiptScannerView()
            #endif
        }
        .sheet(isPresented: $showExportSheet) {
            ExportSheet()
        }
        .task(id: sectionKey) { refreshSection(sectionKey) }
        .task(id: seriesKey) { refreshSeries(seriesKey) }
        .task(id: lookupKey) { await refreshItemLookup(lookupKey) }
    }

    // MARK: - Snapshot Loading

    private func refreshSection(_ key: SectionKey) {
        let range = key.period.dateRange
        let animated = snapshot.lastSectionKey.map { $0.period != key.period } ?? false

        switch key.section {
        case .overview:
            let overview = makeOverviewData()
            apply(animated) { snapshot.overview = overview }
        case .spending:
            let changes = Array(AnalyticsService.priceChanges(
                from: range.start, to: range.end, in: modelContext
            ).prefix(5))
            apply(animated) { snapshot.priceChanges = changes }
        case .categories:
            let breakdown = AnalyticsService.categoryBreakdown(
                from: range.start, to: range.end, in: modelContext
            )
            apply(animated) { snapshot.categories = breakdown }
        case .stores:
            let stores = AnalyticsService.storeComparison(
                from: range.start, to: range.end, in: modelContext
            )
            apply(animated) { snapshot.stores = stores }
        case .items:
            let items = ItemsData(
                topItems: AnalyticsService.topItems(
                    limit: 10, from: range.start, to: range.end, in: modelContext
                ),
                frequency: AnalyticsService.checkOffFrequency(
                    limit: 10, from: range.start, to: range.end, in: modelContext
                )
            )
            apply(animated) { snapshot.items = items }
        case .nutrition:
            let nutrition = makeNutritionData(from: range.start, to: range.end)
            apply(animated) { snapshot.nutrition = nutrition }
        case .loyaltyPoints:
            let summary = AnalyticsService.loyaltyPointsSummary(
                from: range.start, to: range.end,
                cards: loyaltyCards, in: modelContext
            )
            apply(animated) { snapshot.loyalty = summary }
        case .household:
            let breakdown = AnalyticsService.householdBreakdown(
                from: range.start, to: range.end,
                members: householdMembers, in: modelContext
            )
            apply(animated) { snapshot.household = breakdown }
        }
        snapshot.lastSectionKey = key
    }

    private func refreshSeries(_ key: SeriesKey) {
        let range = key.period.dateRange
        let component = key.interval.calendarComponent
        let animated = snapshot.lastSeriesKey.map {
            $0.period != key.period || $0.interval != key.interval
        } ?? false

        switch key.section {
        case .spending:
            let data = AnalyticsService.spendOverTime(
                from: range.start, to: range.end,
                interval: component, in: modelContext
            )
            apply(animated) { snapshot.spendSeries = data }
        case .nutrition:
            let trend = AnalyticsService.nutriScoreTrend(
                from: range.start, to: range.end,
                interval: component, in: modelContext
            )
            apply(animated) { snapshot.nutriScoreTrend = trend }
        case .loyaltyPoints:
            let pointsData = AnalyticsService.loyaltyPointsOverTime(
                from: range.start, to: range.end,
                interval: component,
                cards: loyaltyCards, in: modelContext
            )
            apply(animated) { snapshot.loyaltySeries = pointsData }
        default:
            break
        }
        snapshot.lastSeriesKey = key
    }

    private func refreshItemLookup(_ key: ItemLookupKey) async {
        guard !key.text.isEmpty else {
            itemLookup = nil
            return
        }
        // Debounce keystrokes; a newer key cancels this task during the sleep.
        try? await Task.sleep(for: .milliseconds(250))
        guard !Task.isCancelled else { return }

        let normalized = key.text.lowercased().trimmingCharacters(in: .whitespaces)
        let range = key.period.dateRange
        let receiptStats = AnalyticsService.itemStats(normalizedName: normalized, in: modelContext)
        let priceHistory = receiptStats.map {
            AnalyticsService.itemPriceHistory(
                normalizedName: $0.name,
                from: range.start,
                to: range.end,
                in: modelContext
            )
        } ?? []
        let checkOffStats = AnalyticsService.checkOffItemDetail(normalizedName: normalized, in: modelContext)

        itemLookup = ItemLookup(
            receiptStats: receiptStats,
            priceHistory: priceHistory,
            checkOffStats: checkOffStats
        )
    }

    private func makeOverviewData() -> OverviewData {
        let calendar = Calendar.current
        let monthStart = calendar.dateInterval(of: .month, for: .now)?.start ?? .now
        let lastMonthStart = calendar.date(byAdding: .month, value: -1, to: monthStart) ?? monthStart
        let yearStart = calendar.dateInterval(of: .year, for: .now)?.start ?? .now

        // Find most expensive month
        let spendByMonth = AnalyticsService.spendOverTime(
            from: yearStart, to: .now, interval: .month, in: modelContext
        )

        let monthlyPoints: Double
        if loyaltyCards.isEmpty {
            monthlyPoints = 0
        } else {
            monthlyPoints = AnalyticsService.loyaltyPointsSummary(
                from: monthStart, to: .now,
                cards: loyaltyCards, in: modelContext
            ).reduce(0) { $0 + $1.totalPoints }
        }

        return OverviewData(
            monthTotal: AnalyticsService.totalSpend(from: monthStart, to: .now, in: modelContext),
            monthTrips: AnalyticsService.tripCount(from: monthStart, to: .now, in: modelContext),
            lastMonthTotal: AnalyticsService.totalSpend(from: lastMonthStart, to: monthStart, in: modelContext),
            yearStart: yearStart,
            yearTotal: AnalyticsService.totalSpend(from: yearStart, to: .now, in: modelContext),
            topMonth: spendByMonth.max(by: { $0.amount < $1.amount }),
            monthlyLoyaltyPoints: monthlyPoints
        )
    }

    private func makeNutritionData(from start: Date, to end: Date) -> NutritionData {
        guard let summary = AnalyticsService.nutritionSummary(from: start, to: end, in: modelContext) else {
            return NutritionData(summary: nil, categoryNutrition: [], leaderboard: ([], []))
        }
        return NutritionData(
            summary: summary,
            categoryNutrition: AnalyticsService.categoryNutrition(from: start, to: end, in: modelContext),
            leaderboard: AnalyticsService.nutritionLeaderboard(from: start, to: end, in: modelContext)
        )
    }

    /// Animates snapshot updates caused by a period/interval change, matching the
    /// `withAnimation` the pickers used when results were computed inline.
    private func apply(_ animated: Bool, _ update: () -> Void) {
        if animated {
            withAnimation { update() }
        } else {
            update()
        }
    }

    // MARK: Section Picker

    private var sectionPicker: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                ForEach(AnalyticsSection.allCases) { section in
                    Button {
                        withAnimation(.spring(response: 0.25)) { selectedSection = section }
                    } label: {
                        HStack(spacing: 6) {
                            Image(systemName: section.icon)
                                .font(.system(size: 12))
                            Text(section.label)
                                .font(.system(size: 14, weight: .medium))
                        }
                        .padding(.horizontal, 14)
                        .padding(.vertical, 8)
                        .background(
                            selectedSection == section ? accentColor : Color.secondarySystemBackground,
                            in: Capsule()
                        )
                        .foregroundStyle(selectedSection == section ? .white : .primary)
                    }
                    .buttonStyle(.plain)
                }
            }
        }
    }

    // MARK: Period Picker

    private var periodPicker: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 6) {
                ForEach(TimePeriod.allCases) { period in
                    Button {
                        withAnimation { selectedPeriod = period }
                    } label: {
                        Text(period.label)
                            .font(.system(size: 13, weight: .semibold))
                            .padding(.horizontal, 12)
                            .padding(.vertical, 6)
                            .background(
                                selectedPeriod == period ? accentColor.opacity(0.15) : Color.clear,
                                in: Capsule()
                            )
                            .foregroundStyle(selectedPeriod == period ? accentColor : .secondary)
                    }
                    .buttonStyle(.plain)
                }
            }
        }
    }

    // MARK: - Overview Section

    private var overviewSection: some View {
        VStack(spacing: 16) {
            if let overview = snapshot.overview {
                thisMonthCard(overview)
                thisYearCard(overview)

                // Loyalty points quick summary
                if !loyaltyCards.isEmpty {
                    loyaltyQuickCard(totalPoints: overview.monthlyLoyaltyPoints)
                }
            }

            // Basket tracker navigation
            if !trackedBaskets.isEmpty {
                basketTrackerCard
            }

            if allReceipts.isEmpty {
                emptyAnalyticsCard
            }
        }
    }

    private func loyaltyQuickCard(totalPoints: Double) -> some View {
        Button {
            withAnimation(.spring(response: 0.25)) { selectedSection = .loyaltyPoints }
        } label: {
            HStack(spacing: 12) {
                Image(systemName: "star.fill")
                    .font(.system(size: 22))
                    .foregroundStyle(.yellow)
                    .frame(width: 36)

                VStack(alignment: .leading, spacing: 2) {
                    Text("Loyalty Points")
                        .font(.system(size: 15, weight: .semibold))
                        .foregroundStyle(Color.primary)
                    Text("\(String(format: "%.0f", totalPoints)) points this month")
                        .font(.system(size: 13))
                        .foregroundStyle(.secondary)
                }

                Spacer()

                Image(systemName: "chevron.right")
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(.quaternary)
            }
            .padding(14)
            .background(Color.systemBackground, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        }
        .buttonStyle(.plain)
    }

    private var basketTrackerCard: some View {
        NavigationLink {
            BasketTrackerView()
        } label: {
            HStack(spacing: 12) {
                Image(systemName: "basket.fill")
                    .font(.system(size: 22))
                    .foregroundStyle(accentColor)
                    .frame(width: 36)

                VStack(alignment: .leading, spacing: 2) {
                    Text("Basket Tracker")
                        .font(.system(size: 15, weight: .semibold))
                        .foregroundStyle(Color.primary)
                    Text("\(trackedBaskets.count) basket\(trackedBaskets.count == 1 ? "" : "s") tracked")
                        .font(.system(size: 13))
                        .foregroundStyle(.secondary)
                }

                Spacer()

                Image(systemName: "chevron.right")
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(.quaternary)
            }
            .padding(14)
            .background(Color.systemBackground, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        }
        .buttonStyle(.plain)
    }

    private func thisMonthCard(_ overview: OverviewData) -> some View {
        let monthTotal = overview.monthTotal
        let monthTrips = overview.monthTrips
        let avgPerTrip = monthTrips > 0 ? monthTotal / Double(monthTrips) : 0

        // Last month comparison
        let lastMonthTotal = overview.lastMonthTotal
        let changePercent = lastMonthTotal > 0 ? ((monthTotal - lastMonthTotal) / lastMonthTotal) * 100 : 0

        return VStack(alignment: .leading, spacing: 12) {
            HStack {
                Text("This Month")
                    .font(.system(size: 15, weight: .semibold))
                Spacer()
                Image(systemName: "calendar")
                    .foregroundStyle(.secondary)
            }

            HStack(alignment: .firstTextBaseline, spacing: 8) {
                Text("\((monthTotal).asCurrency)")
                    .font(.system(size: 34, weight: .bold))
                    .monospacedDigit()

                if lastMonthTotal > 0 {
                    HStack(spacing: 4) {
                        Image(systemName: changePercent >= 0 ? "arrow.up.right" : "arrow.down.right")
                        Text("\(String(format: "%.0f", abs(changePercent)))%")
                    }
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(changePercent >= 0 ? .red : .green)
                    .padding(.horizontal, 8)
                    .padding(.vertical, 4)
                    .background(
                        (changePercent >= 0 ? Color.red : Color.green).opacity(0.12),
                        in: Capsule()
                    )
                }
            }

            HStack(spacing: 20) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("\(monthTrips)")
                        .font(.system(size: 20, weight: .bold))
                    Text("trips")
                        .font(.system(size: 13))
                        .foregroundStyle(.secondary)
                }

                VStack(alignment: .leading, spacing: 2) {
                    Text("\((avgPerTrip).asCurrency)")
                        .font(.system(size: 20, weight: .bold))
                        .monospacedDigit()
                    Text("avg/trip")
                        .font(.system(size: 13))
                        .foregroundStyle(.secondary)
                }
            }
        }
        .padding(16)
        .background(Color.systemBackground, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
    }

    private func thisYearCard(_ overview: OverviewData) -> some View {
        let calendar = Calendar.current
        let yearTotal = overview.yearTotal
        let monthsElapsed = max(1, calendar.dateComponents([.month], from: overview.yearStart, to: .now).month ?? 1)
        let avgMonthly = yearTotal / Double(monthsElapsed)
        let topMonth = overview.topMonth

        return VStack(alignment: .leading, spacing: 12) {
            HStack {
                Text("This Year")
                    .font(.system(size: 15, weight: .semibold))
                Spacer()
                Image(systemName: "chart.line.uptrend.xyaxis")
                    .foregroundStyle(.secondary)
            }

            Text("\((yearTotal).asCurrency)")
                .font(.system(size: 28, weight: .bold))
                .monospacedDigit()

            HStack(spacing: 20) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("\((avgMonthly).asCurrencyWhole)")
                        .font(.system(size: 18, weight: .bold))
                        .monospacedDigit()
                    Text("avg/month")
                        .font(.system(size: 13))
                        .foregroundStyle(.secondary)
                }

                if let topMonth {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("\((topMonth.amount).asCurrencyWhole)")
                            .font(.system(size: 18, weight: .bold))
                            .monospacedDigit()
                        Text("highest (\(topMonth.date.formatted(.dateTime.month(.abbreviated))))")
                            .font(.system(size: 13))
                            .foregroundStyle(.secondary)
                    }
                }
            }
        }
        .padding(16)
        .background(Color.systemBackground, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
    }

    private var emptyAnalyticsCard: some View {
        VStack(spacing: 16) {
            Image(systemName: "chart.bar.xaxis")
                .font(.system(size: 40))
                .foregroundStyle(accentColor.opacity(0.6))

            Text("Scan receipts to unlock analytics")
                .font(.system(size: 16, weight: .medium))
                .foregroundStyle(.secondary)

            Button { showReceiptScanner = true } label: {
                Label("Scan Receipt", systemImage: "camera.fill")
                    .font(.system(size: 15, weight: .semibold))
                    .foregroundStyle(.white)
                    .padding(.horizontal, 24)
                    .padding(.vertical, 12)
                    .background(accentColor, in: Capsule())
            }
            .buttonStyle(.plain)
        }
        .padding(24)
        .frame(maxWidth: .infinity)
        .background(Color.systemBackground, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
    }

    // MARK: Household Toggle

    private var householdToggle: some View {
        HStack(spacing: 8) {
            Image(systemName: showHouseholdSpending ? "person.2.fill" : "person.fill")
                .font(.system(size: 13))
            Text(showHouseholdSpending ? "Household Spending" : "My Spending")
                .font(.system(size: 14, weight: .medium))
            Spacer()
            Toggle("", isOn: $showHouseholdSpending)
                .labelsHidden()
                .tint(accentColor)
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 10)
        .background(Color.systemBackground, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
    }

    // MARK: - Nutrition Section

    private var nutritionSection: some View {
        VStack(spacing: 16) {
            periodPicker

            if let nutrition = snapshot.nutrition, let summary = nutrition.summary {
                // Overview card
                VStack(spacing: 16) {
                    HStack {
                        VStack(alignment: .leading, spacing: 4) {
                            Text("Your Grocery Nutrition Profile")
                                .font(.system(size: 17, weight: .bold))
                            Text("Based on \(summary.receiptCount) receipt\(summary.receiptCount == 1 ? "" : "s")")
                                .font(.system(size: 13))
                                .foregroundStyle(.secondary)
                        }
                        Spacer()
                    }

                    // Average calories per shop
                    HStack {
                        Image(systemName: "flame.fill")
                            .foregroundStyle(.orange)
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Avg. per shop")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                            HStack(alignment: .firstTextBaseline, spacing: 4) {
                                Text("\(summary.avgCaloriesPerShop, specifier: "%.0f")")
                                    .font(.system(size: 24, weight: .bold, design: .rounded))
                                    .monospacedDigit()
                                Text("kcal (est.)")
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                            }
                        }
                        Spacer()
                    }

                    // Macro balance pie
                    let total = summary.totalProtein + summary.totalCarbs + summary.totalFat
                    if total > 0 {
                        Chart {
                            SectorMark(angle: .value("Protein", summary.totalProtein), innerRadius: .ratio(0.6))
                                .foregroundStyle(Color(hex: "#FF3B30"))
                            SectorMark(angle: .value("Carbs", summary.totalCarbs), innerRadius: .ratio(0.6))
                                .foregroundStyle(Color(hex: "#007AFF"))
                            SectorMark(angle: .value("Fat", summary.totalFat), innerRadius: .ratio(0.6))
                                .foregroundStyle(Color(hex: "#FFCC00"))
                        }
                        .frame(height: 160)

                        HStack(spacing: 16) {
                            nutritionLegendDot(color: Color(hex: "#FF3B30"), label: "Protein", pct: summary.totalProtein / total * 100)
                            nutritionLegendDot(color: Color(hex: "#007AFF"), label: "Carbs", pct: summary.totalCarbs / total * 100)
                            nutritionLegendDot(color: Color(hex: "#FFCC00"), label: "Fat", pct: summary.totalFat / total * 100)
                        }
                    }

                    // Nutri-Score distribution stacked bar
                    let scoreDist = summary.nutriScoreDistribution
                    if !scoreDist.isEmpty {
                        VStack(alignment: .leading, spacing: 8) {
                            Text("Nutri-Score Distribution")
                                .font(.system(size: 14, weight: .semibold))

                            let scoreTotal = scoreDist.values.reduce(0, +)
                            GeometryReader { geo in
                                HStack(spacing: 0) {
                                    ForEach([NutriScore.a, .b, .c, .d, .e], id: \.self) { score in
                                        if let count = scoreDist[score], count > 0 {
                                            let fraction = Double(count) / Double(max(scoreTotal, 1))
                                            Rectangle()
                                                .fill(Color(hex: score.colorHex))
                                                .frame(width: geo.size.width * fraction)
                                                .overlay {
                                                    if fraction > 0.08 {
                                                        Text(score.displayName)
                                                            .font(.caption2)
                                                            .fontWeight(.bold)
                                                            .foregroundStyle(.white)
                                                    }
                                                }
                                        }
                                    }
                                }
                                .clipShape(Capsule())
                            }
                            .frame(height: 24)
                        }
                    }

                    // NOVA distribution
                    let novaDist = summary.novaDistribution
                    if !novaDist.isEmpty {
                        VStack(alignment: .leading, spacing: 8) {
                            Text("Processing Level (NOVA)")
                                .font(.system(size: 14, weight: .semibold))

                            let novaTotal = novaDist.values.reduce(0, +)
                            HStack(spacing: 12) {
                                ForEach(NOVAGroup.allCases) { group in
                                    if let count = novaDist[group] {
                                        let pct = Double(count) / Double(max(novaTotal, 1)) * 100
                                        VStack(spacing: 4) {
                                            Text(group.emoji)
                                                .font(.title3)
                                            Text("\(pct, specifier: "%.0f")%")
                                                .font(.caption)
                                                .fontWeight(.semibold)
                                                .foregroundStyle(Color(hex: group.colorHex))
                                            Text(group.displayName)
                                                .font(.caption2)
                                                .foregroundStyle(.secondary)
                                        }
                                        .frame(maxWidth: .infinity)
                                    }
                                }
                            }
                        }
                    }
                }
                .padding(16)
                .background(Color.systemBackground, in: RoundedRectangle(cornerRadius: 14))

                // Nutri-Score trend
                let trend = snapshot.nutriScoreTrend ?? []
                if trend.count >= 2 {
                    VStack(alignment: .leading, spacing: 12) {
                        Text("Nutri-Score Trend")
                            .font(.system(size: 17, weight: .bold))

                        HStack(spacing: 6) {
                            ForEach(TimeInterval_.allCases) { interval in
                                Button {
                                    withAnimation { selectedInterval = interval }
                                } label: {
                                    Text(interval.label)
                                        .font(.system(size: 12, weight: .medium))
                                        .padding(.horizontal, 10)
                                        .padding(.vertical, 5)
                                        .background(
                                            selectedInterval == interval
                                                ? accentColor.opacity(0.15) : Color.clear,
                                            in: Capsule()
                                        )
                                        .foregroundStyle(
                                            selectedInterval == interval ? accentColor : .secondary
                                        )
                                }
                                .buttonStyle(.plain)
                            }
                        }

                        Chart(trend) { point in
                            LineMark(
                                x: .value("Date", point.date),
                                y: .value("Score", point.averageScore)
                            )
                            .foregroundStyle(accentColor)
                            .interpolationMethod(.catmullRom)

                            AreaMark(
                                x: .value("Date", point.date),
                                y: .value("Score", point.averageScore)
                            )
                            .foregroundStyle(accentColor.opacity(0.15))
                            .interpolationMethod(.catmullRom)
                        }
                        .chartYScale(domain: 1...5)
                        .chartYAxis {
                            AxisMarks(values: [1, 2, 3, 4, 5]) { value in
                                AxisGridLine()
                                AxisValueLabel {
                                    if let v = value.as(Int.self) {
                                        let labels = ["", "E", "D", "C", "B", "A"]
                                        Text(labels[v])
                                            .font(.caption2)
                                    }
                                }
                            }
                        }
                        .frame(height: 180)
                    }
                    .padding(16)
                    .background(Color.systemBackground, in: RoundedRectangle(cornerRadius: 14))
                }

                // Category nutrition breakdown
                let catNutrition = nutrition.categoryNutrition
                if !catNutrition.isEmpty {
                    VStack(alignment: .leading, spacing: 12) {
                        Text("Calories by Category")
                            .font(.system(size: 17, weight: .bold))

                        Chart(catNutrition.prefix(8)) { item in
                            BarMark(
                                x: .value("Calories", item.caloriePercentage),
                                y: .value("Category", item.category.displayName)
                            )
                            .foregroundStyle(item.category.color)
                        }
                        .chartXAxis {
                            AxisMarks { value in
                                AxisValueLabel {
                                    if let v = value.as(Double.self) {
                                        Text("\(v, specifier: "%.0f")%")
                                            .font(.caption2)
                                    }
                                }
                            }
                        }
                        .frame(height: CGFloat(min(catNutrition.count, 8)) * 36)
                    }
                    .padding(16)
                    .background(Color.systemBackground, in: RoundedRectangle(cornerRadius: 14))
                }

                // Leaderboard
                let leaderboard = nutrition.leaderboard

                if !leaderboard.best.isEmpty {
                    VStack(alignment: .leading, spacing: 12) {
                        Text("Healthiest Purchases")
                            .font(.system(size: 17, weight: .bold))

                        ScrollView(.horizontal, showsIndicators: false) {
                            HStack(spacing: 10) {
                                ForEach(leaderboard.best) { item in
                                    nutritionLeaderboardCard(item: item)
                                }
                            }
                        }
                    }
                    .padding(16)
                    .background(Color.systemBackground, in: RoundedRectangle(cornerRadius: 14))
                }

                if !leaderboard.watch.isEmpty {
                    VStack(alignment: .leading, spacing: 12) {
                        HStack {
                            Text("Items to Consider")
                                .font(.system(size: 17, weight: .bold))
                            Spacer()
                        }
                        Text("You might want to explore alternatives for these frequently purchased items.")
                            .font(.caption)
                            .foregroundStyle(.secondary)

                        ScrollView(.horizontal, showsIndicators: false) {
                            HStack(spacing: 10) {
                                ForEach(leaderboard.watch) { item in
                                    nutritionLeaderboardCard(item: item)
                                }
                            }
                        }
                    }
                    .padding(16)
                    .background(Color.systemBackground, in: RoundedRectangle(cornerRadius: 14))
                }

                // Disclaimer
                HStack(alignment: .top, spacing: 8) {
                    Image(systemName: "info.circle")
                        .foregroundStyle(.secondary)
                        .font(.subheadline)
                    Text("Nutritional data is sourced from Open Food Facts and is estimated. This is for informational purposes only and is not a substitute for professional dietary advice.")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
                .padding(16)
                .background(Color.systemBackground.opacity(0.5), in: RoundedRectangle(cornerRadius: 14))
            } else if snapshot.nutrition != nil {
                // No data state
                VStack(spacing: 12) {
                    Image(systemName: "leaf")
                        .font(.system(size: 40))
                        .foregroundStyle(.tertiary)
                    Text("No nutrition data yet")
                        .font(.headline)
                    Text("Nutrition profiles will appear here once you scan receipts and items have been matched with Open Food Facts.")
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)
                }
                .padding(32)
                .frame(maxWidth: .infinity)
                .background(Color.systemBackground, in: RoundedRectangle(cornerRadius: 14))
            }
        }
    }

    private func nutritionLegendDot(color: Color, label: String, pct: Double) -> some View {
        HStack(spacing: 4) {
            Circle().fill(color).frame(width: 8, height: 8)
            Text("\(label) \(pct, specifier: "%.0f")%")
                .font(.caption)
                .foregroundStyle(.secondary)
        }
    }

    private func nutritionLeaderboardCard(item: AnalyticsService.ItemNutrition) -> some View {
        VStack(spacing: 6) {
            Text(item.emoji)
                .font(.title2)
            Text(item.name.prefix(12))
                .font(.caption)
                .lineLimit(1)
            Text(item.nutriScore.displayName)
                .font(.caption2)
                .fontWeight(.bold)
                .foregroundStyle(.white)
                .padding(.horizontal, 8)
                .padding(.vertical, 2)
                .background(Color(hex: item.nutriScore.colorHex), in: Capsule())
        }
        .frame(width: 80)
        .padding(.vertical, 8)
        .background(Color.secondarySystemBackground, in: RoundedRectangle(cornerRadius: 10))
    }

    // MARK: - Loyalty Points Section

    private var loyaltyPointsSection: some View {
        VStack(spacing: 16) {
            periodPicker

            if let summary = snapshot.loyalty {
                let totalPoints = summary.reduce(0) { $0 + $1.totalPoints }
                let totalValue = summary.map(\.totalValue).moneySum

                // Points overview card
                VStack(alignment: .leading, spacing: 12) {
                    HStack {
                        Text("Loyalty Points")
                            .font(.system(size: 17, weight: .bold))
                        Spacer()
                        Image(systemName: "star.fill")
                            .foregroundStyle(.yellow)
                    }

                    if summary.isEmpty {
                        Text("Link loyalty cards to receipts to track points")
                            .font(.system(size: 14))
                            .foregroundStyle(.secondary)
                            .padding(.vertical, 20)
                            .frame(maxWidth: .infinity)
                    } else {
                        HStack(spacing: 20) {
                            VStack(alignment: .leading, spacing: 2) {
                                Text("\(String(format: "%.0f", totalPoints))")
                                    .font(.system(size: 28, weight: .bold))
                                    .monospacedDigit()
                                Text("total points")
                                    .font(.system(size: 13))
                                    .foregroundStyle(.secondary)
                            }

                            VStack(alignment: .leading, spacing: 2) {
                                Text("\((totalValue / 100).asCurrency)")
                                    .font(.system(size: 28, weight: .bold))
                                    .monospacedDigit()
                                Text("estimated value")
                                    .font(.system(size: 13))
                                    .foregroundStyle(.secondary)
                            }
                        }

                        Divider()

                        // Per-card breakdown
                        ForEach(summary) { item in
                            HStack(spacing: 10) {
                                Text(item.emoji)
                                    .font(.system(size: 24))
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(item.cardName)
                                        .font(.system(size: 15, weight: .medium))
                                    Text("\(String(format: "%.0f", item.totalPoints)) \(item.pointsName)")
                                        .font(.system(size: 13))
                                        .foregroundStyle(.secondary)
                                }
                                Spacer()
                                Text("\((item.totalValue / 100).asCurrency)")
                                    .font(.system(size: 15, weight: .semibold))
                                    .monospacedDigit()
                            }
                        }
                    }
                }
                .padding(16)
                .background(Color.systemBackground, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            }

            // Points over time chart
            let pointsData = snapshot.loyaltySeries ?? []

            if pointsData.count >= 2 {
                VStack(alignment: .leading, spacing: 12) {
                    Text("Points Over Time")
                        .font(.system(size: 17, weight: .bold))

                    Chart(pointsData) { point in
                        BarMark(
                            x: .value("Date", point.date),
                            y: .value("Points", point.amount)
                        )
                        .foregroundStyle(Color.yellow.gradient)
                        .cornerRadius(4)
                    }
                    .frame(height: 180)
                    .chartYAxis {
                        AxisMarks(position: .leading) { value in
                            AxisGridLine(stroke: StrokeStyle(lineWidth: 0.5, dash: [4]))
                            AxisValueLabel {
                                if let v = value.as(Double.self) {
                                    Text("\(String(format: "%.0f", v))")
                                        .font(.system(size: 11))
                                }
                            }
                        }
                    }
                    .chartXAxis {
                        AxisMarks { value in
                            AxisValueLabel {
                                if let date = value.as(Date.self) {
                                    Text(date.formatted(.dateTime.month(.abbreviated).day()))
                                        .font(.system(size: 10))
                                }
                            }
                        }
                    }
                }
                .padding(16)
                .background(Color.systemBackground, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            }
        }
    }

    // MARK: - Household Section

    private var householdSection: some View {
        VStack(spacing: 16) {
            periodPicker

            if let breakdown = snapshot.household {
                let totalHousehold = breakdown.map(\.totalSpend).moneySum

                VStack(alignment: .leading, spacing: 12) {
                    HStack {
                        Text("Household Spending")
                            .font(.system(size: 17, weight: .bold))
                        Spacer()
                        Image(systemName: "person.2.fill")
                            .foregroundStyle(.secondary)
                    }

                    if breakdown.isEmpty {
                        Text("Assign household members to receipts to see breakdown")
                            .font(.system(size: 14))
                            .foregroundStyle(.secondary)
                            .padding(.vertical, 20)
                            .frame(maxWidth: .infinity)
                    } else {
                        // Bar chart
                        Chart(breakdown) { member in
                            BarMark(
                                x: .value("Member", member.memberName),
                                y: .value("Spend", member.totalSpend)
                            )
                            .foregroundStyle(Color(hex: member.colorHex).gradient)
                            .cornerRadius(6)
                            .annotation(position: .top) {
                                Text("\((member.totalSpend).asCurrencyWhole)")
                                    .font(.system(size: 11, weight: .medium))
                                    .foregroundStyle(.secondary)
                            }
                        }
                        .frame(height: 200)
                        .chartYAxis {
                            AxisMarks(position: .leading) { value in
                                AxisGridLine(stroke: StrokeStyle(lineWidth: 0.5, dash: [4]))
                                AxisValueLabel {
                                    if let v = value.as(Double.self) {
                                        Text("\((v).asCurrencyWhole)")
                                            .font(.system(size: 11))
                                    }
                                }
                            }
                        }

                        Divider()

                        // Contribution pie chart
                        if totalHousehold > 0 {
                            Chart(breakdown) { member in
                                SectorMark(
                                    angle: .value("Spend", member.totalSpend),
                                    innerRadius: .ratio(0.6),
                                    angularInset: 2
                                )
                                .foregroundStyle(Color(hex: member.colorHex))
                                .cornerRadius(4)
                            }
                            .frame(height: 180)
                        }

                        Divider()

                        // Per-member details
                        ForEach(breakdown) { member in
                            HStack(spacing: 10) {
                                Text(member.emoji)
                                    .font(.system(size: 24))
                                    .frame(width: 34, height: 34)
                                    .background(Color(hex: member.colorHex).opacity(0.15), in: Circle())

                                VStack(alignment: .leading, spacing: 2) {
                                    Text(member.memberName)
                                        .font(.system(size: 15, weight: .medium))
                                    HStack(spacing: 8) {
                                        Text("\(member.tripCount) trip\(member.tripCount == 1 ? "" : "s")")
                                        if let store = member.favouriteStore {
                                            Text("· \(store)")
                                        }
                                    }
                                    .font(.system(size: 13))
                                    .foregroundStyle(.secondary)
                                }

                                Spacer()

                                VStack(alignment: .trailing, spacing: 2) {
                                    Text("\((member.totalSpend).asCurrency)")
                                        .font(.system(size: 15, weight: .semibold))
                                        .monospacedDigit()
                                    if totalHousehold > 0 {
                                        Text("\(String(format: "%.0f", member.totalSpend / totalHousehold * 100))%")
                                            .font(.system(size: 13))
                                            .foregroundStyle(.secondary)
                                    }
                                }
                            }
                        }
                    }
                }
                .padding(16)
                .background(Color.systemBackground, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            }
        }
    }

    // MARK: - Spending Section

    private var spendingSection: some View {
        VStack(spacing: 16) {
            periodPicker

            // Spending chart
            let data = snapshot.spendSeries ?? []

            VStack(alignment: .leading, spacing: 12) {
                Text("Spending Over Time")
                    .font(.system(size: 17, weight: .bold))

                if snapshot.spendSeries == nil {
                    // Not loaded yet; reserve the chart's height to avoid a layout jump
                    Color.clear.frame(height: 220)
                } else if data.isEmpty {
                    Text("No receipt data for this period")
                        .font(.system(size: 14))
                        .foregroundStyle(.secondary)
                        .frame(height: 200)
                        .frame(maxWidth: .infinity)
                } else {
                    Chart(data) { point in
                        LineMark(
                            x: .value("Date", point.date),
                            y: .value("Amount", point.amount)
                        )
                        .foregroundStyle(accentColor)
                        .interpolationMethod(.catmullRom)

                        AreaMark(
                            x: .value("Date", point.date),
                            y: .value("Amount", point.amount)
                        )
                        .foregroundStyle(
                            LinearGradient(
                                colors: [accentColor.opacity(0.3), accentColor.opacity(0.05)],
                                startPoint: .top,
                                endPoint: .bottom
                            )
                        )
                        .interpolationMethod(.catmullRom)

                        PointMark(
                            x: .value("Date", point.date),
                            y: .value("Amount", point.amount)
                        )
                        .foregroundStyle(accentColor)
                        .symbolSize(30)
                        .annotation(position: .top, spacing: 6) {
                            Text("\((point.amount).asCurrencyWhole)")
                                .font(.system(size: 10, weight: .medium))
                                .foregroundStyle(.secondary)
                        }
                    }
                    .frame(height: 220)
                    .chartYAxis {
                        AxisMarks(position: .leading) { value in
                            AxisGridLine(stroke: StrokeStyle(lineWidth: 0.5, dash: [4]))
                            AxisValueLabel {
                                if let v = value.as(Double.self) {
                                    Text("\((v).asCurrencyWhole)")
                                        .font(.system(size: 11))
                                }
                            }
                        }
                    }
                    .chartXAxis {
                        AxisMarks { value in
                            AxisValueLabel {
                                if let date = value.as(Date.self) {
                                    Text(date.formatted(.dateTime.month(.abbreviated).day()))
                                        .font(.system(size: 10))
                                }
                            }
                        }
                    }
                }

                // Interval picker
                HStack(spacing: 6) {
                    ForEach(TimeInterval_.allCases) { interval in
                        Button {
                            withAnimation { selectedInterval = interval }
                        } label: {
                            Text(interval.label)
                                .font(.system(size: 12, weight: .medium))
                                .padding(.horizontal, 10)
                                .padding(.vertical, 5)
                                .background(
                                    selectedInterval == interval
                                        ? accentColor.opacity(0.15) : Color.clear,
                                    in: Capsule()
                                )
                                .foregroundStyle(
                                    selectedInterval == interval ? accentColor : .secondary
                                )
                        }
                        .buttonStyle(.plain)
                    }
                }
            }
            .padding(16)
            .background(Color.systemBackground, in: RoundedRectangle(cornerRadius: 14, style: .continuous))

            // Price changes
            priceChangesCard
        }
    }

    private var priceChangesCard: some View {
        let changes = snapshot.priceChanges ?? []

        return Group {
            if !changes.isEmpty {
                VStack(alignment: .leading, spacing: 12) {
                    Text("Price Changes")
                        .font(.system(size: 17, weight: .bold))

                    ForEach(changes) { change in
                        HStack(spacing: 10) {
                            Text(change.emoji)
                                .font(.system(size: 24))
                            VStack(alignment: .leading, spacing: 2) {
                                Text(change.name.capitalized)
                                    .font(.system(size: 15, weight: .medium))
                                Text("\((change.oldPrice).asCurrency) → \((change.newPrice).asCurrency)")
                                    .font(.system(size: 13))
                                    .foregroundStyle(.secondary)
                            }
                            Spacer()
                            HStack(spacing: 3) {
                                Image(systemName: change.changePercent > 0 ? "arrow.up" : "arrow.down")
                                Text("\(String(format: "%.0f", abs(change.changePercent)))%")
                            }
                            .font(.system(size: 14, weight: .semibold))
                            .foregroundStyle(change.changePercent > 0 ? .red : .green)
                        }
                        if change.id != changes.last?.id {
                            Divider()
                        }
                    }
                }
                .padding(16)
                .background(Color.systemBackground, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            }
        }
    }

    // MARK: - Categories Section

    private var categoriesSection: some View {
        VStack(spacing: 16) {
            periodPicker

            if let breakdown = snapshot.categories {
                VStack(alignment: .leading, spacing: 12) {
                    Text("Spending by Category")
                        .font(.system(size: 17, weight: .bold))

                    if breakdown.isEmpty {
                        Text("No data for this period")
                            .font(.system(size: 14))
                            .foregroundStyle(.secondary)
                            .padding(.vertical, 40)
                            .frame(maxWidth: .infinity)
                    } else {
                        Chart(breakdown) { item in
                            SectorMark(
                                angle: .value("Amount", item.amount),
                                innerRadius: .ratio(0.6),
                                angularInset: 2
                            )
                            .foregroundStyle(item.category.color)
                            .cornerRadius(4)
                        }
                        .frame(height: 220)

                        // Legend
                        ForEach(breakdown) { item in
                            HStack(spacing: 10) {
                                Circle()
                                    .fill(item.category.color)
                                    .frame(width: 12, height: 12)
                                Text("\(item.category.emoji) \(item.category.displayName)")
                                    .font(.system(size: 14, weight: .medium))
                                Spacer()
                                Text("\((item.amount).asCurrency)")
                                    .font(.system(size: 14))
                                    .monospacedDigit()
                                Text("\(String(format: "%.0f", item.percentage))%")
                                    .font(.system(size: 13))
                                    .foregroundStyle(.secondary)
                                    .frame(width: 36, alignment: .trailing)
                            }
                        }
                    }
                }
                .padding(16)
                .background(Color.systemBackground, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            }
        }
    }

    // MARK: - Stores Section

    private var storesSection: some View {
        VStack(spacing: 16) {
            periodPicker

            if let stores = snapshot.stores {
                VStack(alignment: .leading, spacing: 12) {
                    Text("Store Comparison")
                        .font(.system(size: 17, weight: .bold))

                    if stores.isEmpty {
                        Text("No data for this period")
                            .font(.system(size: 14))
                            .foregroundStyle(.secondary)
                            .padding(.vertical, 40)
                            .frame(maxWidth: .infinity)
                    } else {
                        Chart(stores) { store in
                            BarMark(
                                x: .value("Store", store.store),
                                y: .value("Average", store.averageSpend)
                            )
                            .foregroundStyle(accentColor.gradient)
                            .cornerRadius(6)
                            .annotation(position: .top) {
                                Text("\((store.averageSpend).asCurrencyWhole)")
                                    .font(.system(size: 11, weight: .medium))
                                    .foregroundStyle(.secondary)
                            }
                        }
                        .frame(height: 200)
                        .chartYAxis {
                            AxisMarks(position: .leading) { value in
                                AxisGridLine(stroke: StrokeStyle(lineWidth: 0.5, dash: [4]))
                                AxisValueLabel {
                                    if let v = value.as(Double.self) {
                                        Text("\((v).asCurrencyWhole)")
                                            .font(.system(size: 11))
                                    }
                                }
                            }
                        }

                        // Store details
                        ForEach(stores) { store in
                            HStack(spacing: 10) {
                                Text("🏪")
                                    .font(.system(size: 24))
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(store.store)
                                        .font(.system(size: 15, weight: .medium))
                                    Text("\(store.tripCount) visit\(store.tripCount == 1 ? "" : "s")")
                                        .font(.system(size: 13))
                                        .foregroundStyle(.secondary)
                                }
                                Spacer()
                                VStack(alignment: .trailing, spacing: 2) {
                                    Text("\((store.totalSpend).asCurrency)")
                                        .font(.system(size: 15, weight: .semibold))
                                        .monospacedDigit()
                                    Text("avg \((store.averageSpend).asCurrency)/trip")
                                        .font(.system(size: 12))
                                        .foregroundStyle(.tertiary)
                                }
                            }
                            if store.id != stores.last?.id {
                                Divider()
                            }
                        }
                    }
                }
                .padding(16)
                .background(Color.systemBackground, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            }
        }
    }

    // MARK: - Items Section

    private var itemsSection: some View {
        VStack(spacing: 16) {
            periodPicker

            if let items = snapshot.items {
                // Top items
                let topItems = items.topItems

                VStack(alignment: .leading, spacing: 12) {
                    Text("Most Purchased")
                        .font(.system(size: 17, weight: .bold))

                    if topItems.isEmpty {
                        Text("No data for this period")
                            .font(.system(size: 14))
                            .foregroundStyle(.secondary)
                            .padding(.vertical, 20)
                            .frame(maxWidth: .infinity)
                    } else {
                        ForEach(Array(topItems.enumerated()), id: \.element.id) { index, item in
                            HStack(spacing: 12) {
                                Text("\(index + 1)")
                                    .font(.system(size: 14, weight: .bold))
                                    .foregroundStyle(.secondary)
                                    .frame(width: 20)

                                Text(item.emoji)
                                    .font(.system(size: 24))

                                VStack(alignment: .leading, spacing: 2) {
                                    Text(item.name.capitalized)
                                        .font(.system(size: 15, weight: .medium))
                                    Text("Bought \(item.count) time\(item.count == 1 ? "" : "s")")
                                        .font(.system(size: 13))
                                        .foregroundStyle(.secondary)
                                }

                                Spacer()

                                Text("\((item.totalSpend).asCurrency)")
                                    .font(.system(size: 15, weight: .semibold))
                                    .monospacedDigit()
                            }
                            if index < topItems.count - 1 {
                                Divider().padding(.leading, 56)
                            }
                        }
                    }
                }
                .padding(16)
                .background(Color.systemBackground, in: RoundedRectangle(cornerRadius: 14, style: .continuous))

                // Shopping Frequency (from check-offs, enriched with receipts)
                shoppingFrequencyCard(items.frequency)
            }

            // Item search
            VStack(alignment: .leading, spacing: 12) {
                Text("Item Lookup")
                    .font(.system(size: 17, weight: .bold))

                TextField("Search for an item...", text: $itemSearchText)
                    .textFieldStyle(.roundedBorder)

                if !itemSearchText.isEmpty, let lookup = itemLookup {
                    let receiptStats = lookup.receiptStats
                    let checkOffStats = lookup.checkOffStats

                    if let stats = receiptStats {
                        itemStatsView(stats, priceHistory: lookup.priceHistory)
                    } else if let checkOff = checkOffStats {
                        checkOffItemStatsView(checkOff)
                    } else {
                        Text("No purchase data found for \"\(itemSearchText)\"")
                            .font(.system(size: 14))
                            .foregroundStyle(.secondary)
                    }

                    // Show check-off frequency below receipt stats when both exist
                    if receiptStats != nil, let checkOff = checkOffStats {
                        Divider()
                        checkOffItemStatsView(checkOff)
                    }
                }
            }
            .padding(16)
            .background(Color.systemBackground, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        }
    }

    private func itemStatsView(_ stats: ItemStats, priceHistory: [(date: Date, price: Double)]) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                Text(stats.emoji)
                    .font(.system(size: 32))
                Text(stats.name.capitalized)
                    .font(.system(size: 18, weight: .bold))
                Spacer()
            }

            LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible())], spacing: 12) {
                statCell(title: "Avg Price", value: "\((stats.averagePrice).asCurrency)")
                statCell(title: "Times Bought", value: "\(stats.purchaseCount)")
                statCell(title: "Price Range", value: "\((stats.minPrice).asCurrency)–\((stats.maxPrice).asCurrency)")
                statCell(title: "Total Spent", value: "\((stats.totalSpend).asCurrency)")

                if let days = stats.averageDaysBetween {
                    statCell(title: "Buy Every", value: "\(Int(days)) days")
                }
                statCell(title: "Avg Qty", value: "\(String(format: "%.1f", stats.averageQuantity))")

                if let store = stats.cheapestStore {
                    statCell(title: "Cheapest At", value: store)
                }
            }

            // Price history chart for this item
            if priceHistory.count >= 2 {
                Text("Price History")
                    .font(.system(size: 15, weight: .semibold))
                    .padding(.top, 4)

                Chart(priceHistory.indices, id: \.self) { i in
                    LineMark(
                        x: .value("Date", priceHistory[i].date),
                        y: .value("Price", priceHistory[i].price)
                    )
                    .foregroundStyle(accentColor)
                    .interpolationMethod(.catmullRom)

                    PointMark(
                        x: .value("Date", priceHistory[i].date),
                        y: .value("Price", priceHistory[i].price)
                    )
                    .foregroundStyle(accentColor)
                    .symbolSize(20)
                }
                .frame(height: 120)
                .chartYAxis {
                    AxisMarks(position: .leading) { value in
                        AxisValueLabel {
                            if let v = value.as(Double.self) {
                                Text("\((v).asCurrency)")
                                    .font(.system(size: 10))
                            }
                        }
                    }
                }
            }
        }
    }

    // MARK: Shopping Frequency Card

    private func shoppingFrequencyCard(_ frequencyItems: [AnalyticsService.CheckOffFrequencyItem]) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Shopping Frequency")
                .font(.system(size: 17, weight: .bold))

            if frequencyItems.isEmpty {
                Text("Check off items while shopping to see frequency data")
                    .font(.system(size: 14))
                    .foregroundStyle(.secondary)
                    .padding(.vertical, 20)
                    .frame(maxWidth: .infinity)
            } else {
                ForEach(Array(frequencyItems.enumerated()), id: \.element.id) { index, item in
                    HStack(spacing: 12) {
                        Text("\(index + 1)")
                            .font(.system(size: 14, weight: .bold))
                            .foregroundStyle(.secondary)
                            .frame(width: 20)

                        Text(item.emoji)
                            .font(.system(size: 24))

                        VStack(alignment: .leading, spacing: 2) {
                            Text(item.name.capitalized)
                                .font(.system(size: 15, weight: .medium))

                            HStack(spacing: 4) {
                                Text("Bought \(item.checkOffCount) time\(item.checkOffCount == 1 ? "" : "s")")
                                    .font(.system(size: 13))
                                    .foregroundStyle(.secondary)

                                if let days = item.averageDaysBetween, days > 0 {
                                    Text("· Every \(Int(days))d")
                                        .font(.system(size: 12, weight: .medium))
                                        .foregroundStyle(.tertiary)
                                }
                            }
                        }

                        Spacer()

                        if let price = item.averagePrice {
                            Text("\((price).asCurrency)")
                                .font(.system(size: 15, weight: .semibold))
                                .monospacedDigit()
                        }
                    }
                    if index < frequencyItems.count - 1 {
                        Divider().padding(.leading, 56)
                    }
                }
            }
        }
        .padding(16)
        .background(Color.systemBackground, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
    }

    // MARK: Check-Off Item Stats

    private func checkOffItemStatsView(_ item: AnalyticsService.CheckOffFrequencyItem) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                Text(item.emoji)
                    .font(.system(size: 32))
                Text(item.name.capitalized)
                    .font(.system(size: 18, weight: .bold))
                Spacer()
            }

            LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible())], spacing: 12) {
                statCell(title: "Times Bought", value: "\(item.checkOffCount)")

                if let days = item.averageDaysBetween {
                    statCell(title: "Buy Every", value: "\(Int(days)) days")
                }

                if let price = item.averagePrice {
                    statCell(title: "Avg Price", value: "\((price).asCurrency)")
                }

                if let qty = item.averageQuantity {
                    statCell(title: "Avg Qty", value: "\(String(format: "%.1f", qty))")
                }

                if let store = item.cheapestStore {
                    statCell(title: "Cheapest At", value: store)
                }

                if let last = item.lastCheckedOff {
                    statCell(title: "Last Bought", value: last.formatted(date: .abbreviated, time: .omitted))
                }
            }
        }
    }

    private func statCell(title: String, value: String) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(title)
                .font(.system(size: 12))
                .foregroundStyle(.secondary)
            Text(value)
                .font(.system(size: 16, weight: .semibold))
                .monospacedDigit()
                .lineLimit(1)
                .minimumScaleFactor(0.8)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(10)
        .background(Color.systemGroupedBackground, in: RoundedRectangle(cornerRadius: 8))
    }

    // MARK: - Snapshot Types

    /// Inputs for the per-section results; `.task(id:)` recomputes when any change.
    private struct SectionKey: Equatable {
        let section: AnalyticsSection
        let period: TimePeriod
        let dataToken: Int
    }

    /// Inputs for the interval-bucketed series, kept separate so switching
    /// interval doesn't redo the section's other aggregations.
    private struct SeriesKey: Equatable {
        let section: AnalyticsSection
        let period: TimePeriod
        let interval: TimeInterval_
        let dataToken: Int
    }

    private struct ItemLookupKey: Equatable {
        let text: String
        let period: TimePeriod
        let dataToken: Int
    }

    private struct OverviewData {
        let monthTotal: Double
        let monthTrips: Int
        let lastMonthTotal: Double
        let yearStart: Date
        let yearTotal: Double
        let topMonth: SpendingPoint?
        let monthlyLoyaltyPoints: Double
    }

    private struct ItemsData {
        let topItems: [TopItem]
        let frequency: [AnalyticsService.CheckOffFrequencyItem]
    }

    private struct NutritionData {
        let summary: AnalyticsService.NutritionSummary?
        let categoryNutrition: [AnalyticsService.CategoryNutrition]
        let leaderboard: (best: [AnalyticsService.ItemNutrition], watch: [AnalyticsService.ItemNutrition])
    }

    private struct ItemLookup {
        let receiptStats: ItemStats?
        let priceHistory: [(date: Date, price: Double)]
        let checkOffStats: AnalyticsService.CheckOffFrequencyItem?
    }

    /// Cached analytics results. Each section keeps its last result so revisiting
    /// it shows data immediately while a refresh runs; `nil` means never loaded.
    private struct AnalyticsSnapshot {
        var overview: OverviewData?
        var priceChanges: [PriceChange]?
        var categories: [CategorySpend]?
        var stores: [StoreSpend]?
        var items: ItemsData?
        var nutrition: NutritionData?
        var loyalty: [AnalyticsService.LoyaltyPointsSummary]?
        var household: [AnalyticsService.MemberSpend]?

        var spendSeries: [SpendingPoint]?
        var nutriScoreTrend: [AnalyticsService.NutriScorePoint]?
        var loyaltySeries: [SpendingPoint]?

        var lastSectionKey: SectionKey?
        var lastSeriesKey: SeriesKey?
    }
}

// MARK: - Supporting Types

enum AnalyticsSection: String, CaseIterable, Identifiable {
    case overview, spending, categories, stores, items, nutrition, loyaltyPoints, household

    var id: String { rawValue }

    var label: String {
        switch self {
        case .overview:       return "Overview"
        case .spending:       return "Spending"
        case .categories:     return "Categories"
        case .stores:         return "Stores"
        case .items:          return "Items"
        case .nutrition:      return "Nutrition"
        case .loyaltyPoints:  return "Points"
        case .household:      return "Household"
        }
    }

    var icon: String {
        switch self {
        case .overview:       return "chart.bar.fill"
        case .spending:       return "chart.line.uptrend.xyaxis"
        case .categories:     return "chart.pie.fill"
        case .stores:         return "building.2.fill"
        case .items:          return "basket.fill"
        case .nutrition:      return "leaf.fill"
        case .loyaltyPoints:  return "star.fill"
        case .household:      return "person.2.fill"
        }
    }
}

enum TimePeriod: String, CaseIterable, Identifiable {
    case oneWeek, oneMonth, threeMonths, sixMonths, oneYear, all

    var id: String { rawValue }

    var label: String {
        switch self {
        case .oneWeek:     return "1W"
        case .oneMonth:    return "1M"
        case .threeMonths: return "3M"
        case .sixMonths:   return "6M"
        case .oneYear:     return "1Y"
        case .all:         return "All"
        }
    }

    var dateRange: (start: Date, end: Date) {
        let now = Date.now
        let calendar = Calendar.current
        let start: Date
        switch self {
        case .oneWeek:     start = calendar.date(byAdding: .weekOfYear, value: -1, to: now) ?? now
        case .oneMonth:    start = calendar.date(byAdding: .month, value: -1, to: now) ?? now
        case .threeMonths: start = calendar.date(byAdding: .month, value: -3, to: now) ?? now
        case .sixMonths:   start = calendar.date(byAdding: .month, value: -6, to: now) ?? now
        case .oneYear:     start = calendar.date(byAdding: .year, value: -1, to: now) ?? now
        case .all:         start = .distantPast
        }
        return (start, now)
    }
}

// Using TimeInterval_ to avoid conflict with Foundation.TimeInterval
enum TimeInterval_: String, CaseIterable, Identifiable {
    case daily, weekly, monthly

    var id: String { rawValue }

    var label: String {
        switch self {
        case .daily:   return "Daily"
        case .weekly:  return "Weekly"
        case .monthly: return "Monthly"
        }
    }

    var calendarComponent: Calendar.Component {
        switch self {
        case .daily:   return .day
        case .weekly:  return .weekOfYear
        case .monthly: return .month
        }
    }
}

// MARK: - Preview

#Preview("Analytics") {
    NavigationStack {
        AnalyticsView()
    }
    .modelContainer(.preview)
}
