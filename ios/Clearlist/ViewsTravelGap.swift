//
//  ViewsTravelGap.swift
//  Clearlist
//
//  The row between two plans that both have a place (holiday plan M6): a mode icon and the travel time, then
//  "8 min late" in amber when the trip won't fit, else "Leave by 10:42" during the trip. Tapping it changes the
//  mode for this gap (stored on the earlier plan as `travelModeToNext`, which syncs) or opens directions.
//  Used by the Day screen and the stop agenda. Icons are SF Symbols (figure.walk, tram.fill, car.fill), like the
//  rest of the app's chrome, rather than the emoji of the plan's wording.
//
//  Identifiers (ids use the earlier plan's lowercase uuid):
//    gap-<from>                   the row (a menu button); its label is the spoken sentence
//    gap-mode-<from>-<mode>       "Walk", "Drive", "Transit" in its menu
//    gap-apple-<from>, gap-google-<from>   "Directions in Apple Maps" / "… Google Maps"
//

import SwiftData
import SwiftUI

/// The per-device default travel mode (Settings ▸ Lists). M5's schema has a mode per plan but none per trip, so
/// the default is a device setting, like "Shift Later Plans".
nonisolated enum TravelDefaults {
    static let key = "clearlist.trip.defaultTravelMode"
    static var mode: TravelMode { TravelMode.effective(UserDefaults.standard.string(forKey: key), fallback: .walk) }
}

extension ListItem {
    /// The plan's place as a point for routing.
    var travelPoint: TravelPoint? { place.map { TravelPoint(lat: $0.latitude, lng: $0.longitude) } }
}

extension TravelRequests {
    /// The gap from `from` to `to` exactly as the gap row asks for it (`TravelGapSlot.makeRequest`): the earlier plan's
    /// mode (else the device default), departure = its planEnd, keyed in `zone`. Nil unless both have places, and nil
    /// when the earlier plan ends elsewhere (`TravelMode.noGap`, a flight's departure).
    @MainActor static func gap(from: ListItem, to: ListItem, zone: TimeZone) -> TravelRequest? {
        let mode = TravelMode.effective(from.travelModeToNext, fallback: TravelDefaults.mode)
        return TravelGapSlot.makeRequest(from: from, to: to, mode: mode, zone: zone)
    }
}

struct TravelGapSlot: View {
    let from: ListItem
    let to: ListItem
    let stop: ClearList
    let zone: TimeZone
    let tripDays: [String]
    /// Space on the leading side (the Day screen's time rail).
    var leading: CGFloat = 0
    /// False on a page that isn't on screen (a neighbouring day): it doesn't ask for anything.
    var active: Bool = true
    var canEdit: Bool = true
    /// True in a scroll view that builds all its rows at once (the stop agenda, 1.47): the row asks only while it's on
    /// screen, as it did when the agenda built rows only as they came into view.
    var asksOnlyOnScreen = false

    @Environment(\.modelContext) private var modelContext
    @Environment(\.dynamicTypeSize) private var typeSize
    @AppStorage(TravelDefaults.key) private var defaultRaw = TravelMode.walk.rawValue
    /// Whether the row is in the scroll view's visible area (`asksOnlyOnScreen` only).
    @State private var onScreen = false
    private let store = TravelETAStore.shared

    private var fromID: String { from.id.uuidString.lowercased() }
    private var mode: TravelMode { TravelMode.effective(from.travelModeToNext, fallback: TravelMode.effective(defaultRaw, fallback: .walk)) }

    private var request: TravelRequest? { Self.makeRequest(from: from, to: to, mode: mode, zone: zone) }

    /// What the row asks the ETA store for, or nil: nothing when either plan has no place, and nothing when the
    /// earlier plan "ends elsewhere" (`travelModeToNext == "none"`, a flight's departure): no row, no request.
    static func makeRequest(from: ListItem, to: ListItem, mode: TravelMode, zone: TimeZone) -> TravelRequest? {
        guard from.travelModeToNext != TravelMode.noGap, let a = from.travelPoint, let b = to.travelPoint else { return nil }
        let departure = TravelKey.departure(from.planEnd.map(TripTime.epoch), mode: mode) // none for a walk: one key all week
        return TravelRequest(key: TravelKey.key(from: a, to: b, mode: mode, departure: departure, zone: zone),
                             from: a, to: b, mode: mode, departure: departure)
    }

    private var value: TravelValue? { request.flatMap { store.value(for: $0) } }
    private var minutes: Int? { value?.seconds.map(TravelMath.minutes(seconds:)) }

    private func verdict(at now: Date) -> TravelMath.Verdict {
        guard let minutes else { return .none }
        let today = TripTime.localDate(now, zone: zone)
        let shows = TravelMath.showsLeaveBy(day: from.dayDate ?? "", today: today, tripFirst: tripDays.first, tripLast: tripDays.last)
        return TravelMath.verdict(travelMinutes: minutes, end: from.planEnd.map(TripTime.epoch), nextStart: to.startAt.map(TripTime.epoch),
                                  showsLeaveBy: shows, now: TripTime.epoch(now))
    }

    private func leaveByText(_ verdict: TravelMath.Verdict) -> String? {
        guard case .leaveBy(let epoch) = verdict else { return nil }
        return TripText.time(Date(timeIntervalSince1970: TimeInterval(epoch)), zone: zone)
    }

