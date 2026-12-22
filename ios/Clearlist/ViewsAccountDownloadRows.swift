//
//  ViewsAccountDownloadRows.swift
//  Clearlist
//
//  Settings ▸ Account ▸ Download My Data (GDPR E-01; owner decision 12-18: the row sits in Account, beside Delete Account,
//  because it exports the whole account, the Smart Inbox included). One zip: the account export, the Smart Inbox export,
//  in V2 the on-device file (`ServicesDeviceExport.swift`), and a README (`InboxDataModel.export`, ServicesInboxExport.swift), offered through the share sheet. Shown to every
//  signed-in person; "Delete Smart Inbox Data" stays in Settings ▸ Smart Inbox.
//
//  Identifiers: `account-download-my-data`, `account-download-my-data-note`.
//

import SwiftData
import SwiftUI

struct AccountDownloadRows: View {
    @State private var data = InboxDataModel()
    @Environment(\.modelContext) private var modelContext

    var body: some View {
        Group {
            Button { download() } label: {
                // OWNER REVIEW: row title (was "Export Smart Inbox Data").
                Label("Download My Data", systemImage: "square.and.arrow.up")
            }
            .disabled(data.isBusy)
            .accessibilityIdentifier("account-download-my-data")
            if let message = data.message {
                Text(message)
                    .appFont(size: 13)
                    .foregroundStyle(data.isFailure ? Color.warningText : Color.secondary)
                    .accessibilityIdentifier("account-download-my-data-note")
            }
        }
        .sheet(isPresented: Binding(get: { data.shareFiles != nil }, set: { if !$0 { data.exportFinished() } })) {
            if let files = data.shareFiles { ShareSheetView(items: files.urls) }
        }
    }

    private func download() {
        let context = modelContext
        if V2Flags.shell() {
            data.deviceData = { () throws -> Data in try DeviceExport.json(in: context) }
        } else {
            data.deviceData = nil
        }
        Task { await data.export() }
    }
}
