//
//  ClearlistWidgetViews.swift
//  ClearlistWidget
//
//  The List widget's families (docs/widgets/DESIGN.md §3.3, §5.1): small, medium and large for the Home Screen, and
//  the Lock Screen's circular, rectangular and inline. Each is drawn in the chosen style from `WidgetLook`, the parts
//  from WidgetComponents.swift and the content from `ListWidgetModel`. The views take `family` and `look` as
//  parameters, so the in-app gallery can draw any family in any style.
//
//  Rules every row follows: a pending tick counts as left and shows the `clock` glyph with no tap target (W12); a row
//  the person can't change shows a bullet (S18); the large rows tick only when the snapshot says a tap does something
//  (`tick`, W10, W16); "+" appears only when `canAdd` (W20). With "Hide on Lock Screen", every name the widget draws is
//  `privacySensitive` (W25); counts, rings and glyphs stay.
//

import WidgetKit
import SwiftUI
import AppIntents

// MARK: - Entry View (dispatches by family)

struct ClearlistWidgetEntryView: View {
    let entry: ClearlistEntry
    @Environment(\.widgetFamily) private var family

    var body: some View {
        WidgetStyled(option: entry.style, appStyleRaw: entry.appStyleRaw,
                     listHex: entry.snapshot?.accentColorHex ?? Self.fallbackHex) { look in
            ListWidgetContent(entry: entry, family: family, look: look)
        }
    }

    /// The app's own indigo, for the empty state.
    private static let fallbackHex = "#5856D6"
}

/// The widget for one family and look. The entry view and the in-app gallery both draw through this.
struct ListWidgetContent: View {
    let entry: ClearlistEntry
    let family: WidgetFamily
    let look: WidgetLook

    var body: some View {
        switch family {
        case .systemMedium: MediumWidgetView(entry: entry, look: look)
        case .systemLarge: LargeWidgetView(entry: entry, look: look)
        case .accessoryCircular: AccessoryCircularView(entry: entry, look: look)
        case .accessoryRectangular: AccessoryRectangularView(entry: entry, look: look)
        case .accessoryInline: AccessoryInlineView(entry: entry, look: look)
        default: SmallWidgetView(entry: entry, look: look)
        }
    }
}

// MARK: - Small Widget
//
// Ring with the count left and "left" · list emoji + name

struct SmallWidgetView: View {
    let entry: ClearlistEntry
    let look: WidgetLook

    var body: some View {
        if let s = entry.snapshot {
            let hide = entry.hideOnLockScreen
            let left = ListWidgetModel.left(s)
            VStack(spacing: 10) {
                // Budget ring when the list has a spend target, otherwise check-off progress.
                // budgetUsageRatio is finite; clamping keeps the ring and the Int below in range.
                let ratio = s.budgetUsageRatio.map { min(max($0, 0), 9.99) }
                let ringValue = ratio.map { min($0, 1) } ?? s.progress
                WidgetRing(look: look, progress: ringValue, diameter: look.pt(82, compact: 76),
                           lineWidth: look.smallRingStroke, progressColor: budgetColor(s)) {
                    VStack(spacing: 0) {
                        if let ratio {
                            Text("\(Int((ratio * 100).rounded()))%")
                                .font(look.countFont(look.pt(22, compact: 20)))
                            Text("budget")
                                .font(look.font(10, weight: .medium))
                                .foregroundStyle(look.secondaryText)
                        } else if s.items.isEmpty {
                            // OWNER REVIEW: "Add items in ClearList".
                            Text(ListWidgetCopy.noItems)
                                .font(look.font(9, weight: .medium))
                                .foregroundStyle(look.secondaryText)
                                .multilineTextAlignment(.center)
                                .lineLimit(3)
                                .minimumScaleFactor(0.8)
                                .frame(width: look.pt(82, compact: 76) - 2 * look.smallRingStroke - 8)
                        } else if left == 0 {
                            Image(systemName: "checkmark")
                                .font(.system(size: 24, weight: .bold))
                                .widgetAccentable()
                            Text("Done")
                                .font(look.font(11, weight: .medium))
                                .foregroundStyle(look.secondaryText)
                        } else {
                            Text("\(left)")
                                .font(look.countFont(look.style == .tint ? 26 : look.pt(24, compact: 22)))
                                .widgetAccentable()
                            Text("left")
                                .font(look.font(11, weight: .medium))
                                .foregroundStyle(look.secondaryText)
                        }
                    }
                }

                // List label
                HStack(spacing: 4) {
                    if let marker = look.markerSize {
                        Circle().fill(look.markerColor).frame(width: marker, height: marker).widgetAccentable()
                    }
                    Text(s.emoji)
                        .font(.system(size: 13))
                        .sensitive(hide)
                    Text(s.name)
                        .font(look.font(12, weight: .semibold))
                        .lineLimit(1)
                        .sensitive(hide)
                }
            }
            // The ring, count, emoji and name are one sentence, not four fragments.
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(s.spokenSummary)
            .widgetURL(listURL(s))
        } else {
            WidgetEmptyStateView(look: look)
        }
    }
}

