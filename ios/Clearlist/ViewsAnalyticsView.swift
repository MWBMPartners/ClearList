//
//  ViewsAnalyticsView.swift
//  Clearlist
//
//  Created by Xavi Manasse on 25/02/2026.
//

import SwiftUI
import SwiftData
import Charts
import Combine

// MARK: - Analytics View

/// Insights by itself: V2's answer to anything that asks for the Analytics tab, and "View Insights" on a grocery list.
struct InsightsSheet: View {
    var section: AnalyticsSection = .overview
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            AnalyticsView(section: section, title: "Insights")
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) { BarButton("Done", systemImage: "checkmark") { dismiss() } }
                }
        }
        .appStyled()
        .accessibilityIdentifier("insights")
    }
}

struct AnalyticsView: View {

    @Environment(\.modelContext) private var modelContext

    @Query(sort: \Receipt.receiptDate, order: .reverse)
    private var allReceipts: [Receipt]

    @Query(sort: \LoyaltyCard.createdAt) private var loyaltyCards: [LoyaltyCard]
    @Query(sort: \HouseholdMember.createdAt) private var householdMembers: [HouseholdMember]
    @Query(sort: \TrackedBasket.createdAt, order: .reverse) private var trackedBaskets: [TrackedBasket]

    @State private var selectedPeriod: TimePeriod = .threeMonths
    @State private var selectedInterval: TimeInterval_ = .weekly
    @State private var selectedSection: AnalyticsSection
    @State private var showReceiptScanner = false
    @State private var showExportSheet = false
    @State private var itemSearchText = ""
    @State private var snapshot = AnalyticsSnapshot()
    @State private var itemLookup: ItemLookup?
    @State private var saveRevision = 0
    /// The cards' width (the screen less its margins): wide spaces set cards
    /// and figures out in more columns.
    @State private var contentWidth: CGFloat = 0
    /// Observed so amounts redraw in a newly chosen currency; this tab stays alive while Settings changes it.
    @AppStorage(CurrencyFormat.defaultsKey, store: CurrencyFormat.sharedDefaults) private var currencySetting = ""

    /// "Insights" in V2, where this is no longer a tab (docs/clearlist-v2/ARCHITECTURE.md A4).
    private let title: LocalizedStringKey

    init(section: AnalyticsSection = .overview, title: LocalizedStringKey = "Analytics") {
        _selectedSection = State(initialValue: section)
        self.title = title
    }

    private let accentColor = AppTheme.brand
    /// The edge the system's bars stand on (iPhone Duo), nil across the top.
    @Environment(\.verticalBarEdge) private var verticalBarEdge
    /// The Lists/Analytics switch for the custom styles' rail (from ContentView).
    @Environment(\.styleRailTabs) private var railTabs

    /// Changes when the analytics inputs may have: rows added or removed (including by
    /// iCloud, via the queries) or a local save touching analytics models. Constant-time,
    /// so a body evaluation (every Item Lookup keystroke) reads no receipt.
    private var dataToken: DataToken {
        DataToken(
            receipts: allReceipts.count,
            cards: loyaltyCards.count,
            members: householdMembers.count,
            revision: saveRevision
        )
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
                    message: "Ask Siri about your spending — try \"My grocery spending in ClearList\"",
                    dismissKey: "clearlist.ai.hint.analytics.dismissed"
                )

