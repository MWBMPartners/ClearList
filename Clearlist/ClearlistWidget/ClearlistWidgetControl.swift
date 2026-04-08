//
//  ClearlistWidgetControl.swift
//  ClearlistWidget
//
//  Created by Xavi Manasse on 25/02/2026.
//

import AppIntents
import SwiftUI
import WidgetKit

struct ClearlistWidgetControl: ControlWidget {
    var body: some ControlWidgetConfiguration {
        StaticControlConfiguration(
            kind: "com.mwbm.Clearlist.ClearlistWidget",
            provider: Provider()
        ) { value in
            ControlWidgetToggle(
                "Shopping Mode",
                isOn: value,
                action: ToggleShoppingIntent()
            ) { isActive in
                Label(isActive ? "Shopping" : "Idle", systemImage: isActive ? "cart.fill" : "cart")
            }
        }
        .displayName("Shopping Mode")
        .description("Quickly toggle shopping mode for your grocery list.")
    }
}

extension ClearlistWidgetControl {
    struct Provider: ControlValueProvider {
        var previewValue: Bool {
            false
        }

        func currentValue() async throws -> Bool {
            // Check App Group for active shopping session
            let defaults = UserDefaults(suiteName: "group.com.mwbm.Clearlist")
            return defaults?.bool(forKey: "clearlist.isShoppingActive") ?? false
        }
    }
}

struct ToggleShoppingIntent: SetValueIntent {
    static let title: LocalizedStringResource = "Toggle Shopping Mode"

    @Parameter(title: "Shopping is active")
    var value: Bool

    func perform() async throws -> some IntentResult {
        let defaults = UserDefaults(suiteName: "group.com.mwbm.Clearlist")
        defaults?.set(value, forKey: "clearlist.isShoppingActive")
        return .result()
    }
}
