//
//  ChoresWidget.swift
//  ClearlistWidget
//
//  The Chores widget (docs/widgets/DESIGN.md §5.4, W17 to W19). For a parent (an admin of a shared list that holds ticks
//  for approval) it shows "N ticks to approve" with Approve buttons; for a child it shows their chores with a ring and
//  tick buttons. `ChoresModel` picks the pane. Approve is `ApproveTicksIntent`, which runs in the app process: this
//  extension holds no sign-in session. A failed approval shows as a one-line notice above the rows. Pending ticks
//  stay clocks with no tap target (W12); a list's rules decide what is offered, and group names never appear here.
//

import WidgetKit
import SwiftUI
import AppIntents

// MARK: - The "Show" option

/// The Chores widget's "Show" parameter. OWNER REVIEW: the names.
enum ChoresShowOption: String, AppEnum {
    case automatic, approvals, chores

    static let typeDisplayRepresentation: TypeDisplayRepresentation = "Show"
    static let caseDisplayRepresentations: [ChoresShowOption: DisplayRepresentation] = [
        .automatic: "Automatic",
        .approvals: "To Approve",
        .chores: "My Chores",
    ]

    var mode: ChoresModel.Mode {
        switch self {
        case .automatic: return .automatic
        case .approvals: return .toApprove
        case .chores: return .myChores
        }
    }
}

struct ChoresWidgetIntent: WidgetConfigurationIntent {
    static let title: LocalizedStringResource = "Chores"
    static let description = IntentDescription("Choose what the widget shows and how it looks.")

    @Parameter(title: "Show", default: .automatic)
    var show: ChoresShowOption

    @Parameter(title: "Style", default: .matchApp)
    var style: WidgetStyleOption

    @Parameter(title: "Hide on Lock Screen", default: false)
    var hideOnLockScreen: Bool
}

// MARK: - Entry and provider

struct ChoresEntry: TimelineEntry {
    let date: Date
    let model: ChoresModel
    /// The newest notice that hasn't run out (W18).
    var notice: String? = nil
    var style: WidgetStyleChoice = .matchApp
    var appStyleRaw: String? = nil
    var hideOnLockScreen: Bool = false

    /// The colour Tint washes the widget in: the first row's list, else the app's indigo.
    var accentHex: String {
        (model.approvals + model.mine).first?.list.accentColorHex ?? "#5856D6"
    }
}

struct ChoresProvider: AppIntentTimelineProvider {
    func placeholder(in context: Context) -> ChoresEntry {
        ChoresEntry(date: .now, model: .previewApprovals)
    }

    func snapshot(for configuration: ChoresWidgetIntent, in context: Context) async -> ChoresEntry {
        context.isPreview ? styled(placeholder(in: context), configuration) : entries(configuration).first!
    }

    func timeline(for configuration: ChoresWidgetIntent, in context: Context) async -> Timeline<ChoresEntry> {
        let all = entries(configuration)
        return Timeline(entries: all, policy: .after(Date.now.addingTimeInterval(WidgetTimelines.refresh)))
    }

    /// An entry now, and one when the notice runs out, so it goes without the app.
    private func entries(_ configuration: ChoresWidgetIntent) -> [ChoresEntry] {
        let now = Date.now
        let lists = AppGroupService.readWidgetData()
        let notices = AppGroupService.readWidgetNotices()
        let model = ChoresModel.make(lists: lists, mode: configuration.show.mode, now: now)
        var dates = [now]
        if let until = notices.filter({ $0.kind == CompanionReviewSupport.noticeKind && $0.until > now }).map(\.until).max() { dates.append(until) }
        return dates.map {
            styled(ChoresEntry(date: $0, model: model, notice: CompanionReviewSupport.liveNotice(at: $0, in: notices)), configuration)
        }
    }