// MARK: - Medium Widget
//
// Header (emoji, name, mini ring and "5 left", "+") · up to 4 [5] rows · Native's accent line

struct MediumWidgetView: View {
    let entry: ClearlistEntry
    let look: WidgetLook

    var body: some View {
        if let s = entry.snapshot {
            let hide = entry.hideOnLockScreen
            let event = liveEvent(s, at: entry.date)
            // The countdown row takes one item row's place.
            let rows = look.isCompact ? 5 : 4
            let shown = ListWidgetModel.rows(s, limit: event == nil ? rows : rows - 1)
            VStack(alignment: .leading, spacing: 0) {

                // ── Header ──────────────────────────────────────────────
                ListWidgetHeader(look: look, snapshot: s, hide: hide, emojiSize: 15, nameSize: look.pt(15, compact: 13),
                                 ringSize: 18, ringStroke: 2.5, countSize: 12, plusSize: 26)
                    .frame(height: 22)
                    .padding(.bottom, 5)

                if let event {
                    WidgetEventCountdown(look: look, eventDate: event, now: entry.date)
                        .padding(.bottom, 5)
                }

                WidgetHeaderRule(look: look).padding(.bottom, 5)

                // ── Item rows ────────────────────────────────────────────
                if s.items.isEmpty {
                    WidgetNoItemsLine(look: look)
                } else {
                    WidgetPanel(look: look) {
                        VStack(spacing: 0) {
                            ForEach(Array(shown.enumerated()), id: \.element.id) { index, item in
                                if index > 0 { WidgetRowSeparator(look: look) }
                                ListWidgetRow(look: look, list: s, item: item, hide: hide, large: false)
                            }
                        }
                    }
                }

                Spacer(minLength: 4)

                // ── Accent line (Native) ─────────────────────────────────
                if let line = look.footLine {
                    line
                        .frame(height: 3)
                        .clipShape(Capsule())
                        .opacity(0.65)
                        .widgetAccentable()
                }
            }
            .widgetURL(listURL(s))
        } else {
            WidgetEmptyStateView(look: look)
        }
    }
}

// MARK: - Large Widget
//
// Header (ring, "5 left", "+") · up to 8 [12] rows with interactive checkboxes · progress bar

struct LargeWidgetView: View {
    let entry: ClearlistEntry
    let look: WidgetLook

    var body: some View {
        if let s = entry.snapshot {
            let hide = entry.hideOnLockScreen
            let event = liveEvent(s, at: entry.date)
            let rows = look.isCompact ? 12 : 8
            let shown = ListWidgetModel.rows(s, limit: event == nil ? rows : rows - 1)
            VStack(alignment: .leading, spacing: 0) {

                // ── Header ──────────────────────────────────────────────
                ListWidgetHeader(look: look, snapshot: s, hide: hide, emojiSize: 17, nameSize: look.pt(17, compact: 15),
                                 ringSize: 22, ringStroke: 3, countSize: 13, plusSize: 28)
                    .frame(height: 26)
                    .padding(.bottom, 6)

                if let event {
                    WidgetEventCountdown(look: look, eventDate: event, now: entry.date)
                        .padding(.bottom, 6)
                }

                WidgetHeaderRule(look: look).padding(.bottom, 6)

                // ── Item rows: a button where a tap does something ────────────
                if s.items.isEmpty {
                    WidgetNoItemsLine(look: look)
                } else {
                    WidgetPanel(look: look) {
                        VStack(spacing: 0) {
                            ForEach(Array(shown.enumerated()), id: \.element.id) { index, item in
                                if index > 0 { WidgetRowSeparator(look: look) }
                                ListWidgetRow(look: look, list: s, item: item, hide: hide, large: true)
                            }
                        }
                    }
                }

                Spacer(minLength: 6)

                // ── Progress bar ────────────────────────────────────────
                WidgetProgressBar(look: look, progress: s.progress)
            }
            .widgetURL(listURL(s))
        } else {
            WidgetEmptyStateView(look: look)
        }
    }
}

