//
//  AppIntentsToggleItemIntent.swift
//  Clearlist
//
//  AppIntent powering the interactive checkboxes in the large widget and the
//  Live Activity / Dynamic Island, plus the follow-up every inbox-writing intent shares.
//  Compiled into the app AND the widget extension (project membership exception).
//  As a LiveActivityIntent it runs in the app process, where ContentView applies the
//  queued toggle at once and shopping mode refreshes the Live Activity.
//

import AppIntents
import Foundation
import WidgetKit

struct ToggleItemIntent: AppIntent {

    static let title: LocalizedStringResource = "Toggle Item"
    /// Not discoverable via Siri — only used programmatically by the widget and Live Activity.
    static let isDiscoverable = false

    @Parameter(title: "List ID")  var listID:    String
    @Parameter(title: "Item ID")  var itemID:    String
    @Parameter(title: "Account") var accountScope: String
    @Parameter(title: "Checked")  var isChecked: Bool

    // Convenience init used in widget Button(intent:) call sites.
    init(listID: String, itemID: String, isChecked: Bool, accountScope: String) {
        self.accountScope = accountScope
        self.listID    = listID
        self.itemID    = itemID
        self.isChecked = isChecked
    }

    // Required no-arg init for AppIntent protocol.
    init() {}

    @MainActor
    func perform() async throws -> some IntentResult {
        // A tap on a list that can't be changed — view-only, unknown, or fired
        // before the app has ever activated an account scope — can't be queued.
        // Don't throw: AppIntents surfaces nothing for a thrown error on a widget
        // or Live Activity tap, so it reads as a dead tap that flicks back. Return
        // quietly instead; the snapshot is untouched, so the control redraws to its
        // true (unchanged) state — a clean no-op rather than an error-and-revert.
        guard AppGroupService.readWidgetData().contains(where: { $0.id == listID && $0.accountScope == accountScope && $0.allowsChanges }) else { return .result() }
        try CompanionInbox.enqueueToggle(listID: listID, itemID: itemID, checked: !isChecked, accountScope: accountScope)
        // Only the app target conforms (ServicesShoppingActivityService.swift); in the
        // widget extension this cast fails and the tap needs nothing more.
        if let reflecting = self as Any as? any LiveActivityTapReflecting {
            await reflecting.reflectOnLiveActivity(listID: listID, itemID: itemID, checked: !isChecked)
        }
        return .result()
    }
}

#if os(iOS)
extension ToggleItemIntent: LiveActivityIntent {}
#endif

/// A Live Activity tap runs this intent in the app process, which may have just been
/// relaunched in the background with no shopping screen to refresh the island. The app
/// target implements this so the tapped activity still shows the change.
protocol LiveActivityTapReflecting {
    @MainActor func reflectOnLiveActivity(listID: String, itemID: String, checked: Bool) async
}

// MARK: - Companion Inbox Follow-up

/// What every intent does after it has durably written to the App Group inbox.
enum CompanionInbox {
    static let widgetKind = "ClearlistWidget"

    /// Lets a running app apply the inbox now (ContentView observes the notification;
    /// posting it in an extension is harmless) and redraws the list widget when the
    /// intent optimistically edited its snapshot.
    static func didEnqueue(snapshotChanged: Bool = false) {
        NotificationCenter.default.post(name: .companionInboxChanged, object: nil)
        if snapshotChanged { WidgetCenter.shared.reloadTimelines(ofKind: widgetKind) }
    }

    /// Queues a check/uncheck for the app, then mirrors it in the widget snapshot so
    /// widgets, Siri and the Watch reflect it before the app applies the queue.
    /// Persists first: a failed enqueue never shows a change that won't happen.
    static func enqueueToggle(listID: String, itemID: String, checked: Bool, accountScope: String) throws {
        try AppGroupService.enqueueToggle(
            ToggleQueueItem(listID: listID, itemID: itemID, targetChecked: checked, requestedAt: .now),
            accountScope: accountScope
        )
        didEnqueue(snapshotChanged: mirrorToggle(listID: listID, itemID: itemID, checked: checked, accountScope: accountScope))
    }

    /// Shows an already-queued toggle in the App Group snapshot, so widgets, Siri and a
    /// Watch resync reflect it before the app applies the queue — even when the app was
    /// only launched in the background to receive it. Returns whether the snapshot changed
    /// (callers then reload the widget, e.g. through `didEnqueue(snapshotChanged:)`).
    @discardableResult
    static func mirrorToggle(listID: String, itemID: String, checked: Bool, accountScope: String) -> Bool {
        guard let updated = WidgetListSnapshot.mirroring(checked: checked, itemID: itemID, listID: listID,
                                                         in: AppGroupService.readWidgetData())
        else { return false }
        return AppGroupService.writeWidgetData(updated, accountScope: accountScope)
    }
}