    private func styled(_ entry: ChoresEntry, _ configuration: ChoresWidgetIntent) -> ChoresEntry {
        var entry = entry
        entry.style = configuration.style.choice
        entry.appStyleRaw = AppGroupService.readWidgetStyleRaw()
        entry.hideOnLockScreen = configuration.hideOnLockScreen
        return entry
    }
}

// MARK: - Widget

struct ChoresWidget: Widget {
    let kind = WidgetKinds.chores

    var body: some WidgetConfiguration {
        AppIntentConfiguration(kind: kind, intent: ChoresWidgetIntent.self, provider: ChoresProvider()) { entry in
            ChoresWidgetEntryView(entry: entry)
        }
        // OWNER REVIEW: the name and description (docs/widgets/DESIGN.md §4.8).
        .configurationDisplayName("Chores")
        .description("Approve ticks, or tick off your chores.")
        .supportedFamilies([.systemSmall, .systemMedium, .systemLarge])
    }
}

/// OWNER REVIEW: Chores' own words. None of them promises anything.
enum ChoresWidgetCopy {
    static let toApprove = "To Approve"
    static let myChores = "My Chores"
    static let approve = "Approve"
    static let approveAll = "Approve All"
    static let review = "Review"
    static let nothingToApprove = "Nothing to approve"
    static let noChores = "No chores"

    static func ticksToApprove(_ n: Int) -> String { n == 1 ? "1 tick to approve" : "\(n) ticks to approve" }
    static func choresLeft(_ n: Int) -> String {
        switch n {
        case ..<1: return "All chores done"
        case 1: return "1 chore left"
        default: return "\(n) chores left"
        }
    }
}

struct ChoresWidgetEntryView: View {
    let entry: ChoresEntry
    @Environment(\.widgetFamily) private var family

    var body: some View {
        WidgetStyled(option: entry.style, appStyleRaw: entry.appStyleRaw, listHex: entry.accentHex) { look in
            ChoresWidgetContent(entry: entry, family: family, look: look)
        }
    }
}

/// The widget for one family and look. The entry view and the in-app gallery both draw through this.
struct ChoresWidgetContent: View {
    let entry: ChoresEntry
    let family: WidgetFamily
    let look: WidgetLook

    var body: some View {
        switch entry.model.pane {
        case .approvals: ChoresApprovals(entry: entry, family: family, look: look)
        case .mine: ChoresMine(entry: entry, family: family, look: look)
        case .nothingToApprove: ChoresEmpty(entry: entry, look: look, text: ChoresWidgetCopy.nothingToApprove)
        case .noChores: ChoresEmpty(entry: entry, look: look, text: ChoresWidgetCopy.noChores)
        }
    }
}

// MARK: - Empty

private struct ChoresEmpty: View {
    let entry: ChoresEntry
    let look: WidgetLook
    let text: String

    var body: some View {
        VStack(spacing: 6) {
            if let notice = entry.notice { WidgetNoticeLine(look: look, text: notice) }
            WidgetEmptyLine(look: look, text: text, symbol: "checkmark.circle")
        }
    }
}

// MARK: - The parent's view

private struct ChoresApprovals: View {
    let entry: ChoresEntry
    let family: WidgetFamily
    let look: WidgetLook

    var body: some View {
        let approvals = entry.model.approvals
        let hide = entry.hideOnLockScreen
        switch family {
        case .systemMedium:
            rows(approvals, limit: look.isCompact ? 3 : 2, hide: hide, large: false)
        case .systemLarge:
            rows(approvals, limit: look.isCompact ? 10 : 6, hide: hide, large: true)
        default:
            small(approvals)
        }
    }