    private func spoken(_ verdict: TravelMath.Verdict) -> String {
        guard let minutes else { return "Directions \(TravelText.spokenMode(mode)) to \(to.name)" }
        var text = "\(TravelText.spoken(minutes: minutes)) \(TravelText.spokenMode(mode)) to \(to.name)"
        switch verdict {
        case .late(let late): text += "; \(TravelText.spoken(minutes: late)) late"
        case .leaveBy: if let clock = leaveByText(verdict) { text += "; leave by \(clock)" }
        case .none: break
        }
        if value?.isStale == true { text += "; last known" }
        return text
    }

    /// Whether the row asks for its travel time now.
    private var asks: Bool { active && (!asksOnlyOnScreen || onScreen) }

    var body: some View {
        if let request {
            // "Leave by" moves with the clock: the row is redrawn every minute while it is on screen.
            TimelineView(.everyMinute) { _ in row(verdict: verdict(at: store.now)) }
                .task(id: "\(asks)|\(request.key)") {
                    // Ask only while this row is on screen on the current page; leaving (scrolling away, swiping to
                    // another day) takes a still-waiting request back, so the second of waiting is a dwell time.
                    guard asks else { return }
                    let slot = "\(fromID)|\(to.id.uuidString.lowercased())"
                    store.want(slot: slot, request)
                    try? await Task.sleep(for: .seconds(86_400))
                    store.unwant(slot: slot, request)
                }
                .modifier(OnScreenTracker(enabled: asksOnlyOnScreen, onScreen: $onScreen))
        }
    }

    private func row(verdict: TravelMath.Verdict) -> some View {
        let stale = value?.isStale == true
        let leaveClock = leaveByText(verdict)
        return HStack(spacing: 8) {
            Color.clear.frame(width: leading)
            Menu { menu } label: {
                // At the accessibility sizes the late or leave-by words stack under the time instead of clipping.
                let layout = typeSize.isAccessibilitySize
                    ? AnyLayout(VStackLayout(alignment: .leading, spacing: 2)) : AnyLayout(HStackLayout(spacing: 6))
                layout {
                    HStack(spacing: 6) {
                        Image(systemName: TravelText.symbol(mode))
                            .imageScale(.small)
                        Text(minutes.map(TravelText.time(minutes:)) ?? "Directions")
                            .monospacedDigit()
                    }
                    switch verdict {
                    case .late(let late):
                        HStack(spacing: 6) {
                            Image(systemName: "exclamationmark.triangle.fill").imageScale(.small).foregroundStyle(Color.warningText)
                            Text(TravelText.late(minutes: late)).foregroundStyle(Color.warningText)
                        }
                    case .leaveBy:
                        if let leaveClock { Text("· " + TravelText.leaveBy(leaveClock)) }
                    case .none:
                        EmptyView()
                    }
                    // Colour alone must not be the cue that a time is old.
                    if stale { Text("· last known") }
                }
                .font(.app(.footnote, weight: .medium))
                .foregroundStyle(stale ? AnyShapeStyle(Theme.current.textTertiary) : AnyShapeStyle(.secondary))
                .frame(minHeight: 44, alignment: .leading)
                .contentShape(Rectangle())
            }
            .menuStyle(.button)
            .buttonStyle(.plain)
            .accessibilityLabel(spoken(verdict))
            .accessibilityHint("Change how you travel, or open directions")
            .accessibilityIdentifier("gap-\(fromID)")
            Spacer(minLength: 0)
        }
        .padding(.horizontal, leading == 0 ? 16 : 0)
    }

    @ViewBuilder
    private var menu: some View {
        if canEdit {
            ForEach(TravelMode.allCases, id: \.self) { option in
                Button { set(option) } label: {
                    if option == mode {
                        Label(TravelText.modeName(option), systemImage: "checkmark")
                    } else {
                        Label(TravelText.modeName(option), systemImage: TravelText.symbol(option))
                    }
                }
                .accessibilityIdentifier("gap-mode-\(fromID)-\(option.rawValue)")
            }
            Divider()
        }
        if let request {
            Button {
                if let url = TravelDirections.appleMaps(from: request.from, to: request.to, mode: mode) { TravelOpener.openAppleMaps(url) }
            } label: { Label("Directions in Apple Maps", systemImage: "arrow.triangle.turn.up.right.diamond") }
                .accessibilityIdentifier("gap-apple-\(fromID)")
            Button {
                if let url = TravelDirections.googleMaps(from: request.from, to: request.to, mode: mode) { TravelOpener.openGoogleMaps(url) }
            } label: { Label("Directions in Google Maps", systemImage: "arrow.triangle.turn.up.right.diamond") }
                .accessibilityIdentifier("gap-google-\(fromID)")
        }
    }

    private func set(_ option: TravelMode) {
        guard from.travelModeToNext != option.rawValue else { return }
        from.travelModeToNext = option.rawValue
        stop.markAsUpdated()
        try? modelContext.save()
    }
}

/// Keeps `onScreen` up to date with the view's visibility in its scroll view, when `enabled`. Only the row's own state
/// changes, and not its size, so scrolling can't lay anything out again.
private struct OnScreenTracker: ViewModifier {
    let enabled: Bool
    @Binding var onScreen: Bool

    @ViewBuilder func body(content: Content) -> some View {
        if enabled {
            content.onScrollVisibilityChange(threshold: 0.01) { visible in
                if onScreen != visible { onScreen = visible }
            }
        } else {
            content
        }
    }
}
