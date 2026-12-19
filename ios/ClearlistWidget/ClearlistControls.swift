//
//  ClearlistControls.swift
//  ClearlistWidget
//
//  The three Controls (iOS 18: Control Center, the Lock Screen and the Action Button; docs/widgets/DESIGN.md W22, §5.7):
//  Add to List, Start Shopping and Scan Receipt. Controls can't take text, so each button runs an `openAppWhenRun` intent
//  (AppIntentsControlIntents.swift) that leaves the route for the app. The label never carries a list name: a Control can
//  show on the Lock Screen, and the picked list is the person's own choice.
//

import WidgetKit
import SwiftUI
import AppIntents

// MARK: - Which list

/// A list a person can add to (Add to List offers only these, W22).
struct AddableListEntity: AppEntity {
    let id: String
    let name: String
    let emoji: String

    static let typeDisplayRepresentation: TypeDisplayRepresentation = "List"
    static let defaultQuery = AddableListQuery()
    var displayRepresentation: DisplayRepresentation { DisplayRepresentation(title: "\(emoji) \(name)") }
}

struct AddableListQuery: EntityQuery {
    private func lists() -> [AddableListEntity] {
        AppGroupService.readWidgetData().filter { $0.canAdd == true && $0.allowsChanges }
            .map { AddableListEntity(id: $0.id, name: $0.name, emoji: $0.emoji) }
    }

    func entities(for identifiers: [String]) async throws -> [AddableListEntity] { lists().filter { identifiers.contains($0.id) } }
    func suggestedEntities() async throws -> [AddableListEntity] { lists() }

    /// The primary writable list (the one Siri's "add to my list" uses).
    func defaultResult() async -> AddableListEntity? {
        let all = AppGroupService.readWidgetData().filter { $0.canAdd == true && $0.allowsChanges }
        return WidgetListSnapshot.primary(in: all, groceryID: AppGroupService.readGroceryListID())
            .map { AddableListEntity(id: $0.id, name: $0.name, emoji: $0.emoji) }
    }
}

/// A grocery list (Start Shopping offers only these).
struct GroceryListEntity: AppEntity {
    let id: String
    let name: String
    let emoji: String

    static let typeDisplayRepresentation: TypeDisplayRepresentation = "Grocery List"
    static let defaultQuery = GroceryListQuery()
    var displayRepresentation: DisplayRepresentation { DisplayRepresentation(title: "\(emoji) \(name)") }
}

struct GroceryListQuery: EntityQuery {
    private func lists() -> [GroceryListEntity] {
        AppGroupService.readWidgetData().filter { $0.listType == "grocery" }
            .map { GroceryListEntity(id: $0.id, name: $0.name, emoji: $0.emoji) }
    }

    func entities(for identifiers: [String]) async throws -> [GroceryListEntity] { lists().filter { identifiers.contains($0.id) } }
    func suggestedEntities() async throws -> [GroceryListEntity] { lists() }

    /// The primary grocery list.
    func defaultResult() async -> GroceryListEntity? {
        let groceries = AppGroupService.readWidgetData().filter { $0.listType == "grocery" }
        return WidgetListSnapshot.primary(in: groceries, groceryID: AppGroupService.readGroceryListID())
            .map { GroceryListEntity(id: $0.id, name: $0.name, emoji: $0.emoji) }
    }
}

// MARK: - Configuration

struct AddToListControlConfiguration: ControlConfigurationIntent {
    static let title: LocalizedStringResource = "Add to List"
    @Parameter(title: "List") var list: AddableListEntity?
}

struct StartShoppingControlConfiguration: ControlConfigurationIntent {
    static let title: LocalizedStringResource = "Start Shopping"
    @Parameter(title: "List") var list: GroceryListEntity?
}

/// The list a control opens: nil when there is none (the control still opens the app).
struct ControlListValue {
    let listID: String?
}

struct AddToListValueProvider: AppIntentControlValueProvider {
    func previewValue(configuration: AddToListControlConfiguration) -> ControlListValue { ControlListValue(listID: nil) }
    func currentValue(configuration: AddToListControlConfiguration) async throws -> ControlListValue {
        ControlListValue(listID: configuration.list?.id)
    }
}

struct StartShoppingValueProvider: AppIntentControlValueProvider {
    func previewValue(configuration: StartShoppingControlConfiguration) -> ControlListValue { ControlListValue(listID: nil) }
    func currentValue(configuration: StartShoppingControlConfiguration) async throws -> ControlListValue {
        ControlListValue(listID: configuration.list?.id)
    }
}

// MARK: - The controls

/// OWNER REVIEW: the Controls' names and symbols (docs/widgets/DESIGN.md §4.8, §5.7).
enum ClearlistControlKinds {
    static let addToList = "com.mwbm.Clearlist.control.addToList"
    static let startShopping = "com.mwbm.Clearlist.control.startShopping"
    static let scanReceipt = "com.mwbm.Clearlist.control.scanReceipt"
}

struct AddToListControl: ControlWidget {
    var body: some ControlWidgetConfiguration {
        AppIntentControlConfiguration(kind: ClearlistControlKinds.addToList,
                                      provider: AddToListValueProvider()) { value in
            ControlWidgetButton(action: OpenAddItemIntent(listID: value.listID ?? "")) {
                Label("Add to List", systemImage: "plus.circle")
            }
        }
        .displayName("Add to List")
        .description("Open a list ready to add an item.")
    }
}

struct StartShoppingControl: ControlWidget {
    var body: some ControlWidgetConfiguration {
        AppIntentControlConfiguration(kind: ClearlistControlKinds.startShopping,
                                      provider: StartShoppingValueProvider()) { value in
            ControlWidgetButton(action: OpenShoppingIntent(listID: value.listID ?? "")) {
                Label("Start Shopping", systemImage: "cart")
            }
        }
        .displayName("Start Shopping")
        .description("Open your grocery list in Shopping Mode.")
    }
}

struct ScanReceiptControl: ControlWidget {
    var body: some ControlWidgetConfiguration {
        StaticControlConfiguration(kind: ClearlistControlKinds.scanReceipt) {
            ControlWidgetButton(action: OpenReceiptScannerIntent()) {
                Label("Scan Receipt", systemImage: "doc.text.viewfinder")
            }
        }
        .displayName("Scan Receipt")
        .description("Open the receipt scanner.")
    }
}