                sectionPicker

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
            .id(currencySetting)
        }
        .onGeometryChange(for: CGFloat.self) { $0.size.width - 32 } action: { contentWidth = $0 }
        .background(Theme.current.canvas)
        .navigationTitle(title)
        .toolbar { analyticsToolbar }
        .styleRail(tabs: railTabs) {
            StyleIconButton(systemName: "square.and.arrow.up", label: "Export Spending") { showExportSheet = true }
            NavigationLink {
                Pushed { ReceiptsHistoryView().styleTabBarVisibility() }
            } label: {
                StyleIconLabel(systemName: "doc.text")
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Receipts")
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
        .onReceive(NotificationCenter.default.publisher(for: ModelContext.didSave).receive(on: RunLoop.main)) { note in
            if AnalyticsService.touchesAnalyticsData(note) { saveRevision &+= 1 }
        }
    }

    // MARK: - Toolbar

    /// Export and Receipts: Native's as the bar's own items from iOS 27 (an
    /// icon and a title each, so a bar standing down the side can show them);
    /// one item as before on iOS 26 and in the other styles, which stand them
    /// in their rail instead while the bars run down the side (iPhone Duo).
    @ToolbarContentBuilder
    private var analyticsToolbar: some ToolbarContent {
        #if canImport(UIKit)
        if Theme.current.style == .native {
            if #available(iOS 27.0, *) {
                ToolbarItem(placement: .topBarTrailing) {
                    Button { showExportSheet = true } label: {
                        Label("Export Spending", systemImage: "square.and.arrow.up")
                    }
                    .accessibilityLabel("Export Spending")
                }
                ToolbarItem(placement: .topBarTrailing) {
                    NavigationLink {
                        Pushed { ReceiptsHistoryView().styleTabBarVisibility() }
                    } label: {
                        Label("Receipts", systemImage: "doc.text")
                    }
                }
            } else {
                ToolbarItem(placement: .topBarTrailing) { toolbarButtons }
            }
        } else if StyleBarPlacement.resolve(style: Theme.current.style, verticalEdge: verticalBarEdge) == .bottom {
            ToolbarItem(placement: .topBarTrailing) { toolbarButtons }
        }
        #else
        ToolbarItem(placement: .automatic) { toolbarButtons }
        #endif
    }

    private var toolbarButtons: some View {
        HStack(spacing: 16) {
            Button { showExportSheet = true } label: {
                Image(systemName: "square.and.arrow.up")
            }
            .accessibilityLabel("Export Spending")
            NavigationLink {
                Pushed { ReceiptsHistoryView().styleTabBarVisibility() }
            } label: {
                Image(systemName: "doc.text")
            }
            .accessibilityLabel("Receipts")
        }
    }

    // MARK: - Snapshot Loading

    /// Every refresh aggregates the `@Query` receipts in memory: no receipt fetches.
    private func refreshSection(_ key: SectionKey) {
        let range = key.period.dateRange
        let receipts = AnalyticsService.receipts(allReceipts, from: range.start, to: range.end)
        let animated = snapshot.lastSectionKey.map { $0.period != key.period } ?? false

        switch key.section {
        case .overview:
            let overview = AnalyticsService.overview(allReceipts, cards: loyaltyCards)
            apply(animated) { snapshot.overview = overview }
        case .spending:
            let changes = Array(AnalyticsService.priceChanges(receipts).prefix(5))
            apply(animated) { snapshot.priceChanges = changes }
        case .categories:
            let breakdown = AnalyticsService.categoryBreakdown(receipts)
            apply(animated) { snapshot.categories = breakdown }
        case .stores:
            let stores = AnalyticsService.storeComparison(receipts)
            apply(animated) { snapshot.stores = stores }
        case .items:
            let items = ItemsData(
                topItems: AnalyticsService.topItems(receipts, limit: 10),
                frequency: AnalyticsService.checkOffFrequency(
                    receipts, limit: 10, from: range.start, to: range.end, in: modelContext
                )
            )
            apply(animated) { snapshot.items = items }
        case .nutrition:
            let nutrition = NutritionData(report: AnalyticsService.nutritionReport(receipts, in: modelContext))
            apply(animated) { snapshot.nutrition = nutrition }
        case .loyaltyPoints:
            let summary = AnalyticsService.loyaltyPointsSummary(receipts, cards: loyaltyCards)
            apply(animated) { snapshot.loyalty = summary }
        case .household:
            let breakdown = AnalyticsService.householdBreakdown(receipts, members: householdMembers)
            apply(animated) { snapshot.household = breakdown }
        }
        snapshot.lastSectionKey = key
    }

    private func refreshSeries(_ key: SeriesKey) {
        let range = key.period.dateRange
        let receipts = AnalyticsService.receipts(allReceipts, from: range.start, to: range.end)
        let component = key.interval.calendarComponent
        let animated = snapshot.lastSeriesKey.map {
            $0.period != key.period || $0.interval != key.interval
        } ?? false

        switch key.section {
        case .spending:
            let data = AnalyticsService.spendOverTime(receipts, interval: component)
            apply(animated) { snapshot.spendSeries = data }
        case .nutrition:
            let trend = AnalyticsService.nutriScoreTrend(receipts, interval: component, in: modelContext)
            apply(animated) { snapshot.nutriScoreTrend = trend }
        case .loyaltyPoints:
            let pointsData = AnalyticsService.loyaltyPointsOverTime(receipts, interval: component, cards: loyaltyCards)
            apply(animated) { snapshot.loyaltySeries = pointsData }
        default:
            break
        }
        snapshot.lastSeriesKey = key
    }

    /// One `PurchaseHistory` fetch per debounced keystroke; receipts come from the query.
    private func refreshItemLookup(_ key: ItemLookupKey) async {
        guard !key.text.isEmpty else {
            itemLookup = nil
            return
        }
        // Debounce keystrokes; a newer key cancels this task during the sleep.
        try? await Task.sleep(for: .milliseconds(250))
        guard !Task.isCancelled else { return }

        // "milk" finds "semi skimmed milk": the query resolves to the best known name
        // containing it, separately for receipt lines and for check-offs.
        let historyQuery = key.text.lowercased().trimmingCharacters(in: .whitespacesAndNewlines)
        let receiptQuery = ProductName.canonical(key.text)
        let receiptKey = AnalyticsService.bestNameMatch(
            for: receiptQuery, in: AnalyticsService.receiptNameCounts(allReceipts)
        )
        let historyKey = AnalyticsService.bestNameMatch(
            for: historyQuery, in: AnalyticsService.checkOffNameCounts(containing: historyQuery, in: modelContext)
        )
        let range = key.period.dateRange
        let receiptStats = receiptKey.flatMap { AnalyticsService.itemStats(allReceipts, normalizedName: $0) }
        let priceHistory = receiptStats.map {
            AnalyticsService.itemPriceHistory(
                AnalyticsService.receipts(allReceipts, from: range.start, to: range.end),
                normalizedName: $0.name
            )
        } ?? []
        let checkOffStats = historyKey.flatMap {
            AnalyticsService.checkOffItemDetail(normalizedName: $0, receipts: allReceipts, in: modelContext)
        }

        itemLookup = ItemLookup(
            receiptStats: receiptStats,
            priceHistory: priceHistory,
            checkOffStats: checkOffStats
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
                                .appFont(size: 12)
                            Text(section.label)
                                .appFont(size: 14, weight: .medium)
                        }
                        .padding(.horizontal, 14)
                        .padding(.vertical, 8)
                        .background(
                            selectedSection == section ? Theme.current.accentFill : Theme.current.field,
                            in: Capsule()
                        )
                        .foregroundStyle(selectedSection == section ? Theme.current.onAccentFill : Theme.current.text)
                        .frame(minWidth: 44, minHeight: 44)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(selectedSection == section ? .isSelected : [])
                }
            }
        }
    }

    // MARK: Period Picker

    private var periodPicker: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            PillPicker(selection: $selectedPeriod, options: TimePeriod.allCases, label: \.label, accent: accentColor)
        }
    }

    // MARK: Interval Picker

    /// Bucket size shared by the spending, Nutri-Score and points charts.
    private var intervalPicker: some View {
        PillPicker(selection: $selectedInterval, options: TimeInterval_.allCases, label: \.label,
                   accent: accentColor, isSmall: true)
    }

    // MARK: - Overview Section

    private var overviewSection: some View {
        VStack(spacing: 16) {
            // One column on a phone; side by side, two to a row, where they fit.
            AdaptiveCardGrid(width: contentWidth, minimum: 320, spacing: 16) {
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
                    .appFont(size: 22)
                    .foregroundStyle(.yellow)
                    .frame(minWidth: 36)

                VStack(alignment: .leading, spacing: 2) {
                    Text("Loyalty Points")
                        .appFont(size: 15, weight: .semibold)
                        .foregroundStyle(Color.primary)
                    Text("\(String(format: "%.0f", totalPoints)) points this month")
                        .appFont(size: 13)
                        .foregroundStyle(.secondary)
                }

                Spacer()

                Image(systemName: "chevron.right")
                    .appFont(size: 13, weight: .semibold)
                    .foregroundStyle(.quaternary)
            }
            .analyticsCard(padding: 14)
        }
        .buttonStyle(.tactile)
    }

    private var basketTrackerCard: some View {
        NavigationLink {
            Pushed { BasketTrackerView().styleTabBarVisibility() }
        } label: {
            HStack(spacing: 12) {
                Image(systemName: "basket.fill")
                    .appFont(size: 22)
                    .foregroundStyle(accentColor)
                    .frame(minWidth: 36)

                VStack(alignment: .leading, spacing: 2) {
                    Text("Basket Tracker")
                        .appFont(size: 15, weight: .semibold)
                        .foregroundStyle(Color.primary)
                    Text("^[\(trackedBaskets.count) basket](inflect: true) tracked")
                        .appFont(size: 13)
                        .foregroundStyle(.secondary)
                }

                Spacer()

                Image(systemName: "chevron.right")
                    .appFont(size: 13, weight: .semibold)
                    .foregroundStyle(.quaternary)
            }
            .analyticsCard(padding: 14)
        }
        .buttonStyle(.tactile)
    }

    private func thisMonthCard(_ overview: AnalyticsService.Overview) -> some View {
        let monthTotal = overview.monthTotal
        let monthTrips = overview.monthTrips
        let avgPerTrip = monthTrips > 0 ? monthTotal / Double(monthTrips) : 0

        // Comparison with the same point last month
        let lastMonthTotal = overview.lastMonthToDateTotal
        let changePercent = lastMonthTotal > 0 ? ((monthTotal - lastMonthTotal) / lastMonthTotal) * 100 : 0

        return VStack(alignment: .leading, spacing: 12) {
            HStack {
                Text("This Month")
                    .appFont(size: 15, weight: .semibold)
                Spacer()
                Image(systemName: "calendar")
                    .foregroundStyle(.secondary)
            }

            HStack(alignment: .firstTextBaseline, spacing: 8) {
                Text("\((monthTotal).asCurrency)")
                    .appFont(size: 34, weight: .bold)
                    .monospacedDigit()

                if lastMonthTotal > 0 {
                    // Cap the label so a tiny last-month baseline can't render
                    // an absurd value like "39900%".
                    let changeText = abs(changePercent) >= 1000 ? "999%+" : "\(String(format: "%.0f", abs(changePercent)))%"
                    // A rise in the warning colour, a fall with a green arrow: red and green text don't pass contrast.
                    HStack(spacing: 4) {
                        Image(systemName: changePercent >= 0 ? "arrow.up.right" : "arrow.down.right")
                            .foregroundStyle(changePercent >= 0 ? Color.warningText : Color.green)
                        Text(changeText)
                    }
                    .appFont(size: 13, weight: .semibold)
                    .foregroundStyle(changePercent >= 0 ? Color.warningText : Color.primary)
                    .padding(.horizontal, 8)
                    .padding(.vertical, 4)
                    .background(
                        (changePercent >= 0 ? Color.orange : Color.green).opacity(0.12),
                        in: Capsule()
                    )
                    // VoiceOver reads it as one phrase, the direction in words.
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel(changePercent >= 0 ? "Up \(changeText)" : "Down \(changeText)")
                }
            }

            HStack(spacing: 20) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("\(monthTrips)")
                        .appFont(size: 20, weight: .bold)
                    Text("shops")
                        .appFont(size: 13)
                        .foregroundStyle(.secondary)
                }

                VStack(alignment: .leading, spacing: 2) {
                    Text("\((avgPerTrip).asCurrency)")
                        .appFont(size: 20, weight: .bold)
                        .monospacedDigit()
                    Text("average per shop")
                        .appFont(size: 13)
                        .foregroundStyle(.secondary)
                }
            }
        }
        .analyticsCard()
    }

    private func thisYearCard(_ overview: AnalyticsService.Overview) -> some View {
        let yearTotal = overview.yearTotal
        let avgMonthly = yearTotal / Double(max(1, overview.monthsThisYear))
        let topMonth = overview.topMonth

        return VStack(alignment: .leading, spacing: 12) {
            HStack {
                Text("This Year")
                    .appFont(size: 15, weight: .semibold)
                Spacer()
                Image(systemName: "chart.line.uptrend.xyaxis")
                    .foregroundStyle(.secondary)
            }

            Text("\((yearTotal).asCurrency)")
                .appFont(size: 28, weight: .bold)
                .monospacedDigit()

            HStack(spacing: 20) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("\((avgMonthly).asCurrencyWhole)")
                        .appFont(size: 18, weight: .bold)
                        .monospacedDigit()
                    Text("average per month")
                        .appFont(size: 13)
                        .foregroundStyle(.secondary)
                }

                if let topMonth {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("\((topMonth.amount).asCurrencyWhole)")
                            .appFont(size: 18, weight: .bold)
                            .monospacedDigit()
                        Text("highest (\(topMonth.date.formatted(.dateTime.month(.abbreviated))))")
                            .appFont(size: 13)
                            .foregroundStyle(.secondary)
                    }
                }
            }
        }
        .analyticsCard()
    }

    /// No receipts yet: the app's empty state, as Receipts draws it.
    private var emptyAnalyticsCard: some View {
        ContentUnavailableView {
            Label("No Receipts Yet", systemImage: "chart.bar.xaxis")
        } description: {
            Text("Scan receipts to unlock analytics.")
        } actions: {
            Button { showReceiptScanner = true } label: {
                Label("Scan Receipt…", systemImage: "camera.fill")
            }
            .prominentButton()
        }
    }

    // MARK: - Nutrition Section

    private var nutritionSection: some View {
        VStack(spacing: 16) {
            periodPicker

            if let nutrition = snapshot.nutrition?.report {
                let summary = nutrition.summary
                // Overview card
                VStack(spacing: 16) {
                    HStack {
                        VStack(alignment: .leading, spacing: 4) {
                            Text("Your Grocery Nutrition Profile")
                                .appFont(size: 17, weight: .bold)
                            Text("Based on ^[\(summary.receiptCount) receipt](inflect: true)")
                                .appFont(size: 13)
                                .foregroundStyle(.secondary)
                        }
                        Spacer()
                    }

                    // Average calories per shop
                    HStack {
                        Image(systemName: "flame.fill")
                            .foregroundStyle(.orange)
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Average per shop")
                                .font(.app(.caption))
                                .foregroundStyle(.secondary)
                            HStack(alignment: .firstTextBaseline, spacing: 4) {
                                Text("\(summary.avgCaloriesPerShop, specifier: "%.0f")")
                                    .appFont(size: 24, weight: .bold, design: .rounded)
                                    .monospacedDigit()
                                Text("kcal (estimated)")
                                    .font(.app(.caption))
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
                        .accessibilityLabel("Macronutrient Balance")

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
                                .appFont(size: 14, weight: .semibold)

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
                                                            .font(.app(.caption2))
                                                            .fontWeight(.bold)
                                                            .foregroundStyle(Color(hex: score.letterHex))
                                                    }
                                                }
                                        }
                                    }
                                }
                                .clipShape(Capsule())
                            }
                            .frame(height: 24)
                            // Parts under 8% carry no letter and none has a share on screen: say them all.
                            .accessibilityElement(children: .ignore)
                            .accessibilityLabel("Nutri-Score Distribution")
                            .accessibilityValue(Self.nutriScoreSpoken(scoreDist))
                        }
                    }

                    // NOVA distribution
                    let novaDist = summary.novaDistribution
                    if !novaDist.isEmpty {
                        VStack(alignment: .leading, spacing: 8) {
                            Text("Processing Level (NOVA)")
                                .appFont(size: 14, weight: .semibold)

                            let novaTotal = novaDist.values.reduce(0, +)
                            HStack(spacing: 12) {
                                ForEach(NOVAGroup.allCases) { group in
                                    if let count = novaDist[group] {
                                        let pct = Double(count) / Double(max(novaTotal, 1)) * 100
                                        VStack(spacing: 4) {
                                            Text(group.emoji)
                                                .font(.app(.title3))
                                            Text("\(pct, specifier: "%.0f")%")
                                                .font(.app(.caption))
                                                .fontWeight(.semibold)
                                                .foregroundStyle(Theme.current.text)
                                            Text(group.displayName)
                                                .font(.app(.caption2))
                                                .foregroundStyle(.secondary)
                                        }
                                        .frame(maxWidth: .infinity)
                                    }
                                }
                            }
                        }
                    }
                }
                .analyticsCard()

                // Nutri-Score trend (the picker stays visible so a sparse interval can be changed)
                let trend = snapshot.nutriScoreTrend ?? []
                VStack(alignment: .leading, spacing: 12) {
                    Text("Nutri-Score Trend")
                        .appFont(size: 17, weight: .bold)

                    intervalPicker

                    if trend.count < 2 {
                        Text("Not enough scored items for a trend at this interval")
                            .appFont(size: 14)
                            .foregroundStyle(.secondary)
                            .padding(.vertical, 20)
                            .frame(maxWidth: .infinity)
                    } else {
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
                                        Text(labels.indices.contains(v) ? labels[v] : "")
                                            .font(.app(.caption2))
                                    }
                                }
                            }
                        }
                        .frame(height: 180)
                        .accessibilityLabel("Nutri-Score Trend")
                    }
                }
                .analyticsCard()

                // Category nutrition breakdown
                let catNutrition = nutrition.categoryNutrition
                if !catNutrition.isEmpty {
                    VStack(alignment: .leading, spacing: 12) {
                        Text("Calories by Category")
                            .appFont(size: 17, weight: .bold)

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
                                            .font(.app(.caption2))
                                    }
                                }
                            }
                        }
                        .frame(height: CGFloat(min(catNutrition.count, 8)) * 36)
                        .accessibilityLabel("Calories by Category")
                    }
                    .analyticsCard()
                }

                // Leaderboard
                let leaderboard = nutrition.leaderboard

                if !leaderboard.best.isEmpty {
                    VStack(alignment: .leading, spacing: 12) {
                        Text("Healthiest Purchases")
                            .appFont(size: 17, weight: .bold)

                        ScrollView(.horizontal, showsIndicators: false) {
                            HStack(spacing: 10) {
                                ForEach(leaderboard.best) { item in
                                    nutritionLeaderboardCard(item: item)
                                }
                            }
                        }
                    }
                    .analyticsCard()
                }

                if !leaderboard.watch.isEmpty {
                    VStack(alignment: .leading, spacing: 12) {
                        HStack {
                            Text("Items to Consider")
                                .appFont(size: 17, weight: .bold)
                            Spacer()
                        }
                        Text("You might want to explore alternatives for these frequently purchased items.")
                            .font(.app(.caption))
                            .foregroundStyle(.secondary)

                        ScrollView(.horizontal, showsIndicators: false) {
                            HStack(spacing: 10) {
                                ForEach(leaderboard.watch) { item in
                                    nutritionLeaderboardCard(item: item)
                                }
                            }
                        }
                    }
                    .analyticsCard()
                }

                // Disclaimer
                HStack(alignment: .top, spacing: 8) {
                    Image(systemName: "info.circle")
                        .foregroundStyle(.secondary)
                        .font(.app(.subheadline))
                    Text("Nutritional data is sourced from Open Food Facts and is estimated. This is for informational purposes only and is not a substitute for professional dietary advice.")
                        .font(.app(.caption))
                        .foregroundStyle(.secondary)
                }
                .padding(16)
                .background(Theme.current.surface.opacity(0.5), in: RoundedRectangle(cornerRadius: 14))
            } else if snapshot.nutrition != nil {
                // No data yet: the app's empty state.
                ContentUnavailableView(
                    "No Nutrition Data Yet",
                    systemImage: "leaf",
                    description: Text("Nutrition profiles will appear here once you scan receipts and items have been matched with Open Food Facts.")
                )
            }
        }
    }

    /// The Nutri-Score bar in words: "A 40%, B 30%, C 20%, E 10%" (the bar's own total, A to E, none left out).
    static func nutriScoreSpoken(_ distribution: [NutriScore: Int]) -> String {
        let total = max(distribution.values.reduce(0, +), 1)
        return [NutriScore.a, .b, .c, .d, .e].compactMap { score in
            guard let count = distribution[score], count > 0 else { return nil }
            let percent = Int((Double(count) / Double(total) * 100).rounded())
            return "\(score.displayName) \(percent)%"
        }.joined(separator: ", ")
    }

    private func nutritionLegendDot(color: Color, label: String, pct: Double) -> some View {
        HStack(spacing: 4) {
            Circle().fill(color).frame(width: 8, height: 8)
            Text("\(label) \(pct, specifier: "%.0f")%")
                .font(.app(.caption))
                .foregroundStyle(.secondary)
        }
    }

    private func nutritionLeaderboardCard(item: AnalyticsService.ItemNutrition) -> some View {
        VStack(spacing: 6) {
            Text(item.emoji)
                .font(.app(.title2))
            // The whole name, wrapped to two lines in the 80 pt card.
            Text(item.name)
                .font(.app(.caption))
                .multilineTextAlignment(.center)
                .lineLimit(2)
            Text(item.nutriScore.displayName)
                .font(.app(.caption2))
                .fontWeight(.bold)
                .foregroundStyle(Color(hex: item.nutriScore.letterHex))
                .padding(.horizontal, 8)
                .padding(.vertical, 2)
                .background(Color(hex: item.nutriScore.colorHex), in: Capsule())
        }
        .frame(width: 80)
        .padding(.vertical, 8)
        .background(Theme.current.field, in: RoundedRectangle(cornerRadius: 10))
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
                            .appFont(size: 17, weight: .bold)
                        Spacer()
                        Image(systemName: "star.fill")
                            .foregroundStyle(.yellow)
                    }

                    if summary.isEmpty {
                        Text("Link loyalty cards to receipts to track points")
                            .appFont(size: 14)
                            .foregroundStyle(.secondary)
                            .padding(.vertical, 20)
                            .frame(maxWidth: .infinity)
                    } else {
                        HStack(spacing: 20) {
                            VStack(alignment: .leading, spacing: 2) {
                                Text("\(String(format: "%.0f", totalPoints))")
                                    .appFont(size: 28, weight: .bold)
                                    .monospacedDigit()
                                Text("total points")
                                    .appFont(size: 13)
                                    .foregroundStyle(.secondary)
                            }

                            VStack(alignment: .leading, spacing: 2) {
                                Text("\(totalValue.asCurrency)")
                                    .appFont(size: 28, weight: .bold)
                                    .monospacedDigit()
                                Text("estimated value")
                                    .appFont(size: 13)
                                    .foregroundStyle(.secondary)
                            }
                        }

                        Divider()

                        // Per-card breakdown
                        ForEach(summary) { item in
                            HStack(spacing: 10) {
                                Text(item.emoji)
                                    .appFont(size: 24)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(item.cardName)
                                        .appFont(size: 15, weight: .medium)
                                    Text("\(String(format: "%.0f", item.totalPoints)) \(item.pointsName)")
                                        .appFont(size: 13)
                                        .foregroundStyle(.secondary)
                                }
                                Spacer()
                                Text("\(item.totalValue.asCurrency)")
                                    .appFont(size: 15, weight: .semibold)
                                    .monospacedDigit()
                            }
                        }
                    }
                }
                .analyticsCard()
            }

            // Points over time chart (bars, so a single bucket still reads correctly)
            let pointsData = snapshot.loyaltySeries ?? []

            if !pointsData.isEmpty {
                VStack(alignment: .leading, spacing: 12) {
                    Text("Points Over Time")
                        .appFont(size: 17, weight: .bold)

                    intervalPicker

                    Chart(pointsData) { point in
                        BarMark(
                            x: .value("Date", point.date),
                            y: .value("Points", point.amount)
                        )
                        .foregroundStyle(Color.yellow.gradient)
                        .cornerRadius(4)
                    }
                    .frame(height: 180)
                    .accessibilityLabel("Points Over Time")
                    .chartYAxis {
                        AxisMarks(position: .leading) { value in
                            AxisGridLine(stroke: StrokeStyle(lineWidth: 0.5, dash: [4]))
                            AxisValueLabel {
                                if let v = value.as(Double.self) {
                                    Text("\(String(format: "%.0f", v))")
                                        .font(.app(size: 11))
                                }
                            }
                        }
                    }
                    .chartXAxis { dayXAxis }
                }
                .analyticsCard()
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
                            .appFont(size: 17, weight: .bold)
                        Spacer()
                        Image(systemName: "person.2.fill")
                            .foregroundStyle(.secondary)
                    }

                    if breakdown.isEmpty {
                        Text("Assign household members to receipts to see breakdown")
                            .appFont(size: 14)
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
                                    .font(.app(size: 11, weight: .medium))
                                    .foregroundStyle(.secondary)
                            }
                        }
                        .frame(height: 200)
                        .accessibilityLabel("Household Spending")
                        .chartYAxis { currencyYAxis }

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
                            .accessibilityLabel("Household Spending Shares")
                        }

                        Divider()

                        // Per-member details
                        ForEach(breakdown) { member in
                            HStack(spacing: 10) {
                                Text(member.emoji)
                                    .font(.app(size: 24))
                                    .frame(width: 34, height: 34)
                                    .background(Color(hex: member.colorHex).opacity(0.15), in: Circle())

                                VStack(alignment: .leading, spacing: 2) {
                                    Text(member.memberName)
                                        .appFont(size: 15, weight: .medium)
                                    HStack(spacing: 8) {
                                        Text("^[\(member.tripCount) shop](inflect: true)")
                                        if let store = member.favouriteStore {
                                            Text("· \(store)")
                                        }
                                    }
                                    .appFont(size: 13)
                                    .foregroundStyle(.secondary)
                                }

                                Spacer()

                                VStack(alignment: .trailing, spacing: 2) {
                                    Text("\((member.totalSpend).asCurrency)")
                                        .appFont(size: 15, weight: .semibold)
                                        .monospacedDigit()
                                    if totalHousehold > 0 {
                                        Text("\(String(format: "%.0f", member.totalSpend / totalHousehold * 100))%")
                                            .appFont(size: 13)
                                            .foregroundStyle(.secondary)
                                    }
                                }
                            }
                        }
                    }
                }
                .analyticsCard()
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
                    .appFont(size: 17, weight: .bold)

                if snapshot.spendSeries == nil {
                    // Not loaded yet; reserve the chart's height to avoid a layout jump
                    Color.clear.frame(height: 220)
                } else if data.isEmpty {
                    Text("No receipt data for this period")
                        .appFont(size: 14)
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
                                .font(.app(size: 10, weight: .medium))
                                .foregroundStyle(.secondary)
                        }
                    }
                    .frame(height: 220)
                    .accessibilityLabel("Spending Over Time")
                    .chartYAxis { currencyYAxis }
                    .chartXAxis { dayXAxis }
                }

                intervalPicker
            }
            .analyticsCard()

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
                        .appFont(size: 17, weight: .bold)

                    ForEach(changes) { change in
                        let changeText = "\(String(format: "%.0f", abs(change.changePercent)))%"
                        HStack(spacing: 10) {
                            Text(change.emoji)
                                .appFont(size: 24)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(change.name.capitalized)
                                    .appFont(size: 15, weight: .medium)
                                Text("\((change.oldPrice).asCurrency) → \((change.newPrice).asCurrency)")
                                    .appFont(size: 13)
                                    .foregroundStyle(.secondary)
                            }
                            Spacer()
                            HStack(spacing: 3) {
                                Image(systemName: change.changePercent > 0 ? "arrow.up" : "arrow.down")
                                    .foregroundStyle(change.changePercent > 0 ? Color.warningText : Color.green)
                                Text(changeText)
                            }
                            .appFont(size: 14, weight: .semibold)
                            .foregroundStyle(change.changePercent > 0 ? Color.warningText : Color.primary)
                            .accessibilityElement(children: .ignore)
                            .accessibilityLabel(change.changePercent > 0 ? "Up \(changeText)" : "Down \(changeText)")
                        }
                        if change.id != changes.last?.id {
                            Divider()
                        }
                    }
                }
                .analyticsCard()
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
                        .appFont(size: 17, weight: .bold)

                    if breakdown.isEmpty {
                        Text("No data for this period")
                            .appFont(size: 14)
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
                        .accessibilityLabel("Spending by Category")

                        // Legend
                        ForEach(breakdown) { item in
                            HStack(spacing: 10) {
                                Circle()
                                    .fill(item.category.color)
                                    .frame(width: 12, height: 12)
                                Text("\(item.category.emoji) \(item.category.displayName)")
                                    .appFont(size: 14, weight: .medium)
                                Spacer()
                                Text("\((item.amount).asCurrency)")
                                    .appFont(size: 14)
                                    .monospacedDigit()
                                Text("\(String(format: "%.0f", item.percentage))%")
                                    .appFont(size: 13)
                                    .foregroundStyle(.secondary)
                                    .frame(minWidth: 36, alignment: .trailing)
                            }
                        }
                    }
                }
                .analyticsCard()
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
                        .appFont(size: 17, weight: .bold)

                    if stores.isEmpty {
                        Text("No data for this period")
                            .appFont(size: 14)
                            .foregroundStyle(.secondary)
                            .padding(.vertical, 40)
                            .frame(maxWidth: .infinity)
                    } else {
                        Chart(stores) { store in
                            BarMark(
                                x: .value("Store", store.store),
                                y: .value("Average", store.averageSpend)
                            )
                            .foregroundStyle(AppTheme.brandGradient)
                            .cornerRadius(6)
                            .annotation(position: .top) {
                                Text("\((store.averageSpend).asCurrencyWhole)")
                                    .font(.app(size: 11, weight: .medium))
                                    .foregroundStyle(.secondary)
                            }
                        }
                        .frame(height: 200)
                        .accessibilityLabel("Store Comparison")
                        .chartYAxis { currencyYAxis }

                        // Store details
                        ForEach(stores) { store in
                            HStack(spacing: 10) {
                                Text("🏪")
                                    .appFont(size: 24)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(store.store)
                                        .appFont(size: 15, weight: .medium)
                                    Text("^[\(store.tripCount) visit](inflect: true)")
                                        .appFont(size: 13)
                                        .foregroundStyle(.secondary)
                                }
                                Spacer()
                                VStack(alignment: .trailing, spacing: 2) {
                                    Text("\((store.totalSpend).asCurrency)")
                                        .appFont(size: 15, weight: .semibold)
                                        .monospacedDigit()
                                    Text("\((store.averageSpend).asCurrency) average per shop")
                                        .appFont(size: 12)
                                        .foregroundStyle(.tertiary)
                                }
                            }
                            if store.id != stores.last?.id {
                                Divider()
                            }
                        }
                    }
                }
                .analyticsCard()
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
                        .appFont(size: 17, weight: .bold)

                    if topItems.isEmpty {
                        Text("No data for this period")
                            .appFont(size: 14)
                            .foregroundStyle(.secondary)
                            .padding(.vertical, 20)
                            .frame(maxWidth: .infinity)
                    } else {
                        ForEach(Array(topItems.enumerated()), id: \.element.id) { index, item in
                            HStack(spacing: 12) {
                                Text("\(index + 1)")
                                    .appFont(size: 14, weight: .bold)
                                    .foregroundStyle(.secondary)
                                    .frame(minWidth: 20)

                                Text(item.emoji)
                                    .appFont(size: 24)

                                VStack(alignment: .leading, spacing: 2) {
                                    Text(item.name.capitalized)
                                        .appFont(size: 15, weight: .medium)
                                    Text("Bought ^[\(item.count) time](inflect: true)")
                                        .appFont(size: 13)
                                        .foregroundStyle(.secondary)
                                }

                                Spacer()

                                Text("\((item.totalSpend).asCurrency)")
                                    .appFont(size: 15, weight: .semibold)
                                    .monospacedDigit()
                            }
                            if index < topItems.count - 1 {
                                Divider().padding(.leading, 56)
                            }
                        }
                    }
                }
                .analyticsCard()

                // Shopping Frequency (from check-offs, enriched with receipts)
                shoppingFrequencyCard(items.frequency)
            }

            // Item search
            VStack(alignment: .leading, spacing: 12) {
                Text("Item Lookup")
                    .appFont(size: 17, weight: .bold)

                TextField("Search for an item", text: $itemSearchText)
                    .textFieldStyle(.roundedBorder)

                if !itemSearchText.isEmpty, let lookup = itemLookup {
                    let receiptStats = lookup.receiptStats
                    let checkOffStats = lookup.checkOffStats

                    if let stats = receiptStats {
                        itemStatsView(stats, priceHistory: lookup.priceHistory)
                    } else if let checkOff = checkOffStats {
                        checkOffItemStatsView(checkOff)
                    } else {
                        Text("No purchase data found for “\(itemSearchText)”")
                            .appFont(size: 14)
                            .foregroundStyle(.secondary)
                    }

                    // Show check-off frequency below receipt stats when both exist
                    if receiptStats != nil, let checkOff = checkOffStats {
                        Divider()
                        checkOffItemStatsView(checkOff)
                    }
                }
            }
            .analyticsCard()
        }
    }

    private func itemStatsView(_ stats: ItemStats, priceHistory: [(date: Date, price: Double)]) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                Text(stats.emoji)
                    .appFont(size: 32)
                Text(stats.name.capitalized)
                    .appFont(size: 18, weight: .bold)
                Spacer()
            }

            LazyVGrid(columns: statColumns, spacing: 12) {
                statCell(title: "Average Price", value: "\((stats.averagePrice).asCurrency)")
                statCell(title: "Times Bought", value: "\(stats.purchaseCount)")
                statCell(title: "Price Range", value: "\((stats.minPrice).asCurrency)–\((stats.maxPrice).asCurrency)")
                statCell(title: "Total Spent", value: "\((stats.totalSpend).asCurrency)")

                if let interval = ItemDetailSheet.purchaseIntervalText(stats.averageDaysBetween) {
                    statCell(title: "Buy Every", value: interval)
                }
                statCell(title: "Average Quantity", value: "\(String(format: "%.1f", stats.averageQuantity))")

                if let store = stats.cheapestStore {
                    statCell(title: "Cheapest At", value: store)
                }
            }

            // Price history chart for this item
            if priceHistory.count >= 2 {
                Text("Price History")
                    .appFont(size: 15, weight: .semibold)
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
                .accessibilityLabel("Price History")
                .chartYAxis {
                    AxisMarks(position: .leading) { value in
                        AxisValueLabel {
                            if let v = value.as(Double.self) {
                                Text("\((v).asCurrency)")
                                    .font(.app(size: 10))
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
                .appFont(size: 17, weight: .bold)

            if frequencyItems.isEmpty {
                Text("Check off items while shopping to see frequency data")
                    .appFont(size: 14)
                    .foregroundStyle(.secondary)
                    .padding(.vertical, 20)
                    .frame(maxWidth: .infinity)
            } else {
                ForEach(Array(frequencyItems.enumerated()), id: \.element.id) { index, item in
                    HStack(spacing: 12) {
                        Text("\(index + 1)")
                            .appFont(size: 14, weight: .bold)
                            .foregroundStyle(.secondary)
                            .frame(minWidth: 20)

                        Text(item.emoji)
                            .appFont(size: 24)

                        VStack(alignment: .leading, spacing: 2) {
                            Text(item.name.capitalized)
                                .appFont(size: 15, weight: .medium)

                            HStack(spacing: 4) {
                                Text("Bought ^[\(item.checkOffCount) time](inflect: true)")
                                    .appFont(size: 13)
                                    .foregroundStyle(.secondary)

                                if let days = item.averageDaysBetween, days.isFinite, days > 0, days < 36_500 {
                                    Text("· Every ^[\(Int(days)) day](inflect: true)")
                                        .appFont(size: 12, weight: .medium)
                                        .foregroundStyle(.tertiary)
                                }
                            }
                        }

                        Spacer()

                        if let price = item.averagePrice {
                            Text("\((price).asCurrency)")
                                .appFont(size: 15, weight: .semibold)
                                .monospacedDigit()
                        }
                    }
                    if index < frequencyItems.count - 1 {
                        Divider().padding(.leading, 56)
                    }
                }
            }
        }
        .analyticsCard()
    }

    // MARK: Check-Off Item Stats

    private func checkOffItemStatsView(_ item: AnalyticsService.CheckOffFrequencyItem) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                Text(item.emoji)
                    .appFont(size: 32)
                Text(item.name.capitalized)
                    .appFont(size: 18, weight: .bold)
                Spacer()
            }

            LazyVGrid(columns: statColumns, spacing: 12) {
                statCell(title: "Times Bought", value: "\(item.checkOffCount)")

                if let interval = ItemDetailSheet.purchaseIntervalText(item.averageDaysBetween) {
                    statCell(title: "Buy Every", value: interval)
                }

                if let price = item.averagePrice {
                    statCell(title: "Average Price", value: "\((price).asCurrency)")
                }

                if let qty = item.averageQuantity {
                    statCell(title: "Average Quantity", value: "\(String(format: "%.1f", qty))")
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

    /// An item's figures: two to a row on a phone, up to four on a wide card.
    private var statColumns: [GridItem] {
        let count = min(4, WideLayout.columns(fitting: contentWidth - 32, minimum: 150, spacing: 12, atLeast: 2))
        return Array(repeating: GridItem(.flexible()), count: count)
    }

    private func statCell(title: String, value: String) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(title)
                .appFont(size: 12)
                .foregroundStyle(.secondary)
            Text(value)
                .appFont(size: 16, weight: .semibold)
                .monospacedDigit()
                .lineLimit(2)
                .minimumScaleFactor(0.8)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(10)
        .background(Theme.current.canvas, in: RoundedRectangle(cornerRadius: 8))
    }

    // MARK: Chart Axes

    /// Leading axis with dashed grid lines and whole-pound labels, shared by the money charts.
    private var currencyYAxis: some AxisContent {
        AxisMarks(position: .leading) { value in
            AxisGridLine(stroke: StrokeStyle(lineWidth: 0.5, dash: [4]))
            AxisValueLabel {
                if let v = value.as(Double.self) {
                    Text("\(v.asCurrencyWhole)")
                        .font(.app(size: 11))
                }
            }
        }
    }

    /// Short "Sep 27" date labels for the time-series charts.
    private var dayXAxis: some AxisContent {
        AxisMarks { value in
            AxisValueLabel {
                if let date = value.as(Date.self) {
                    Text(date.formatted(.dateTime.month(.abbreviated).day()))
                        .font(.app(size: 10))
                }
            }
        }
    }

    // MARK: - Snapshot Types

    /// Inputs for the per-section results; `.task(id:)` recomputes when any change.
    private struct DataToken: Equatable {
        let receipts: Int
        let cards: Int
        let members: Int
        let revision: Int
    }

    private struct SectionKey: Equatable {
        let section: AnalyticsSection
        let period: TimePeriod
        let dataToken: DataToken
    }

    /// Inputs for the interval-bucketed series, kept separate so switching
    /// interval doesn't redo the section's other aggregations.
    private struct SeriesKey: Equatable {
        let section: AnalyticsSection
        let period: TimePeriod
        let interval: TimeInterval_
        let dataToken: DataToken
    }

    private struct ItemLookupKey: Equatable {
        let text: String
        let period: TimePeriod
        let dataToken: DataToken
    }

    private struct ItemsData {
        let topItems: [TopItem]
        let frequency: [AnalyticsService.CheckOffFrequencyItem]
    }

    /// A loaded nutrition section; `report` is nil when the period has no receipts.
    private struct NutritionData {
        let report: AnalyticsService.NutritionReport?
    }

    private struct ItemLookup {
        let receiptStats: ItemStats?
        let priceHistory: [(date: Date, price: Double)]
        let checkOffStats: AnalyticsService.CheckOffFrequencyItem?
    }

    /// Cached analytics results. Each section keeps its last result so revisiting
    /// it shows data immediately while a refresh runs; `nil` means never loaded.
    private struct AnalyticsSnapshot {
        var overview: AnalyticsService.Overview?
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

    /// Half-open range ending now; "All" is every receipt, including any dated after now
    /// (older builds could save a future date).
    func range(endingAt now: Date) -> (start: Date, end: Date) {
        let calendar = Calendar.current
        let start: Date
        switch self {
        case .oneWeek:     start = calendar.date(byAdding: .weekOfYear, value: -1, to: now) ?? now
        case .oneMonth:    start = calendar.date(byAdding: .month, value: -1, to: now) ?? now
        case .threeMonths: start = calendar.date(byAdding: .month, value: -3, to: now) ?? now
        case .sixMonths:   start = calendar.date(byAdding: .month, value: -6, to: now) ?? now
        case .oneYear:     start = calendar.date(byAdding: .year, value: -1, to: now) ?? now
        case .all:         return (.distantPast, .distantFuture)
        }
        return (start, now)
    }

    var dateRange: (start: Date, end: Date) { range(endingAt: .now) }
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

// MARK: - Card Grid

/// Cards in as many equal columns of at least `minimum` as `width` holds, up
/// to `maximum`; one column is a plain stack, exactly as on a phone.
private struct AdaptiveCardGrid<Content: View>: View {
    let width: CGFloat
    let minimum: CGFloat
    var maximum = 2
    let spacing: CGFloat
    @ViewBuilder let content: Content

    var body: some View {
        let count = min(maximum, WideLayout.columns(fitting: width, minimum: minimum, spacing: spacing))
        if count > 1 {
            LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: spacing, alignment: .top), count: count),
                      spacing: spacing) {
                content
            }
        } else {
            VStack(spacing: spacing) { content }
        }
    }
}

// MARK: - Pill Picker

/// A row of capsule buttons choosing one option, the chosen one tinted with
/// `accent`: the period and interval pickers here and in the basket tracker.
struct PillPicker<Option: Identifiable & Equatable>: View {
    @Binding var selection: Option
    let options: [Option]
    let label: (Option) -> String
    let accent: Color
    /// A size down (the interval picker under a chart's title).
    var isSmall = false

    var body: some View {
        HStack(spacing: 6) {
            ForEach(options) { option in
                Button {
                    withAnimation { selection = option }
                } label: {
                    Text(label(option))
                        .appFont(size: isSmall ? 12 : 13, weight: isSmall ? .medium : .semibold)
                        .padding(.horizontal, isSmall ? 10 : 12)
                        .padding(.vertical, isSmall ? 5 : 6)
                        .background(selection == option ? accent.opacity(0.15) : Color.clear, in: Capsule())
                        .foregroundStyle(selection == option ? accent : .secondary)
                        .frame(minWidth: 44, minHeight: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(selection == option ? .isSelected : [])
            }
        }
    }
}

// MARK: - Card Chrome

private extension View {
    /// The analytics card: padded content on the standard Clearlist card surface.
    func analyticsCard(padding: CGFloat = 16) -> some View {
        self.padding(padding)
            .cardStyle()
    }
}

// MARK: - Preview

#Preview("Analytics") {
    NavigationStack {
        AnalyticsView()
    }
    .modelContainer(.preview)
}
