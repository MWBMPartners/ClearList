//
//  ViewsAccountDownloadRows.swift
//  Clearlist
//
//  Settings ▸ Account ▸ Download My Data (GDPR E-01; owner decision 12-18: the row sits in Account, beside Delete Account,
//  because it exports the whole account, the Smart Inbox included). One zip: the account export, the Smart Inbox export
//  and a README (`InboxDataModel.export`, ServicesInboxExport.swift), offered through the share sheet. Shown to every
//  signed-in person; "Delete Smart Inbox Data" stays in Settings ▸ Smart Inbox.
//
//  Identifiers: `account-download-my-data`, `account-download-my-data-note`.
//

import SwiftUI

struct AccountDownloadRows: View {
    @State private var data = InboxDataModel()

    var body: some View {
        Group {
            Button { Task { await data.export() } } label: {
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
}