    private func small(_ approvals: [WidgetListedItem]) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            WidgetSectionLabel(look: look, text: ChoresWidgetCopy.toApprove)
            if let notice = entry.notice { WidgetNoticeLine(look: look, text: notice) }
            Text("\(approvals.count)").font(look.countFont(34)).foregroundStyle(look.text).widgetAccentable()
            Text(ChoresWidgetCopy.ticksToApprove(approvals.count))
                .font(look.font(12)).foregroundStyle(look.secondaryText).lineLimit(2)
            Spacer(minLength: 0)
            Text(ChoresWidgetCopy.review)
                .font(look.font(12, weight: .semibold))
                .foregroundStyle(look.fills && look.style == .tint ? look.list.widgetFill : look.text)
                .padding(.horizontal, 12).padding(.vertical, 5)
                .background(reviewFill, in: reviewShape)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .widgetURL(reviewURL(approvals.first?.list))
        .accessibilityElement(children: .combine)
    }

    private var reviewShape: some Shape { RoundedRectangle(cornerRadius: look.buttonRadius == .infinity ? 100 : look.buttonRadius, style: .continuous) }
    private var reviewFill: some ShapeStyle {
        guard look.fills else { return AnyShapeStyle(Color.primary.opacity(0.12)) }
        switch look.style {
        case .tint: return AnyShapeStyle(Color.white)
        case .ledger: return AnyShapeStyle(look.theme.field)
        case .native, .compact: return AnyShapeStyle(look.list.base.opacity(0.18))
        case .soft: return AnyShapeStyle(look.list.pastel.opacity(0.7))
        }
    }

    private func rows(_ approvals: [WidgetListedItem], limit: Int, hide: Bool, large: Bool) -> some View {
        let shown = Array(approvals.prefix(limit))
        // "Approve All" is one intent, and an intent names one list: it shows when every waiting tick is on the same list.
        let sameList = Set(approvals.map(\.list.id)).count == 1
        return VStack(alignment: .leading, spacing: 3) {
            HStack {
                WidgetSectionLabel(look: look, text: ChoresWidgetCopy.ticksToApprove(approvals.count))
                Spacer(minLength: 4)
                if large, sameList, approvals.count >= 2, let list = approvals.first?.list {
                    Button(intent: ApproveTicksIntent(listID: list.id, itemIDs: Array(approvals.prefix(CompanionReviewSupport.maxItems).map(\.item.id)),
                                                      accountScope: list.accountScope ?? "")) {
                        Text(ChoresWidgetCopy.approveAll)
                            .font(look.font(11, weight: .semibold)).foregroundStyle(look.accentText)
                            .padding(.horizontal, 8).padding(.vertical, 3)
                            .background(look.fills ? look.theme.field : Color.primary.opacity(0.12), in: Capsule())
                    }
                    .buttonStyle(.plain)
                }
            }
            if let notice = entry.notice { WidgetNoticeLine(look: look, text: notice) }
            WidgetHeaderRule(look: look)
            WidgetPanel(look: look) {
                VStack(spacing: 0) {
                    ForEach(Array(shown.enumerated()), id: \.element.key) { index, row in
                        if index > 0 { WidgetRowSeparator(look: look) }
                        ApprovalRow(look: look, row: row, hide: hide, large: large)
                    }
                }
            }
            Spacer(minLength: 0)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .widgetURL(reviewURL(approvals.first?.list))
    }
}

/// An approval row: emoji, name, "by {who}" and the list's name; the text opens the review, the glyph approves.
private struct ApprovalRow: View {
    let look: WidgetLook
    let row: WidgetListedItem
    let hide: Bool
    let large: Bool