// MARK: - Header and rows

/// The medium and large header: marker, emoji and name, then the ring and "5 left", then "+" when the person can add.
private struct ListWidgetHeader: View {
    let look: WidgetLook
    let snapshot: WidgetListSnapshot
    let hide: Bool
    let emojiSize: CGFloat
    let nameSize: CGFloat
    let ringSize: CGFloat
    let ringStroke: CGFloat
    let countSize: CGFloat
    let plusSize: CGFloat

    var body: some View {
        let left = ListWidgetModel.left(snapshot)
        WidgetHeader(look: look, emoji: snapshot.emoji, name: snapshot.name, emojiSize: emojiSize, nameSize: nameSize,
                     spoken: snapshot.spokenSummary, hideName: hide) {
            HStack(spacing: 5) {
                WidgetRing(look: look, progress: snapshot.progress, diameter: ringSize,
                           lineWidth: look.style == .ledger ? 1 : ringStroke) { EmptyView() }
                Text(ListWidgetModel.leftText(left))
                    .font(look.countFont(countSize))
                    .foregroundStyle(look.secondaryText)
                    .widgetAccentable()
                    .lineLimit(1)
            }
        } action: {
            if snapshot.canAdd == true {
                Link(destination: addURL(snapshot)) {
                    // 44 × 44 to touch, drawn at `plusSize`; the negative padding keeps the header's own height.
                    WidgetGlyph(systemName: "plus", look: look, size: plusSize)
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .padding(.vertical, -(44 - plusSize) / 2)
                .padding(.trailing, -(44 - plusSize) / 2)
                .accessibilityLabel("Add Item")
            }
        }
    }
}

/// One row: its glyph, emoji, name, chips and quantity. On the large widget it is a button when a tap does something.
private struct ListWidgetRow: View {
    let look: WidgetLook
    let list: WidgetListSnapshot
    let item: WidgetItemSnapshot
    let hide: Bool
    let large: Bool

    private var state: WidgetCheckbox.State { rowState(item) }

    var body: some View {
        if large, ToggleItemIntent.tapIsOffered(item) {
            Button(intent: ToggleItemIntent(listID: list.id, itemID: item.id, isChecked: item.isChecked, accountScope: list.accountScope ?? "")) {
                content
            }
            .buttonStyle(.plain)
            .accessibilityLabel(label)
            .accessibilityHint(item.isChecked ? "Puts it back" : "Collects it")
        } else {
            content
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(label)
                .accessibilityValue(item.isPending == true ? "Waiting for approval" : "")
        }
    }

    private var label: String {
        item.quantityText.isEmpty ? "\(item.emoji) \(item.name)" : "\(item.emoji) \(item.name), \(item.quantityText)"
    }

    private var content: some View {
        let chips = large ? (look.isCompact ? [ListWidgetModel.assigneeChip(item)] : ListWidgetModel.chips(item).map(Optional.some)) : [ListWidgetModel.assigneeChip(item)]
        return HStack(spacing: large ? 8 : 6) {
            if large {
                WidgetCheckbox(look: look, state: state, size: look.pt(15, compact: 13))
            } else if state == .pending || state == .refused {
                // Medium rows aren't tappable: only the clock and the bullet say anything.
                WidgetCheckbox(look: look, state: state, size: 11)
            }
            Text(item.emoji)
                .font(.system(size: large ? look.pt(14, compact: 12) : look.pt(15, compact: 13)))
                .sensitive(hide)
            Text(item.name)
                .font(look.font(large ? look.pt(14, compact: 13) : look.pt(13, compact: 12)))
                .foregroundStyle(item.isChecked ? look.tickedText : look.text)
                .strikethrough(item.isChecked)
                .lineLimit(1)
                .sensitive(hide)
            Spacer(minLength: 4)
            ForEach(Array(chips.compactMap { $0 }.enumerated()), id: \.offset) { _, chip in
                WidgetChip(look: look, text: chip).sensitive(hide)
            }
            if !item.quantityText.isEmpty {
                Text(item.quantityText)
                    .font(look.font(large ? look.pt(12, compact: 11) : look.pt(11, compact: 10)))
                    .foregroundStyle(look.secondaryText)
            }
        }
        .padding(.vertical, large ? look.pt(4, compact: 1.5) : look.pt(2, compact: 1))
        .contentShape(Rectangle())
    }
}

/// What a row's leading glyph shows: waiting, ticked, a tap that does something, or a row the person can't change.
private func rowState(_ item: WidgetItemSnapshot) -> WidgetCheckbox.State {
    if item.isPending == true { return .pending }
    if item.isChecked { return .ticked }
    return ToggleItemIntent.tapIsOffered(item) ? .unticked : .refused
}

// MARK: - Accessory families

/// Circular: a gauge from 0 to the total at the ticked count (a pending tick isn't ticked), the count left inside.
struct AccessoryCircularView: View {
    let entry: ClearlistEntry
    let look: WidgetLook

