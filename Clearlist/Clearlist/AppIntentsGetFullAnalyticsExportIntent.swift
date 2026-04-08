//
//  AppIntentsGetFullAnalyticsExportIntent.swift
//  Clearlist
//
//  Siri Shortcut: "Export my data from Clearlist"
//  Returns a full JSON export of all Clearlist data for AI analysis.
//

import AppIntents
import Combine
import Foundation

struct GetFullAnalyticsExportIntent: AppIntent {

    static let title: LocalizedStringResource = "Export Analytics Data"
    static let description = IntentDescription(
        "Get a full JSON export of your Clearlist data for AI analysis.",
        categoryName: "Analytics"
    )

    @MainActor
    func perform() async throws -> some IntentResult & ReturnsValue<String> & ProvidesDialog {
        guard AISettings.canReadSpending && AISettings.canReadLists else {
            throw AISettings.permissionDeniedError(for: "Full data export")
        }

        let api = ClearlistLocalAPI()
        guard let data = api.fullExport(),
              !data.isEmpty,
              let jsonString = String(data: data, encoding: .utf8)
        else {
            return .result(value: "", dialog: "No export data available. Open Clearlist to sync your data.")
        }

        return .result(value: jsonString, dialog: "Export ready — \(data.count) bytes of structured data.")
    }
}
