//
//  ViewsTripZoneNote.swift
//  Clearlist
//
//  The trip-wide zone note (holiday plan M9b, docs/plans/designs/M9b-bookings-ics-offline.md §3.4): one footnote line
//  under the stop agenda's day strip and above the Day screen's "Now and next", saying which zone a far-away stop's
//  times are in ("Tokyo time (GMT+9) · 8 h ahead of you"), or, for a trip with no place and timed plans, that the
//  times follow this phone's zone, with an "Add a Place" button for editors. Words: `TripZoneText`.
//
//    trip-zone-note        the note (one element; its label is the spoken form)
//    trip-zone-none        the zone-less note
//    trip-zone-add-place   its "Add a Place" button
//

import SwiftUI

struct TripZoneNoteView: View {
    let banner: TripZoneBanner
    let onAddPlace: () -> Void

    var body: some View {
        switch banner {
        case .note(let text, let spoken):
            Text(verbatim: text)
                .font(.app(.footnote))
                .foregroundStyle(.secondary)
                .frame(maxWidth: .infinity, alignment: .leading)
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(spoken)
                .accessibilityIdentifier("trip-zone-note")
        case .zoneless(let canAddPlace):
            VStack(alignment: .leading, spacing: 2) {
                Text(verbatim: TripZoneText.zonelessText)
                    .font(.app(.footnote))
                    .foregroundStyle(.secondary)
                    .accessibilityIdentifier("trip-zone-none")
                if canAddPlace {
                    Button(action: onAddPlace) {
                        Text(verbatim: TripZoneText.addPlaceText)
                            .font(.app(.footnote, weight: .medium))
                            .frame(minHeight: 44, alignment: .leading)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.borderless)
                    .accessibilityIdentifier("trip-zone-add-place")
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}