    var body: some View {
        if let s = entry.snapshot {
            let left = ListWidgetModel.left(s)
            ZStack {
                AccessoryWidgetBackground()
                if look.style == .ledger {
                    // Ledger's own ring: 1.5 pt, butt caps.
                    WidgetRing(look: look, progress: s.progress, diameter: 58, lineWidth: 1.5) { count(left, total: s.totalCount) }
                } else {
                    Gauge(value: Double(s.checkedCount), in: 0...Double(max(s.totalCount, 1))) {
                        EmptyView()
                    } currentValueLabel: {
                        count(left, total: s.totalCount)
                    }
                    .gaugeStyle(.accessoryCircularCapacity)
                }
            }
            .widgetURL(listURL(s))
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(s.spokenSummary)
        } else {
            Image(systemName: "checklist").widgetAccentable()
        }
    }

    @ViewBuilder private func count(_ left: Int, total: Int) -> some View {
        if total > 0 && left == 0 {
            Image(systemName: "checkmark").font(.system(size: 16, weight: .bold))
        } else {
            Text("\(left)").font(look.countFont(18))
        }
    }
}

/// Rectangular: the name, then the next three items; "All done" when nothing is left.
struct AccessoryRectangularView: View {
    let entry: ClearlistEntry
    let look: WidgetLook