    var body: some View {
        let item = row.item
        HStack(spacing: 8) {
            Link(destination: reviewURL(row.list)) {
                HStack(spacing: 6) {
                    WidgetItemPicture(item: item, look: look, size: look.pt(16, compact: 14)).privacySensitive(hide)
                    VStack(alignment: .leading, spacing: 0) {
                        Text(item.name).font(look.font(look.pt(13, compact: 12), weight: .medium)).foregroundStyle(look.text)
                            .lineLimit(1).privacySensitive(hide)
                        HStack(spacing: 4) {
                            if let by = item.pendingBy {
                                // OWNER REVIEW: "by {name}".
                                Text("by \(ListWidgetModel.firstWord(by) ?? by)").privacySensitive(hide)
                            }
                            Text(row.list.name).privacySensitive(hide)
                        }
                        .font(look.font(11)).foregroundStyle(look.secondaryText).lineLimit(1)
                    }
                    Spacer(minLength: 4)
                }
                .contentShape(Rectangle())
            }
            if row.list.isAdmin == true {
                Button(intent: ApproveTicksIntent(listID: row.list.id, itemIDs: [item.id], accountScope: row.list.accountScope ?? "")) {
                    WidgetGlyph(systemName: "checkmark", look: look, size: 26)
                        .frame(width: 44, height: 36)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("\(ChoresWidgetCopy.approve) \(item.name)")
            }
        }
        .padding(.vertical, look.pt(2, compact: 0))
    }
}

// MARK: - The child's view

private struct ChoresMine: View {
    let entry: ChoresEntry
    let family: WidgetFamily
    let look: WidgetLook

