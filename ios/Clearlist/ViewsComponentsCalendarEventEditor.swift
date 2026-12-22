//
//  ViewsComponentsCalendarEventEditor.swift
//  Clearlist
//
//  The system's event editor, filled in from a `CalendarDraft` (V2 brief §5: preview, then one tap). It is the preview:
//  nothing is in the calendar until the person taps Add there. It runs outside the app (iOS 17+), so it needs no
//  calendar permission, and none is asked for here. Android: `core/platform` `CalendarInsert.kt`.
//
//  Undo: without read access the app can't find or remove the event after it is saved, so the screen must not offer
//  an Undo for it. It can say it was added, and that it can be deleted in Calendar. Present in a sheet; the caller
//  closes it in `onFinish`.
//

import SwiftUI
#if canImport(EventKitUI) && canImport(UIKit)
import EventKit
import EventKitUI

struct CalendarEventEditor: UIViewControllerRepresentable {
    enum Outcome { case saved, cancelled, deleted }

    let draft: CalendarDraft
    let onFinish: (Outcome) -> Void

    func makeUIViewController(context: Context) -> EKEventEditViewController {
        let store = EKEventStore()
        let event = EKEvent(eventStore: store)
        event.title = draft.title
        // Before the dates: an all-day event's dates are read as days.
        event.isAllDay = draft.allDay
        event.startDate = Date(timeIntervalSince1970: TimeInterval(draft.eventKitStart))
        event.endDate = Date(timeIntervalSince1970: TimeInterval(draft.eventKitEnd))
        event.timeZone = draft.allDay ? nil : TimeZone(identifier: draft.startZone)
        event.location = draft.location
        event.notes = draft.notes
        let controller = EKEventEditViewController()
        controller.eventStore = store
        controller.event = event
        controller.editViewDelegate = context.coordinator
        return controller
    }

    func updateUIViewController(_ uiViewController: EKEventEditViewController, context: Context) {}
    func makeCoordinator() -> Coordinator { Coordinator(onFinish: onFinish) }

    final class Coordinator: NSObject, EKEventEditViewDelegate {
        let onFinish: (Outcome) -> Void
        init(onFinish: @escaping (Outcome) -> Void) { self.onFinish = onFinish }

        func eventEditViewController(_ controller: EKEventEditViewController,
                                     didCompleteWith action: EKEventEditViewAction) {
            switch action {
            case .saved: onFinish(.saved)
            case .deleted: onFinish(.deleted)
            default: onFinish(.cancelled)
            }
        }
    }
}
#endif