    var body: some View {
        if let s = entry.snapshot {
            let hide = entry.hideOnLockScreen
            let next = ListWidgetModel.rows(s, limit: s.items.count).filter { !$0.isChecked }.prefix(3)
            VStack(alignment: .leading, spacing: 0) {
                Text("\(s.emoji) \(s.name)")
                    .font(.headline)
                    .lineLimit(1)
                    .sensitive(hide)
                    .widgetAccentable()
                if s.items.isEmpty {
                    Text(ListWidgetCopy.noItems).font(.body).lineLimit(1)
                } else if next.isEmpty {
                    // OWNER REVIEW.
                    Text("All done").font(.body).lineLimit(1)
                } else {
                    ForEach(Array(next), id: \.id) { item in
                        Text("\(item.isPending == true ? "\u{25F7}" : "\u{25E6}") \(item.name)")
                            .font(.body)
                            .lineLimit(1)
                            .sensitive(hide)
                    }
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .widgetURL(listURL(s))
        } else {
            Text("Open ClearList to sync lists").font(.body)
        }
    }
}

/// Inline: "🛒 Groceries · 5 left", or "· Done". One line of text, so the whole line is hidden when names are.
struct AccessoryInlineView: View {
    let entry: ClearlistEntry
    let look: WidgetLook

    var body: some View {
        if let s = entry.snapshot {
            let left = ListWidgetModel.left(s)
            Text("\(s.emoji) \(s.name) · \(left > 0 || s.items.isEmpty ? "\(left) left" : "Done")")
                .sensitive(entry.hideOnLockScreen)
                .widgetURL(listURL(s))
        } else {
            Text("ClearList · Open to sync")
        }
    }
}

// MARK: - Event Countdown

/// The list's event: "2 days, 14 hours" far out, a ticking timer in its final
/// day, then "It's time!". The provider adds timeline entries at each change.
private struct WidgetEventCountdown: View {
    let look: WidgetLook
    let eventDate: Date
    let now: Date

    var body: some View {
        HStack(spacing: 4) {
            if EventPhase(date: eventDate, now: now) == .upcoming {
                Image(systemName: "timer")
                if eventDate.timeIntervalSince(now) <= 86_400 {
                    Text(timerInterval: now...eventDate, countsDown: true)
                        .monospacedDigit()
                } else {
                    Text(eventDate, style: .relative)
                }
            } else {
                Image(systemName: "party.popper.fill")
                Text("It's time!")
            }
        }
        .font(look.font(12, weight: .semibold))
        .foregroundStyle(look.accentText)
        .widgetAccentable()
        .lineLimit(1)
    }
}

// MARK: - Empty states

private struct WidgetEmptyStateView: View {
    let look: WidgetLook

    var body: some View {
        VStack(spacing: 8) {
            Image(systemName: "checklist")
                .font(.system(size: 30))
                .foregroundStyle(look.secondaryText)
            Text("Open ClearList to sync lists")
                .font(look.font(12))
                .foregroundStyle(look.secondaryText)
                .multilineTextAlignment(.center)
        }
    }
}

/// A list with no items: the ring is at 0 and this line says where to add them.
private struct WidgetNoItemsLine: View {
    let look: WidgetLook

    var body: some View {
        Text(ListWidgetCopy.noItems)
            .font(look.font(13))
            .foregroundStyle(look.secondaryText)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}

/// OWNER REVIEW: the List widget's own words. None of them promises anything.
enum ListWidgetCopy {
    static let noItems = "Add items in ClearList"
}

// MARK: - Helpers

/// Deep link URL for tapping the widget — opens the specific list in the app.
private func listURL(_ s: WidgetListSnapshot) -> URL {
    s.deepLink
}

/// `clearlist://add?list=`: the list with its add bar focused (W20, W21).
private func addURL(_ s: WidgetListSnapshot) -> URL {
    DeepLinkRoute.add(list: s.id.lowercased()).url ?? s.deepLink
}

/// The list's event date while its countdown still shows (until the celebration ends).
private func liveEvent(_ s: WidgetListSnapshot, at now: Date) -> Date? {
    s.liveEvent(at: now)
}

/// The budget ring goes orange near the limit and red once spend passes it; nil keeps the style's own colour.
private func budgetColor(_ s: WidgetListSnapshot) -> Color? {
    guard let ratio = s.budgetUsageRatio else { return nil }
    if ratio >= 1 { return .red }
    if ratio >= 0.8 { return .orange }
    return nil
}

extension View {
    /// Redacted on the Lock Screen and in StandBy when the widget's "Hide on Lock Screen" is on (W25).
    func sensitive(_ hide: Bool) -> some View { privacySensitive(hide) }
}

// MARK: - Previews

extension WidgetListSnapshot {
    /// A shared chores list as a member sees it: chips, a held tick, a refused row, a due date and "+".
    static var previewShared: WidgetListSnapshot {
        func item(_ id: String, _ name: String, _ emoji: String, checked: Bool = false, tick: String = "allowed", quantity: Double = 1,
                  unit: String = "each", pending: Bool = false, assignee: String? = nil, mine: Bool = false, by: String? = nil) -> WidgetItemSnapshot {
            var item = WidgetItemSnapshot(id: id, name: name, emoji: emoji, quantity: quantity, unit: unit, isChecked: checked,
                                          isPending: pending ? true : nil, tick: tick)
            item.assignee = assignee; item.assignedToMe = mine ? true : nil; item.addedBy = by
            return item
        }
        var list = WidgetListSnapshot(
            id: "preview-shared", name: "Home chores", emoji: "🧹", accentColorHex: "#2DD4BF", isPinned: false,
            items: [
                item("1", "Take out bins", "🗑️", assignee: "Sam", mine: true),
                item("2", "Empty dishwasher", "🍽️", tick: "pending", by: "Alex"),
                item("3", "Water plants", "🪴", tick: "pending", pending: true, assignee: "Mia"),
                item("4", "Hoover stairs", "🧽", tick: "refused", assignee: "Alexandria"),
                item("5", "Fold washing", "👕", by: "Bartholomew"),
                item("6", "Feed the cat", "🐈", checked: true, assignee: "Sam", mine: true),
                item("7", "Post parcel", "📦", checked: true, tick: "refused"),
            ],
            accountScope: "preview", isReadOnly: false)
        list.canAdd = true; list.isAdmin = false; list.needsApproval = true; list.isShared = true; list.listType = "todo"
        return list
    }

    static var previewDone: WidgetListSnapshot {
        var list = WidgetListSnapshot.sampleData
        list = WidgetListSnapshot(id: list.id, name: list.name, emoji: list.emoji, accentColorHex: list.accentColorHex, isPinned: true,
                                  items: list.items.map { var done = $0; done.isChecked = true; return done },
                                  accountScope: "preview", isReadOnly: false)
        list.canAdd = true
        return list
    }

    static var previewEmpty: WidgetListSnapshot {
        var list = WidgetListSnapshot(id: "preview-empty", name: "Weekend", emoji: "🏕️", accentColorHex: "#FF9500", isPinned: false, items: [],
                                      accountScope: "preview", isReadOnly: false)
        list.canAdd = true
        return list
    }

    static var previewViewOnly: WidgetListSnapshot {
        var list = WidgetListSnapshot.sampleData
        list.isReadOnly = true
        list.canAdd = false
        list.items = list.items.map { var refused = $0; refused.tick = "refused"; return refused }
        return list
    }

    static var previewBudget: WidgetListSnapshot {
        var list = WidgetListSnapshot.sampleData
        list.budget = 100
        list.estimatedSpend = 84
        return list
    }
}

private extension ClearlistEntry {
    static func sample(_ style: WidgetStyleChoice, _ list: WidgetListSnapshot? = .sampleData, hide: Bool = false) -> ClearlistEntry {
        ClearlistEntry(date: .now, snapshot: list, style: style, appStyleRaw: nil, hideOnLockScreen: hide)
    }
}

#Preview("Native small", as: .systemSmall) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.native) }
#Preview("Native medium", as: .systemMedium) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.native, .previewShared) }
#Preview("Native large", as: .systemLarge) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.native, .previewShared) }
#Preview("Native circular", as: .accessoryCircular) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.native) }
#Preview("Native rectangular", as: .accessoryRectangular) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.native) }
#Preview("Native inline", as: .accessoryInline) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.native) }

#Preview("Ledger small", as: .systemSmall) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.ledger) }
#Preview("Ledger medium", as: .systemMedium) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.ledger, .previewShared) }
#Preview("Ledger large", as: .systemLarge) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.ledger, .previewShared) }
#Preview("Ledger circular", as: .accessoryCircular) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.ledger) }
#Preview("Ledger rectangular", as: .accessoryRectangular) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.ledger) }
#Preview("Ledger inline", as: .accessoryInline) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.ledger) }

#Preview("Tint small", as: .systemSmall) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.tint) }
#Preview("Tint medium", as: .systemMedium) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.tint, .previewShared) }
#Preview("Tint large", as: .systemLarge) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.tint, .previewShared) }
#Preview("Tint circular", as: .accessoryCircular) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.tint) }
#Preview("Tint rectangular", as: .accessoryRectangular) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.tint) }
#Preview("Tint inline", as: .accessoryInline) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.tint) }

#Preview("Soft small", as: .systemSmall) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.soft) }
#Preview("Soft medium", as: .systemMedium) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.soft, .previewShared) }
#Preview("Soft large", as: .systemLarge) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.soft, .previewShared) }
#Preview("Soft circular", as: .accessoryCircular) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.soft) }
#Preview("Soft rectangular", as: .accessoryRectangular) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.soft) }
#Preview("Soft inline", as: .accessoryInline) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.soft) }

#Preview("Compact small", as: .systemSmall) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.compact) }
#Preview("Compact medium", as: .systemMedium) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.compact, .previewShared) }
#Preview("Compact large", as: .systemLarge) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.compact, .previewShared) }
#Preview("Compact circular", as: .accessoryCircular) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.compact) }
#Preview("Compact rectangular", as: .accessoryRectangular) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.compact) }
#Preview("Compact inline", as: .accessoryInline) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.compact) }

// States, in the style that shows them best.
#Preview("Done small", as: .systemSmall) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.soft, .previewDone) }
#Preview("Done medium", as: .systemMedium) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.native, .previewDone) }
#Preview("Done rectangular", as: .accessoryRectangular) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.native, .previewDone) }
#Preview("Done inline", as: .accessoryInline) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.native, .previewDone) }
#Preview("Empty small", as: .systemSmall) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.native, .previewEmpty) }
#Preview("Empty large", as: .systemLarge) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.ledger, .previewEmpty) }
#Preview("Not synced small", as: .systemSmall) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.native, nil) }
#Preview("Not synced rectangular", as: .accessoryRectangular) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.native, nil) }
#Preview("View only large", as: .systemLarge) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.compact, .previewViewOnly) }
#Preview("Budget small", as: .systemSmall) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.native, .previewBudget) }
#Preview("Hidden rectangular", as: .accessoryRectangular) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.native, .previewShared, hide: true) }
#Preview("Hidden medium", as: .systemMedium) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.native, .previewShared, hide: true) }
