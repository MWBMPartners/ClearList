//
//  AppIntentsGetFullAnalyticsExportIntent.swift
//  Clearlist
//
//  Siri Shortcut: "Export my data from Clearlist"
//  Returns a full JSON export of all Clearlist data for AI analysis.
//

import AppIntents
import Foundation

struct GetFullAnalyticsExportIntent: AppIntent {

    static let title: LocalizedStringResource = "Export Analytics Data"
    static let description = IntentDescription(
        "Get a full JSON export of your Clearlist data for AI analysis.",
        categoryName: "Analytics"
    )

    @MainActor
    func perform() async throws -> some IntentResult & ReturnsValue<String> & ProvidesDialog {
        try AISettings.require(AISettings.canReadSpending && AISettings.canReadLists, for: "Full data export")

        guard let data = AppGroupService.readAIExport(),
              !data.isEmpty,
              let jsonString = String(data: data, encoding: .utf8)
        else {
            return .result(value: "", dialog: "No export data available. Open Clearlist to sync your data.")
        }

        return .result(value: jsonString, dialog: "Export ready — \(data.count) bytes of structured data.")
    }
}
