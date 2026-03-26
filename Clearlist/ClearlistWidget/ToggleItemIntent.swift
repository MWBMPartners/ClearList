//
//  ToggleItemIntent.swift
//  ClearlistWidget
//
//  AppIntent powering the interactive checkbox in the large widget.
//  Runs inside the widget extension process — uses App Group queue to communicate
//  the change back to the main app's SwiftData store.
//

import AppIntents

struct ToggleItemIntent: AppIntent {

    static var title: LocalizedStringResource = "Toggle Item"
    /// Not discoverable via Siri — only used programmatically by the widget.
    static var isDiscoverable: Bool = false

    @Parameter(title: "List ID")  var listID:    String
    @Parameter(title: "Item ID")  var itemID:    String
    @Parameter(title: "Checked")  var isChecked: Bool

    // Convenience init used in widget Button(intent:) call sites.
    init(listID: String, itemID: String, isChecked: Bool) {
        self.listID    = listID
        self.itemID    = itemID
        self.isChecked = isChecked
    }

    // Required no-arg init for AppIntent protocol.
    init() {}

    func perform() async throws -> some IntentResult {
        let newState = !isChecked

        // 1. Optimistically update the widget snapshot so the UI reflects immediately
        //    before the main app opens and persists the change to SwiftData.
        var snapshots = AppGroupService.readWidgetData()
        if let li = snapshots.firstIndex(where: { $0.id == listID }),
           let ii = snapshots[li].items.firstIndex(where: { $0.id == itemID }) {
            snapshots[li].items[ii].isChecked = newState
            AppGroupService.writeWidgetData(snapshots)
        }

        // 2. Queue the toggle — processed by ContentView.processToggleQueue() on foreground.
        AppGroupService.enqueueToggle(
            ToggleQueueItem(listID: listID, itemID: itemID, targetChecked: newState, requestedAt: Date())
        )

        return .result()
    }
}
