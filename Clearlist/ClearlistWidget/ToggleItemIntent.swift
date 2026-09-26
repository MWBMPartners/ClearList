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

    func perform() async throws -> some IntentResult {
        let newState = !isChecked
        guard AppGroupService.readWidgetData().contains(where: { $0.id == listID && $0.accountScope == accountScope && $0.allowsChanges }) else { throw AppGroupInboxError.readOnly }

        try AppGroupService.enqueueToggle(
            ToggleQueueItem(listID: listID, itemID: itemID, targetChecked: newState, requestedAt: Date()),
            accountScope: accountScope
        )
        var snapshots = AppGroupService.readWidgetData()
        if let li = snapshots.firstIndex(where: { $0.id == listID && $0.accountScope == accountScope }),
           let ii = snapshots[li].items.firstIndex(where: { $0.id == itemID }) {
            snapshots[li].items[ii].isChecked = newState
            AppGroupService.writeWidgetData(snapshots, accountScope: accountScope)
        }

        return .result()
    }
}
