//
//  ViewsCurrencyPickerView.swift
//  Clearlist
//
//  Settings → Currency. Common currencies first, then every ISO currency by
//  localized name, with search. Selecting saves immediately and pops back.
//

import SwiftUI

// MARK: - Catalog

/// The picker's currencies as plain data, so ordering and search stay testable.
enum CurrencyCatalog {
    struct Entry: Identifiable, Equatable {
        let code: String
        let name: String
        var id: String { code }
    }

    static let commonCodes = ["GBP", "EUR", "USD", "CAD", "AUD", "NZD", "JPY", "CHF", "SEK", "NOK", "DKK", "INR", "ZAR"]

    /// Built once: localizing ~300 names on every Settings render would be wasted work.
    static let current = entries(locale: .current)

    /// Common currencies in `commonCodes` order, then every other ISO currency by localized name.
    static func entries(locale: Locale) -> (common: [Entry], others: [Entry]) {
        func entry(_ code: String) -> Entry {
            Entry(code: code, name: locale.localizedString(forCurrencyCode: code) ?? code)
        }
        let others = Set(Locale.commonISOCurrencyCodes).subtracting(commonCodes)
            .map(entry)
            .sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
        return (commonCodes.map(entry), others)
    }

    /// Entries whose name or code contains `query`; all of them when the query is blank.
    static func matching(_ query: String, in entries: [Entry]) -> [Entry] {
        let query = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !query.isEmpty else { return entries }
        return entries.filter { $0.name.localizedStandardContains(query) || $0.code.localizedStandardContains(query) }
    }

    /// The Settings row value, e.g. "£ GBP"; just the code when it is its own symbol ("CHF").
    static func summary(for code: String, locale: Locale = .current) -> String {
        let symbol = CurrencyFormat.symbol(for: code, locale: locale)
        return symbol == code ? code : "\(symbol) \(code)"
    }
}

// MARK: - Picker

struct CurrencyPickerView: View {
    @Binding var selection: String
    @Environment(\.dismiss) private var dismiss
    @State private var query = ""

    private let catalog = CurrencyCatalog.current

    var body: some View {
        let searching = !query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        let results = searching ? CurrencyCatalog.matching(query, in: catalog.common + catalog.others) : []
        List {
            Group {
                if searching {
                    rows(results)
                } else {
                    Section {
                        rows(catalog.common)
                    } footer: {
                        Text("Changes how amounts are shown. Amounts aren't converted.")
                    }
                    Section("All Currencies") {
                        rows(catalog.others)
                    }
                }
            }
            .styledRow()
        }
        .styledList()
        .overlay {
            if searching && results.isEmpty { ContentUnavailableView.search(text: query) }
        }
        .searchable(text: $query, prompt: "Search currencies")
        .navigationTitle("Currency")
        #if canImport(UIKit)
        .navigationBarTitleDisplayMode(.inline)
        #endif
    }

    private func rows(_ entries: [CurrencyCatalog.Entry]) -> some View {
        ForEach(entries) { currency in
            let isSelected = currency.code == selection
            Button {
                selection = currency.code
                dismiss()
            } label: {
                HStack {
                    Text(currency.name)
                        .foregroundStyle(Color.primary)
                    Spacer()
                    Text(currency.code)
                        .foregroundStyle(.secondary)
                    Image(systemName: "checkmark")
                        .fontWeight(.semibold)
                        .foregroundStyle(AppTheme.brand)
                        .opacity(isSelected ? 1 : 0)
                }
            }
            .accessibilityLabel("\(currency.name), \(currency.code)")
            .accessibilityAddTraits(isSelected ? .isSelected : [])
        }
    }
}

#Preview {
    NavigationStack {
        CurrencyPickerView(selection: .constant("GBP"))
    }
}
