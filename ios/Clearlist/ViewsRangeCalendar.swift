//
//  ViewsRangeCalendar.swift
//  Clearlist
//
//  The range calendar (F2, docs/plans/designs/F2-fewer-taps-itineraries.md §4.3): two taps set a stop's or a trip's
//  days, where two date pickers took seven. One view for Stop Details, Trip Details and New List's When row. The rules
//  are the pure `DateRangePick` and `CalendarMonth` (UtilitiesDateRange.swift). Android: `RangeCalendar.kt`.
//

import SwiftUI

struct RangeCalendar: View {
    @Binding var pick: DateRangePick
    /// Today as a local date, in the zone the days read in: bold in the grid, and the month shown with no first day.
    let today: String
    /// The first and last days' fill, and what's drawn on it: the style's filled accent and its ink, or a list's base
    /// colour and `ListColors.onBase` (white on the dark-mode accents read at 1.1–2.9:1).
    var accent: Color = Theme.current.accentFill
    var onAccent: Color = Theme.current.onAccentFill

    @Environment(\.locale) private var locale
    @Environment(\.calendar) private var calendar
    @State private var year: Int
    @State private var month: Int
    /// Counts day taps, for the selection haptic: a range set from outside (Stop Details loading a stop's dates) is silent.
    @State private var taps = 0

    /// Opens on the month of the first day, else today's (F2 §4.3, "Opening").
    init(pick: Binding<DateRangePick>, today: String, accent: Color = Theme.current.accentFill,
         onAccent: Color = Theme.current.onAccentFill) {
        _pick = pick
        self.today = today
        self.accent = accent
        self.onAccent = onAccent
        let shown = RangeCalendar.month(of: pick.wrappedValue.first ?? today)
        _year = State(initialValue: shown.year)
        _month = State(initialValue: shown.month)
    }

    private var weeks: [[String?]] {
        CalendarMonth.weeks(year: year, month: month, firstWeekday: calendar.firstWeekday)
    }

    var body: some View {
        VStack(spacing: 6) {
            header
            weekdayInitials
            VStack(spacing: 2) {
                ForEach(Array(weeks.enumerated()), id: \.offset) { _, week in
                    HStack(spacing: 0) {
                        ForEach(0..<7, id: \.self) { column in cell(week[column]) }
                    }
                }
            }
            Text(caption)
                .font(.app(.footnote))
                .foregroundStyle(.secondary)
                .frame(maxWidth: .infinity, alignment: .leading)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityIdentifier("range-caption")
        }
        .padding(.vertical, 4)
        .sensoryFeedback(.selection, trigger: taps)
        // A first day set from outside (the sheet loading a stop's dates) brings its month into view. A tap never
        // moves the month: the days it can tap are all in the month shown.
        .onChange(of: pick.first) { _, first in
            guard let first else { return }
            let shown = RangeCalendar.month(of: first)
            year = shown.year
            month = shown.month
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("range-calendar")
    }

    // MARK: Parts

    private var header: some View {
        HStack(spacing: 0) {
            Button { step(-1) } label: {
                Image(systemName: "chevron.left").frame(width: 44, height: 44).contentShape(Rectangle())
            }
            .buttonStyle(.borderless)
            .accessibilityLabel("Previous Month")
            .accessibilityIdentifier("range-previous-month")
            Spacer(minLength: 4)
            Text(verbatim: TripText.monthTitle(year: year, month: month, locale: locale))
                .font(.app(.headline))
                .multilineTextAlignment(.center)
                .accessibilityAddTraits(.isHeader)
                .accessibilityAdjustableAction { direction in
                    switch direction {
                    case .increment: step(1)
                    case .decrement: step(-1)
                    @unknown default: break
                    }
                }
            Spacer(minLength: 4)
            Button { step(1) } label: {
                Image(systemName: "chevron.right").frame(width: 44, height: 44).contentShape(Rectangle())
            }
            .buttonStyle(.borderless)
            .accessibilityLabel("Next Month")
            .accessibilityIdentifier("range-next-month")
        }
    }

    private var weekdayInitials: some View {
        let symbols = calendar.veryShortStandaloneWeekdaySymbols
        return HStack(spacing: 0) {
            ForEach(CalendarMonth.weekdayOrder(firstWeekday: calendar.firstWeekday), id: \.self) { weekday in
                Text(verbatim: symbols.indices.contains(weekday - 1) ? symbols[weekday - 1] : "")
                    .font(.app(.caption))
                    .foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity)
            }
        }
        .accessibilityHidden(true)
    }

    @ViewBuilder
    private func cell(_ day: String?) -> some View {
        if let day {
            let ends = pick.saved
            let isFirst = ends?.first == day
            let isLast = ends.map { $0.last == day && $0.last != $0.first } ?? false
            let inRange = pick.contains(day)
            Button {
                pick = pick.tap(day)
                taps += 1
            } label: {
                Text(verbatim: TripText.dayOfMonth(day, locale: locale))
                    .font(.app(.body, weight: day == today ? .bold : nil))
                    .monospacedDigit()
                    .lineLimit(1)
                    .minimumScaleFactor(0.5)
                    .foregroundStyle(isFirst || isLast ? onAccent : Theme.current.text)
                    .frame(maxWidth: .infinity, minHeight: 44)
                    .background {
                        if isFirst || isLast {
                            RoundedRectangle(cornerRadius: 10, style: .continuous).fill(accent)
                        } else if inRange {
                            RoundedRectangle(cornerRadius: 10, style: .continuous).fill(accent.opacity(0.2))
                        }
                    }
                    .contentShape(Rectangle())
            }
            .buttonStyle(.borderless)
            .disabled(!pick.canTap(day))
            .accessibilityLabel(TripText.longDate(day, locale: locale))
            .accessibilityValue(isFirst ? "First day" : isLast ? "Last day" : "")
            .accessibilityAddTraits(inRange ? .isSelected : [])
            .accessibilityIdentifier("range-day-\(day)")
        } else {
            Color.clear.frame(maxWidth: .infinity, minHeight: 44).accessibilityHidden(true)
        }
    }

    private var caption: String {
        if pick.awaitingLast { return "Tap the last day" }
        guard let (first, last) = pick.saved, let count = pick.dayCount else { return "Tap the first day" }
        return "\(TripText.dayRange(first: first, last: last, locale: locale)) · \(TripText.dayCount(count))"
    }

    // MARK: Months

    /// The year and month of `day`; the phone's current month for text that isn't a date.
    private static func month(of day: String) -> (year: Int, month: Int) {
        if let (y, m, _) = TripTime.parseDay(day) { return (y, m) }
        let now = Calendar(identifier: .gregorian).dateComponents([.year, .month], from: Date())
        return (now.year ?? 2026, now.month ?? 1)
    }

    private func step(_ months: Int) {
        let next = CalendarMonth.adding(months, year: year, month: month)
        year = next.year
        month = next.month
    }
}

#Preview {
    @Previewable @State var pick = DateRangePick(first: "2026-06-03", last: "2026-06-06")
    Form { RangeCalendar(pick: $pick, today: "2026-06-04") }
}
