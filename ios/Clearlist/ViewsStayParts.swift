//
//  ViewsStayParts.swift
//  Clearlist
//
//  Parts of the where-to-stay sheet (ViewsStaySheet.swift): a typed time and the map. The map shows where things are and
//  draws no line between them: an estimate must not look like a route. Words are OWNER REVIEW.
//

import MapKit
import SwiftUI

/// An optional time of day typed as 24-hour "HH:MM". Only a whole time is kept; anything else counts as not given.
struct StayClockField: View {
    let title: String
    let label: String
    let value: String?
    let set: (String?) -> Void
    @State private var text = ""

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            // Once a time is in, the placeholder that said which one it is has gone.
            if !text.isEmpty { Text(label).appFont(size: 13).foregroundStyle(.secondary).accessibilityHidden(true) }
            TextField(title, text: $text)
                #if canImport(UIKit)
                .keyboardType(.numbersAndPunctuation)
                #endif
                .frame(minHeight: 44)
                .accessibilityLabel(label)
            if !text.isEmpty, StayText.clock(text) == nil {
                Text("Write it as a 24-hour time, like 15:00.").appFont(size: 13).foregroundStyle(Color.warningText)
            }
        }
        .onAppear { text = value ?? "" }
        .onChange(of: text) {
            let read = StayText.clock(text)
            if read != value { set(read) }
        }
    }
}

struct StayMapPoint: Identifiable, Equatable {
    var id: String
    var name: String
    var lat: Double
    var lng: Double
    /// A place to stay, not a plan.
    var isStay: Bool

    var coordinate: CLLocationCoordinate2D { CLLocationCoordinate2D(latitude: lat, longitude: lng) }
}

/// Places to stay as beds, plans as numbers, so neither is told apart by colour. The names are in the lists above.
struct StayMapView: View {
    let points: [StayMapPoint]
    let accent: Color
    @Environment(\.self) private var environment
    @State private var position: MapCameraPosition = .automatic

    var body: some View {
        surface
            .frame(height: 260)
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("stay-map")
            // A new or removed place brings everything back into view.
            .onChange(of: points.map(\.id)) { position = .automatic }
    }

    @ViewBuilder
    private var surface: some View {
        #if DEBUG
        if UITestMapStub.isOn {
            ScrollView(.horizontal) {
                HStack(spacing: 16) { ForEach(points) { badge($0) } }.padding(16)
            }
            .frame(maxWidth: .infinity)
        } else {
            map
        }
        #else
        map
        #endif
    }

    private var map: some View {
        Map(position: $position) {
            ForEach(points) { point in
                Annotation(point.name, coordinate: point.coordinate, anchor: .center) { badge(point) }
            }
        }
        .mapStyle(.standard(pointsOfInterest: .excludingAll))
        .mapControls {
            MapCompass()
            MapScaleView()
        }
    }

    private func badge(_ point: StayMapPoint) -> some View {
        let number = (points.filter { !$0.isStay }.firstIndex { $0.id == point.id } ?? 0) + 1
        return Group {
            if point.isStay {
                Image(systemName: "bed.double.fill")
                    .font(.system(size: 14, weight: .bold))
                    .foregroundStyle(accent.textOnFill(in: environment))
                    .frame(width: 32, height: 32)
                    .background(accent, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
                    .overlay(RoundedRectangle(cornerRadius: 8, style: .continuous).strokeBorder(.white, lineWidth: 2))
            } else {
                DayMapBadge(number: number, accent: accent, selected: false, done: false)
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(point.isStay ? "Place to stay: \(point.name)" : "Plan \(number): \(point.name)")
    }
}