    var body: some View {
        let model = entry.model
        let hide = entry.hideOnLockScreen
        let progress = ChoresRing(look: look, done: model.done, waiting: model.waiting, total: model.total)
        switch family {
        case .systemMedium, .systemLarge:
            let large = family == .systemLarge
            let limit = large ? (look.isCompact ? 11 : 7) : (look.isCompact ? 4 : 3)
            VStack(alignment: .leading, spacing: 4) {
                HStack(spacing: 8) {
                    progress.frame(width: large ? 34 : 28, height: large ? 34 : 28)
                    VStack(alignment: .leading, spacing: 0) {
                        WidgetSectionLabel(look: look, text: ChoresWidgetCopy.myChores)
                        Text(ChoresWidgetCopy.choresLeft(model.left))
                            .font(look.font(look.pt(14, compact: 13), weight: .semibold)).foregroundStyle(look.text)
                    }
                    Spacer(minLength: 0)
                }
                if let notice = entry.notice { WidgetNoticeLine(look: look, text: notice) }
                WidgetHeaderRule(look: look)
                WidgetPanel(look: look) {
                    VStack(spacing: 0) {
                        ForEach(Array(model.mine.prefix(limit).enumerated()), id: \.element.key) { index, row in
                            if index > 0 { WidgetRowSeparator(look: look) }
                            ChoreRow(look: look, row: row, hide: hide)
                        }
                    }
                }
                Spacer(minLength: 0)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        default:
            VStack(spacing: 6) {
                if let notice = entry.notice { WidgetNoticeLine(look: look, text: notice) }
                progress.frame(width: look.pt(70, compact: 64), height: look.pt(70, compact: 64))
                Text(ChoresWidgetCopy.choresLeft(model.left))
                    .font(look.font(12, weight: .semibold)).foregroundStyle(look.text).multilineTextAlignment(.center)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .accessibilityElement(children: .combine)
        }
    }
}

/// A chore row: its glyph (a tick button, or the clock while it waits), emoji, name and chip.
private struct ChoreRow: View {
    let look: WidgetLook
    let row: WidgetListedItem
    let hide: Bool

    var body: some View {
        let item = row.item
        let offered = row.list.allowsChanges && ToggleItemIntent.tapIsOffered(item)
        let state: WidgetCheckbox.State = item.isPending == true ? .pending : (offered ? .unticked : .refused)
        HStack(spacing: 8) {
            if offered {
                Button(intent: ToggleItemIntent(listID: row.list.id, itemID: item.id, isChecked: item.isChecked,
                                                accountScope: row.list.accountScope ?? "")) {
                    WidgetCheckbox(look: look, state: state, size: look.pt(16, compact: 14))
                }
                .buttonStyle(.plain)
                .accessibilityLabel("\(item.emoji) \(item.name)")
                .accessibilityHint("Collects it")
            } else {
                WidgetCheckbox(look: look, state: state, size: look.pt(16, compact: 14))
            }
            Link(destination: row.list.deepLink) {
                HStack(spacing: 6) {
                    WidgetItemPicture(item: item, look: look, size: look.pt(14, compact: 12)).privacySensitive(hide)
                    Text(item.name).font(look.font(look.pt(13, compact: 12))).foregroundStyle(look.text)
                        .lineLimit(1).privacySensitive(hide)
                    Spacer(minLength: 4)
                    if let chip = ListWidgetModel.assigneeChip(item) { WidgetChip(look: look, text: chip).privacySensitive(hide) }
                }
                .contentShape(Rectangle())
            }
        }
        .padding(.vertical, look.pt(3, compact: 1.5))
        .accessibilityElement(children: .contain)
        .accessibilityValue(item.isPending == true ? "Waiting for approval" : "")
    }
}

/// The two-segment ring (W12): ticked chores, then the ones waiting for approval, in a lighter stroke.
struct ChoresRing: View {
    let look: WidgetLook
    let done: Int
    let waiting: Int
    let total: Int

    var body: some View {
        GeometryReader { geo in
            let line = max(3, min(geo.size.width, geo.size.height) * (look.style == .ledger ? 0.05 : 0.11))
            let doneShare = total > 0 ? Double(done) / Double(total) : 0
            let waitShare = total > 0 ? Double(waiting) / Double(total) : 0
            ZStack {
                Circle().stroke(look.ringTrack, lineWidth: line)
                Circle().trim(from: doneShare, to: min(doneShare + waitShare, 1))
                    .stroke(look.ringProgress.opacity(0.4), style: StrokeStyle(lineWidth: line, lineCap: .butt))
                    .rotationEffect(.degrees(-90))
                Circle().trim(from: 0, to: min(doneShare, 1))
                    .stroke(look.ringProgress, style: StrokeStyle(lineWidth: line, lineCap: look.ringCap))
                    .rotationEffect(.degrees(-90))
                    .widgetAccentable()
                Text("\(done)/\(total)").font(look.countFont(look.pt(13, compact: 12))).foregroundStyle(look.text)
                    .minimumScaleFactor(0.6).padding(line + 2)
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("\(done) of \(total) done" + (waiting > 0 ? ", \(waiting) waiting for approval" : ""))
    }
}

private func reviewURL(_ list: WidgetListSnapshot?) -> URL {
    list.flatMap { DeepLinkRoute.review(list: $0.id.lowercased()).url } ?? URL(string: "clearlist://")!
}

// MARK: - Previews

extension ChoresModel {
    /// Two waiting ticks on a shared chores list the person runs.
    static var previewApprovals: ChoresModel {
        var list = WidgetListSnapshot.previewShared
        list.isAdmin = true
        let base = Date.now.addingTimeInterval(-7_200)
        list.items = list.items.map { item in
            var item = item
            if item.isPending == true { item.pendingBy = "Mia"; item.pendingAt = base }
            return item
        }
        // More than the two the shared sample holds, so the large widget shows its header button.
        var extra = WidgetItemSnapshot(id: "8", name: "Wipe the table", emoji: "", quantity: 1, unit: "each", isChecked: false,
                                       isPending: true, tick: "pending")
        extra.pendingBy = "Sam"; extra.pendingAt = base.addingTimeInterval(600)
        extra.drawing = WidgetItemSnapshot.sampleDrawings[extra.name]
        list.items.append(extra)
        var first = list.items[1]
        first.isPending = true; first.pendingBy = "Alex"; first.pendingAt = base.addingTimeInterval(300)
        list.items[1] = first
        return ChoresModel.make(lists: [list], mode: .automatic, now: .now)
    }

    /// A child's chores: one done, one waiting, three to do.
    static var previewMine: ChoresModel {
        ChoresModel.make(lists: [.previewShared], mode: .automatic, now: .now)
    }

    static var previewNothing: ChoresModel {
        var list = WidgetListSnapshot.previewShared
        list.isAdmin = true
        list.items = list.items.map { var item = $0; item.isPending = nil; return item }
        return ChoresModel.make(lists: [list], mode: .automatic, now: .now)
    }
}

private extension ChoresEntry {
    static func sample(_ style: WidgetStyleChoice, _ model: ChoresModel, notice: String? = nil, hide: Bool = false) -> ChoresEntry {
        ChoresEntry(date: .now, model: model, notice: notice, style: style, appStyleRaw: nil, hideOnLockScreen: hide)
    }
}

#Preview("Native approve small", as: .systemSmall) { ChoresWidget() } timeline: { ChoresEntry.sample(.native, .previewApprovals) }
#Preview("Native approve medium", as: .systemMedium) { ChoresWidget() } timeline: { ChoresEntry.sample(.native, .previewApprovals) }
#Preview("Native approve large", as: .systemLarge) { ChoresWidget() } timeline: { ChoresEntry.sample(.native, .previewApprovals) }
#Preview("Native chores small", as: .systemSmall) { ChoresWidget() } timeline: { ChoresEntry.sample(.native, .previewMine) }
#Preview("Native chores medium", as: .systemMedium) { ChoresWidget() } timeline: { ChoresEntry.sample(.native, .previewMine) }
#Preview("Native chores large", as: .systemLarge) { ChoresWidget() } timeline: { ChoresEntry.sample(.native, .previewMine) }
#Preview("Ledger approve small", as: .systemSmall) { ChoresWidget() } timeline: { ChoresEntry.sample(.ledger, .previewApprovals) }
#Preview("Ledger approve large", as: .systemLarge) { ChoresWidget() } timeline: { ChoresEntry.sample(.ledger, .previewApprovals) }
#Preview("Ledger chores medium", as: .systemMedium) { ChoresWidget() } timeline: { ChoresEntry.sample(.ledger, .previewMine) }
#Preview("Tint approve small", as: .systemSmall) { ChoresWidget() } timeline: { ChoresEntry.sample(.tint, .previewApprovals) }
#Preview("Tint approve medium", as: .systemMedium) { ChoresWidget() } timeline: { ChoresEntry.sample(.tint, .previewApprovals) }
#Preview("Tint chores large", as: .systemLarge) { ChoresWidget() } timeline: { ChoresEntry.sample(.tint, .previewMine) }
#Preview("Soft approve medium", as: .systemMedium) { ChoresWidget() } timeline: { ChoresEntry.sample(.soft, .previewApprovals) }
#Preview("Soft approve large", as: .systemLarge) { ChoresWidget() } timeline: { ChoresEntry.sample(.soft, .previewApprovals) }
#Preview("Soft chores small", as: .systemSmall) { ChoresWidget() } timeline: { ChoresEntry.sample(.soft, .previewMine) }
#Preview("Compact approve large", as: .systemLarge) { ChoresWidget() } timeline: { ChoresEntry.sample(.compact, .previewApprovals) }
#Preview("Compact approve small", as: .systemSmall) { ChoresWidget() } timeline: { ChoresEntry.sample(.compact, .previewApprovals) }
#Preview("Compact chores large", as: .systemLarge) { ChoresWidget() } timeline: { ChoresEntry.sample(.compact, .previewMine) }
#Preview("Notice medium", as: .systemMedium) {
    ChoresWidget()
} timeline: { ChoresEntry.sample(.native, .previewApprovals, notice: CompanionReviewSupport.failedNotice) }
#Preview("Notice tint", as: .systemMedium) {
    ChoresWidget()
} timeline: { ChoresEntry.sample(.tint, .previewApprovals, notice: CompanionReviewSupport.signInNotice) }
#Preview("Nothing to approve small", as: .systemSmall) { ChoresWidget() } timeline: { ChoresEntry.sample(.native, .previewNothing) }
#Preview("No chores small", as: .systemSmall) { ChoresWidget() } timeline: { ChoresEntry.sample(.soft, ChoresModel.make(lists: [], mode: .automatic, now: .now)) }
#Preview("Hidden approve medium", as: .systemMedium) { ChoresWidget() } timeline: { ChoresEntry.sample(.native, .previewApprovals, hide: true) }
