//
//  ViewsDayMapSheet.swift
//  Clearlist
//
//  The Day map (holiday plan M9a, docs/plans/designs/M9a-now-next-map-optimise.md §3.3): a sheet from the Day screen's
//  "Map" button with numbered pins joined by a dashed line, the selected stop's card with "Directions", and the
//  stops as a list (which VoiceOver users never need the map for). No user location, no geocoding, no directions
//  request: MapKit draws the tiles and the app hands the route to Apple Maps or Google Maps on tap.
//    day-map-sheet, day-map-done, day-map-view, day-map-pin-<uuid>, day-map-card, day-map-open, day-map-google,
//    day-map-row-<uuid>, day-map-unplaced, day-map-empty
//  Deviation: `-clearlist.uiTestMapStub YES` (debug builds) swaps MapKit's `Map` for a plain surface with the same
//  badges, so UI tests never wait on map tiles.
//

import MapKit
import SwiftUI

extension DayMapPlan {
    init(_ item: ListItem) {
        self.init(id: item.id.uuidString.lowercased(), name: item.name, point: item.travelPoint,
                  start: item.startAt.map(TripTime.epoch), checked: item.isChecked, crossedOut: item.isCrossedOut,
                  travelModeToNext: item.travelModeToNext)
    }
}

extension DayMapPin {
    var coordinate: CLLocationCoordinate2D { CLLocationCoordinate2D(latitude: point.lat, longitude: point.lng) }
}

#if DEBUG
enum UITestMapStub {
    static var isOn: Bool { UserDefaults.standard.bool(forKey: "clearlist.uiTestMapStub") }
}
#endif

struct DayMapSheet: View {
    let stop: ClearList
    let lists: [ClearList]
    let day: String

    @Environment(\.dismiss) private var dismiss
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dynamicTypeSize) private var typeSize
    @State private var selection: String?
    @State private var position: MapCameraPosition = .automatic

    private var zone: TimeZone { TripTree.zone(of: stop, in: lists) }
    private var accent: Color { Theme.current.listBaseColor(stop.accentColorHex) }
    private var tripDays: [String] { TripTree.tripDays(rootID: stop.treeRootID, in: lists) }
    private var isToday: Bool { TripTime.localDate(Date(), zone: zone) == day }
    private var now: Int { TripTime.epoch(Date()) }

    var body: some View {
        let items = TripPlanEdits.plans(of: stop, on: day)
        let plans = items.map { DayMapPlan($0) }
        let pins = DayMap.pins(plans, defaultMode: TravelDefaults.mode)
        let byID = Dictionary(items.map { ($0.id.uuidString.lowercased(), $0) }, uniquingKeysWith: { first, _ in first })
        let next = DayMap.nextStop(pins, isToday: isToday, now: now)
        // The choice survives plan edits while its pin exists, else it goes back to the next stop.
        let selected = selection.flatMap { id in pins.contains { $0.id == id } ? id : nil } ?? next
        NavigationStack {
            Group {
                if pins.isEmpty {
                    // The app's empty state (house style 11), as the other empty screens draw it.
                    ContentUnavailableView(DayMapText.emptyTitle, systemImage: "map", description: Text(DayMapText.emptyMessage))
                        .accessibilityElement(children: .combine)
                        .accessibilityIdentifier("day-map-empty")
                } else {
                    content(pins: pins, items: byID, unplaced: DayMap.unplacedCount(plans), selected: selected)
                }
            }
            .background(Theme.current.canvas.ignoresSafeArea())
            .navigationTitle(TripText.dayTitle(number: TripTime.dayNumber(day, in: tripDays) ?? 1, day: day))
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    BarButton("Done", systemImage: "checkmark") { dismiss() }.accessibilityIdentifier("day-map-done")
                }
            }
        }
        .presentationDetents([.large])
        .accessibilityIdentifier("day-map-sheet")
    }

    private func content(pins: [DayMapPin], items: [String: ListItem], unplaced: Int, selected: String?) -> some View {
        GeometryReader { geo in
            VStack(spacing: 0) {
                mapSurface(pins: pins, selected: selected)
                    .frame(height: min(360, geo.size.height * (typeSize.isAccessibilitySize ? 0.35 : 0.45)))
                    .accessibilityIdentifier("day-map-view")
                if let pin = pins.first(where: { $0.id == selected }), let item = items[pin.id] {
                    card(pin: pin, pins: pins, item: item)
                        .padding(.horizontal, 16)
                        .padding(.top, 12)
                }
                List {
                    ForEach(pins) { pin in
                        if let item = items[pin.id] { row(pin: pin, item: item, selected: pin.id == selected) }
                    }
                    if unplaced > 0 {
                        Text(DayMapText.unplaced(unplaced))
                            .appFont(size: 13)
                            .foregroundStyle(.secondary)
                            .listRowBackground(Color.clear)
                            .accessibilityIdentifier("day-map-unplaced")
                    }
                }
                .styledList()
                .listStyle(.plain)
            }
        }
    }

    // MARK: Map

    @ViewBuilder
    private func mapSurface(pins: [DayMapPin], selected: String?) -> some View {
        #if DEBUG
        if UITestMapStub.isOn {
            ScrollView(.horizontal) {
                HStack(spacing: 16) {
                    ForEach(pins) { pin in
                        Button { selection = pin.id } label: {
                            DayMapBadge(number: pin.number, accent: accent, selected: pin.id == selected, done: pin.checked)
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel(DayMapText.pinLabel(number: pin.number, text: pin.name))
                        .accessibilityIdentifier("day-map-pin-\(pin.id)")
                    }
                }
                .padding(16)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(Color.secondarySystemBackground)
        } else {
            map(pins: pins, selected: selected)
        }
        #else
        map(pins: pins, selected: selected)
        #endif
    }

    private func map(pins: [DayMapPin], selected: String?) -> some View {
        Map(position: $position, selection: Binding(get: { selected }, set: { selection = $0 })) {
            ForEach(pins) { pin in
                Annotation(pin.name, coordinate: pin.coordinate, anchor: .center) {
                    DayMapBadge(number: pin.number, accent: accent, selected: pin.id == selected, done: pin.checked)
                        .accessibilityLabel(DayMapText.pinLabel(number: pin.number, text: pin.name))
                        .accessibilityIdentifier("day-map-pin-\(pin.id)")
                }
                .tag(pin.id)
            }
            if pins.count >= 2 {
                MapPolyline(coordinates: pins.map(\.coordinate))
                    .stroke(accent.opacity(0.7), style: StrokeStyle(lineWidth: 3, lineCap: .round, lineJoin: .round, dash: [6, 6]))
            }
        }
        .mapStyle(.standard(pointsOfInterest: .excludingAll))
        .mapControls {
            MapCompass()
            MapScaleView()
        }
    }

    // MARK: Card and rows

    private func details(_ item: ListItem) -> String {
        let time = TripText.planTime(start: item.startAt, end: item.endAt, durationMinutes: item.durationMinutes, zone: zone) ?? "No time"
        if let place = item.placeName, !place.isEmpty, place != item.name { return "\(time) · \(place)" }
        return time
    }

    private func card(pin: DayMapPin, pins: [DayMapPin], item: ListItem) -> some View {
        let layout = typeSize.isAccessibilitySize ? AnyLayout(VStackLayout(alignment: .leading, spacing: 12))
                                                  : AnyLayout(HStackLayout(alignment: .center, spacing: 12))
        return layout {
            VStack(alignment: .leading, spacing: 2) {
                Text(DayMap.caption(pin, pins: pins, isToday: isToday, now: now))
                    .appFont(size: 12, weight: .semibold)
                    .foregroundStyle(.secondary)
                Text(pin.name).appFont(size: 17, weight: .semibold).lineLimit(2)
                Text(details(item)).appFont(size: 15).foregroundStyle(.secondary)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("day-map-card")
            Button {
                if let url = DayMap.appleMaps(to: pin.point, mode: pin.modeIn) { TravelOpener.openAppleMaps(url) }
            } label: { Label("Directions", systemImage: "arrow.triangle.turn.up.right.diamond") }
                .buttonStyle(.borderedProminent)
                .contextMenu {
                    Button {
                        if let url = DayMap.googleMaps(to: pin.point, mode: pin.modeIn) { TravelOpener.openGoogleMaps(url) }
                    } label: { Label("Directions in Google Maps", systemImage: "arrow.triangle.turn.up.right.diamond") }
                        .accessibilityIdentifier("day-map-google")
                }
                .accessibilityIdentifier("day-map-open")
        }
        .padding(12)
        .background(Theme.current.surface, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
    }

    private func row(pin: DayMapPin, item: ListItem, selected: Bool) -> some View {
        Button {
            selection = pin.id
            let region = MKCoordinateRegion(center: pin.coordinate, latitudinalMeters: 1200, longitudinalMeters: 1200)
            if reduceMotion { position = .region(region) } else { withAnimation { position = .region(region) } }
        } label: {
            HStack(spacing: 12) {
                DayMapBadge(number: pin.number, accent: accent, selected: false, done: pin.checked)
                VStack(alignment: .leading, spacing: 2) {
                    Text(pin.name).appFont(size: 17).foregroundStyle(.primary)
                    Text(details(item)).appFont(size: 15).foregroundStyle(.secondary)
                }
                Spacer(minLength: 0)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .listRowBackground(Color.clear)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(DayMapText.pinLabel(number: pin.number, text: planLabel(item)))
        .accessibilityAddTraits(selected ? [.isButton, .isSelected] : .isButton)
        .accessibilityIdentifier("day-map-row-\(pin.id)")
    }

    private func planLabel(_ item: ListItem) -> String {
        TripText.planLabel(name: item.name, start: item.startAt, end: item.endAt, durationMinutes: item.durationMinutes,
                           zone: zone, placeName: item.placeName, bookingRef: item.bookingRef, costMinor: item.costMinor,
                           currency: item.currency, isChecked: item.isChecked, isCrossedOut: item.isCrossedOut)
    }
}

/// A numbered pin: accent disc with a white ring; bigger when selected, faded with a tick when done.
struct DayMapBadge: View {
    let number: Int
    let accent: Color
    let selected: Bool
    let done: Bool
    @Environment(\.self) private var environment

    var body: some View {
        // The number and tick read on the list's colour (white on Teal or Amber is 1.4:1); the ring stays white.
        let ink = accent.textOnFill(in: environment)
        ZStack {
            Circle().fill(accent)
            Circle().strokeBorder(.white, lineWidth: selected ? 3 : 2)
            if done {
                Image(systemName: "checkmark").font(.system(size: 13, weight: .bold)).foregroundStyle(ink)
            } else {
                Text("\(number)").font(.system(size: 13, weight: .bold)).monospacedDigit().foregroundStyle(ink)
            }
        }
        .frame(width: selected ? 36 : 28, height: selected ? 36 : 28)
        .opacity(done ? 0.55 : 1)
    }
}
