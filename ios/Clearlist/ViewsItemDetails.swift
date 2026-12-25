//
//  ViewsItemDetails.swift
//  Clearlist
//
//  An item's details, of any kind, on its page (ClearList V2 A12): only what the item holds, what matters next first, and
//  Add Detail. One view for every item; `ItemDetailsLayout` decides the order and widths. Words are OWNER REVIEW.
//
//  Identifiers: `detail-<part>`, `detail-add`, `detail-show-all`, `detail-undo`, `detail-name`, `detail-value`, `detail-kind`,
//  `detail-save`, `detail-remove`, `detail-suggest-<name>`.
//

import SwiftUI
import SwiftData

/// The details' rows and Add Detail, inside the card they stand in.
struct ItemDetailsBlock: View {
    let item: ListItem
    let model: ItemDetailsModel
    let accent: Color
    let readOnly: Bool
    let openLink: (URL) -> Void

    @Environment(\.dynamicTypeSize) private var typeSize
    @Environment(\.openURL) private var openURL
    @State private var showsAll = false

    var body: some View {
        let reading = item.detailReading
        let facts = item.details
        let sections = ItemDetailsLayout.layout(facts, item.detailBuiltIns, today: ItemDetailText.today(),
                                                largeText: typeSize.isAccessibilitySize)
        let rows = sections.flatMap(\.rows).filter { $0.part != "source" }
        let folded = rows.filter(\.isFolded).count
        VStack(alignment: .leading, spacing: 10) {
            if let caption = [facts.type, facts.summary].compactMap({ $0 }).joined(separator: " · ").nilIfEmpty {
                Text(caption)
                    .appFont(size: 14)
                    .foregroundStyle(Theme.current.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
            if reading == .newer {
                Text("Details from a newer version of ClearList. Update to see them.")
                    .appFont(size: 14)
                    .foregroundStyle(Theme.current.textSecondary)
            }
            ForEach(pairs(rows.filter { showsAll || !$0.isFolded }), id: \.first!.part) { pair in
                HStack(alignment: .top, spacing: 12) {
                    ForEach(pair, id: \.part) { row in
                        DetailRow(item: item, facts: facts, row: row, readOnly: readOnly, accent: accent,
                                  model: model, open: open)
                            .frame(maxWidth: .infinity, alignment: .leading)
                    }
                }
                Divider()
            }
            if folded > 0 {
                Button { showsAll.toggle() } label: {
                    Text(showsAll ? String(localized: "Show less") : String(localized: "Show all (\(rows.count))"))
                        .appFont(size: 15, weight: .medium)
                        .frame(maxWidth: .infinity, minHeight: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .foregroundStyle(accent)
                .accessibilityIdentifier("detail-show-all")
            }
            if !readOnly && reading != .newer {
                Button { model.editing = "" } label: {
                    Label("Add Detail", systemImage: "plus")
                        .appFont(size: 15, weight: .medium)
                        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .foregroundStyle(accent)
                .accessibilityIdentifier("detail-add")
            }
        }
    }

    /// Halves stand two by two, as the layout paired them.
    private func pairs(_ rows: [ItemDetailsLayout.Row]) -> [[ItemDetailsLayout.Row]] {
        var out: [[ItemDetailsLayout.Row]] = []
        for row in rows {
            if row.isHalf, let last = out.last, last.count == 1, last[0].isHalf {
                out[out.count - 1].append(row)
            } else {
                out.append([row])
            }
        }
        return out
    }

    private func open(_ url: URL, isPlace: Bool) {
        if isPlace { openURL(url) } else { openLink(url) }
    }
}

private extension String {
    var nilIfEmpty: String? { isEmpty ? nil : self }
}

/// One part: its name, its value in the way that fits it, and how it is known when that isn't sure.
private struct DetailRow: View {
    let item: ListItem
    let facts: ItemFacts
    let row: ItemDetailsLayout.Row
    let readOnly: Bool
    let accent: Color
    let model: ItemDetailsModel
    let open: (URL, Bool) -> Void

    private struct Content {
        var label: String
        var value: String
        var notes: [String] = []
        var icon: String?
        var link: URL?
        var isPlace = false
        var basis: ItemFacts.Basis?
        var editable = true
        /// The two readings of an ambiguous date, to choose from.
        var readings: [ItemFacts.When] = []
        /// What a price of unsettled currency can be.
        var currencies: [ItemFacts.Value] = []
    }

    private var content: Content? {
        let part = row.part
        if part == "status", let status = facts.status {
            return Content(label: String(localized: "Status"), value: ItemDetailText.status(status.value), basis: status.basis)
        }
        if let field = facts.fields.first(where: { "fields:\($0.id)" == part }) {
            var out = Content(label: field.label, value: ItemDetailText.value(field), basis: field.basis,
                              editable: field.value != nil)
            switch field.value {
            case .flag(let flag): out.icon = flag ? "checkmark.circle.fill" : "xmark.circle"
            case .link(let url): out.link = LinkURL.openURL(url)
            case .place(let text): (out.link, out.isPlace) = (ItemDetailText.mapsURL(text), true)
            case .date(let when):
                out.notes = row.days.map { [ItemDetailText.distance($0, expires: false)] } ?? []
                if let other = ItemFacts.other(field) { out.readings = [when, other] }
                if ItemFacts.isDoubtful(field) { (out.basis, out.notes) = (nil, out.notes + [ItemDetailText.checkWeekday]) }
            case .text: out.currencies = ItemDetailText.currencyOffers(field, own: CurrencyFormat.currencyCode)
            default: break
            }
            return out
        }
        if let date = facts.dates.first(where: { "dates:\($0.id)" == part }) {
            var out = Content(label: ItemDetailText.role(date.role), value: ItemDetailText.date(date.when), basis: date.basis)
            out.notes = [row.days.map { ItemDetailText.distance($0, expires: date.role == .expires) },
                         ItemDetailText.meaning(date.role)].compactMap { $0 }
            if let other = ItemFacts.other(date) { out.readings = [date.when, other] }
            if ItemFacts.isDoubtful(date) { (out.basis, out.notes) = (nil, out.notes + [ItemDetailText.checkWeekday]) }
            return out
        }
        if let place = facts.places.first(where: { "places:\($0.id)" == part }) {
            var out = Content(label: place.role == .taken ? String(localized: "Photo taken at") : String(localized: "Place"),
                              value: ItemDetailText.place(place), basis: place.basis)
            if out.value.isEmpty, let lat = place.lat, let lon = place.lon { out.value = "\(lat), \(lon)" }
            if place.role == .taken {
                out.notes = [place.accuracy.map { String(localized: "Within about \($0) m") },
                             String(localized: "Where the photo was taken, not necessarily where this is")].compactMap { $0 }
            }
            (out.link, out.isPlace) = (ItemDetailText.mapsURL(ItemDetailText.place(place), lat: place.lat, lon: place.lon), true)
            return out
        }
        if let link = facts.links.first(where: { "links:\($0.id)" == part }) {
            var out = Content(label: link.from == .code ? String(localized: "Link from a code") : String(localized: "Link"),
                              value: ItemFacts.host(link.url) ?? link.url)
            out.link = LinkURL.openURL(link.url)
            return out
        }
        return nil
    }

    var body: some View {
        if let content {
            VStack(alignment: .leading, spacing: 6) {
                line(content)
                if !readOnly { suggestions(content) }
            }
        }
    }

    /// The readings and currencies offered: one tap takes one, and Undo takes it back. Nothing acts on either before that.
    @ViewBuilder
    private func suggestions(_ content: Content) -> some View {
        if !content.readings.isEmpty {
            offer(String(localized: "Which date is it?")) {   // OWNER REVIEW
                ForEach(Array(content.readings.enumerated()), id: \.offset) { index, when in
                    chip(ItemDetailText.date(when), id: "detail-reading-\(index)") {
                        model.change(item, String(localized: "Date chosen")) { item in   // OWNER REVIEW
                            item.details.choose(row.part, other: index == 1).map(item.setDetails) ?? false
                        }
                    }
                }
            }
        }
        if !content.currencies.isEmpty {
            offer(String(localized: "Which currency?")) {   // OWNER REVIEW
                ForEach(content.currencies.compactMap(Price.init), id: \.code) { price in
                    chip(price.code, label: ItemDetailText.value(price.value), id: "detail-currency-\(price.code)") {
                        model.change(item, String(localized: "Currency chosen")) { item in   // OWNER REVIEW
                            guard let field = item.details.fields.first(where: { "fields:\($0.id)" == row.part }) else { return false }
                            return item.setDetail(id: field.id, label: field.label, value: price.value)
                        }
                    }
                }
            }
        }
    }

    private struct Price {
        var code: String
        var value: ItemFacts.Value
        init?(_ value: ItemFacts.Value) {
            guard case .money(_, let code, _) = value else { return nil }
            (self.code, self.value) = (code, value)
        }
    }

    private func offer(_ question: String, @ViewBuilder chips: () -> some View) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Label(question, systemImage: "sparkles")
                .appFont(size: 12)
                .foregroundStyle(Theme.current.textSecondary)
            FlowLayout(spacing: 8) { chips() }
        }
    }

    private func chip(_ text: String, label: String? = nil, id: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(text)
                .appFont(size: 14, weight: .medium)
                .padding(.horizontal, 12)
                .frame(minWidth: 44, minHeight: 44)
                .contentShape(Rectangle())
        }
        .buttonStyle(.bordered)
        .tint(accent)
        .accessibilityLabel(Text(label ?? text))
        .accessibilityIdentifier(id)
    }

    private func line(_ content: Content) -> some View {
        HStack(alignment: .center, spacing: 6) {
            if readOnly || !content.editable {
                words(content)
            } else {
                Button { model.editing = row.part } label: {
                    words(content).contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityHint("Edit")
                .contextMenu { actions(content) }
                .accessibilityActions { actions(content) }
            }
            if let link = content.link {
                Button { open(link, content.isPlace) } label: {
                    Image(systemName: content.isPlace ? "map" : "arrow.up.right.square")
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .foregroundStyle(accent)
                .accessibilityLabel(content.isPlace ? Text("Open \(content.value) in Maps") : Text("Open \(content.value)"))
            }
        }
    }

    private func words(_ content: Content) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(content.label)
                .appFont(size: 13)
                .foregroundStyle(Theme.current.textSecondary)
            HStack(spacing: 5) {
                if let icon = content.icon { Image(systemName: icon).accessibilityHidden(true) }
                Text(content.value).appFont(size: 16, weight: .medium)
            }
            ForEach(content.notes + [ItemDetailText.known(content.basis)].compactMap { $0 }, id: \.self) { note in
                Text(note)
                    .appFont(size: 12)
                    .foregroundStyle(Theme.current.textSecondary)
            }
        }
        .fixedSize(horizontal: false, vertical: true)
        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("detail-\(row.part)")
    }

    @ViewBuilder
    private func actions(_ content: Content) -> some View {
        Button { model.editing = row.part } label: { Label("Edit", systemImage: "pencil") }
        if content.basis != nil && ItemDetailText.known(content.basis) != nil {
            Button {
                model.change(item, String(localized: "Marked as right")) { $0.setDetails($0.details.confirm(row.part)) }
            } label: { Label("This Is Right", systemImage: "checkmark") }
        }
        if let index = facts.fields.firstIndex(where: { "fields:\($0.id)" == row.part }) {
            if index > 0 {
                Button { move(index, by: -1) } label: { Label("Move Up", systemImage: "arrow.up") }
            }
            if index < facts.fields.count - 1 {
                Button { move(index, by: 1) } label: { Label("Move Down", systemImage: "arrow.down") }
            }
        }
        Button(role: .destructive) {
            model.change(item, String(localized: "Removed “\(content.label)”")) { $0.setDetails($0.details.remove(row.part)) }
        } label: { Label("Remove", systemImage: "trash") }
    }

    private func move(_ index: Int, by step: Int) {
        model.change(item, String(localized: "Detail moved")) { item in
            var facts = item.details
            guard facts.fields.indices.contains(index), facts.fields.indices.contains(index + step) else { return false }
            facts.fields.swapAt(index, index + step)
            return item.setDetails(facts)
        }
    }
}

// MARK: - Editing

/// The editor and the Undo for a page that shows `ItemDetailsBlock`.
struct ItemDetailsPresentations: ViewModifier {
    let item: ListItem
    let model: ItemDetailsModel
    /// Set in the inbox, whose cards are rows.
    @Environment(RowSheets.self) private var rowSheets: RowSheets?

    func body(content: Content) -> some View {
        content
            .sheet(isPresented: Binding(get: { rowSheets == nil && model.editing != nil }, set: { if !$0 { model.editing = nil } })) {
                if let part = model.editing {
                    DetailEditorSheet(item: item, model: model, part: part)
                }
            }
            .onChange(of: model.editing) { _, part in
                guard let rowSheets, let part else { return }
                rowSheets.show { DetailEditorSheet(item: item, model: model, part: part) }
                model.editing = nil
            }
            .overlay(alignment: .bottom) {
                if let undo = model.undo {
                    TripUndoToast(message: undo.message, actionID: "detail-undo") { model.performUndo(item) }
                        .padding(.horizontal, 16)
                        .padding(.bottom, 8)
                        .task(id: undo.id) {
                            TripUndoToast.announce(undo.message)
                            try? await Task.sleep(for: .seconds(8))
                            if !Task.isCancelled { model.undo = nil }
                        }
                }
            }
    }
}

struct DetailEditorSheet: View {
    let item: ListItem
    let model: ItemDetailsModel
    /// The part being edited; "" adds a detail.
    let part: String

    @Environment(\.dismiss) private var dismiss

    @State private var name = ""
    @State private var text = ""
    @State private var second = ""
    /// The kind the person picked; nil: guessed from what is typed.
    @State private var picked: String?
    @State private var date = Date.now
    @State private var hasTime = false
    @State private var dateChanged = false
    @State private var flag = true
    @State private var role = ItemFacts.DateRole.unknown
    @State private var status = ItemFacts.Status.todo
    @State private var currency = CurrencyFormat.currencyCode
    @State private var loaded = false

    private static let kinds = ["text", "number", "money", "flag", "date", "link", "place"]

    private enum Editing { case field, date, place, link, status }
    private var form: Editing {
        part.hasPrefix("dates:") ? .date : part.hasPrefix("places:") ? .place : part.hasPrefix("links:") ? .link
            : part == "status" ? .status : .field
    }

    private var guess: ItemFacts.Value? { ItemDetailsLayout.guessKind(text, ItemDetailText.writing()) }
    private var kind: String { picked ?? guess?.kind ?? "text" }

    var body: some View {
        NavigationStack {
            Form {
                Group {
                    switch form {
                    case .field: fieldRows
                    case .date:
                        Picker("Kind of Date", selection: $role) {
                            ForEach(ItemFacts.DateRole.allCases.filter { $0 != .past }, id: \.self) {
                                Text(ItemDetailText.role($0)).tag($0)
                            }
                        }
                        dateRows
                    case .place:
                        TextField("Name", text: $text).accessibilityIdentifier("detail-value")
                        TextField("Address", text: $second)
                    case .link:
                        TextField("Link", text: $text)
                        .urlKeyboard()
                            .autocorrectionDisabled()
                            .accessibilityIdentifier("detail-value")
                    case .status:
                        Picker("Status", selection: $status) {
                            ForEach(ItemFacts.Status.allCases, id: \.self) { Text(ItemDetailText.status($0)).tag($0) }
                        }
                    }
                    if let problem = model.problem {
                        Text(problem).foregroundStyle(.red)
                    }
                    if !part.isEmpty {
                        Button(role: .destructive) {
                            model.change(item, String(localized: "Detail removed")) { $0.setDetails($0.details.remove(part)) }
                            dismiss()
                        } label: { Label("Remove", systemImage: "trash") }
                        .accessibilityIdentifier("detail-remove")
                    }
                }
                .styledRow()
            }
            .styledList()
            .navigationTitle(part.isEmpty ? Text("Add Detail") : Text("Edit Detail"))
            .inlineTitle()
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { model.problem = nil; dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") { save() }
                        .disabled(!canSave)
                        .accessibilityIdentifier("detail-save")
                }
            }
            .onAppear(perform: load)
        }
        .presentationDetents([.medium, .large])
    }

    @ViewBuilder
    private var fieldRows: some View {
        Section {
            TextField("Name, like Size or Seat", text: $name).accessibilityIdentifier("detail-name")
            if part.isEmpty && name.isEmpty {
                ForEach(suggestions, id: \.label) { suggestion in
                    Button(suggestion.label) {
                        name = suggestion.label
                        picked = suggestion.kind.flatMap { Self.kinds.contains($0) ? $0 : nil }
                    }
                    .accessibilityIdentifier("detail-suggest-\(suggestion.label)")
                }
            }
        }
        Section {
            switch kind {
            case "flag":
                if picked == nil {
                    valueField
                } else {
                    Toggle("Yes", isOn: $flag)
                }
            case "date":
                if picked == nil { valueField } else { dateRows }
            case "money":
                valueField
                if picked != nil {
                    Picker("Currency", selection: $currency) {
                        ForEach(ItemDetailText.writing().currencies, id: \.code) { Text($0.code).tag($0.code) }
                    }
                }
            default: valueField
            }
            Picker("Kind", selection: Binding(get: { kind }, set: { choose($0) })) {
                ForEach(Self.kinds, id: \.self) { Text(ItemDetailText.kind($0)).tag($0) }
            }
            .accessibilityIdentifier("detail-kind")
        }
    }

    private var valueField: some View {
        TextField("Value", text: $text, axis: .vertical)
            .lineLimit(1...4)
            .accessibilityIdentifier("detail-value")
    }

    @ViewBuilder
    private var dateRows: some View {
        DatePicker("Date", selection: Binding(get: { date }, set: { date = $0; dateChanged = true }),
                   displayedComponents: hasTime ? [.date, .hourAndMinute] : .date)
        Toggle("Time", isOn: Binding(get: { hasTime }, set: { hasTime = $0; dateChanged = true }))
    }

    /// The kind the person picked, starting from what was guessed.
    private func choose(_ new: String) {
        if case .date(let when)? = guess, let due = ItemDetailText.due(when) { (date, hasTime) = (due, when.first?.minute != nil) }
        if case .flag(let on)? = guess { flag = on }
        if case .money(let minor, let code, _)? = guess {
            currency = code
            text = ItemDetailText.localNumber(String(Double(minor) / pow(10, Double(MinorUnits.exponent(code)))))
        }
        picked = new
    }

    private var suggestions: [ItemDetailsLayout.Label] {
        let others = (item.list?.items ?? []).filter { $0.id != item.id && $0.factsJSON != nil }
            .sorted { $0.sortOrder < $1.sortOrder }.map(\.details)
        return ItemDetailsLayout.suggestedLabels(for: item.details, in: others, missing: model.missing, item.detailBuiltIns)
    }

    private var canSave: Bool {
        switch form {
        case .field:
            !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                && (picked == "flag" || picked == "date" || !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
        case .link: !text.isEmpty
        case .place: !text.isEmpty || !second.isEmpty
        case .date, .status: true
        }
    }

    private var typedDate: ItemFacts.When {
        let old = item.details.fields.first { "fields:\($0.id)" == part }?.value
        if case .date(let when)? = old { return ItemDetailText.picked(date, time: hasTime, was: when) }
        return ItemDetailText.when(date, time: hasTime)
    }

    /// nil when what is typed isn't a value of the chosen kind.
    private var value: ItemFacts.Value? {
        let typed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let picked else { return guess }
        switch picked {
        case "flag": return .flag(flag)
        case "date": return .date(typedDate)
        case "money":
            if case .money(let minor, let code, let per)? = guess { return .money(minor: minor, currency: code, per: per) }
            guard let amount = CurrencyFormat.parseInput(typed),
                  let minor = Int64(exactly: (amount * pow(10, Double(MinorUnits.exponent(currency)))).rounded())
            else { return nil }
            return .money(minor: minor, currency: currency, per: nil)
        case "number":
            if case .number(let number, let unit)? = guess { return .number(number, unit: unit) }
            let plain = typed.replacingOccurrences(of: Locale.current.decimalSeparator ?? ".", with: ".")
            return ItemFacts.isDecimal(plain) ? .number(plain, unit: nil) : nil
        case "link":
            if case .link(let url)? = guess { return .link(url) }
            return .link(typed)
        case "place": return .place(typed)
        default: return .text(typed)
        }
    }

    private func load() {
        guard !loaded else { return }
        loaded = true
        model.problem = nil
        let facts = item.details
        if let field = facts.fields.first(where: { "fields:\($0.id)" == part }) {
            name = field.label
            switch field.value {
            case .flag(let on): (flag, picked) = (on, "flag")
            case .date(let when):
                if let due = ItemDetailText.pickerDate(when) { (date, hasTime) = (due, when.first?.minute != nil) }
                picked = "date"
            case .money(let minor, let code, _):
                (currency, picked) = (code, "money")
                text = ItemDetailText.localNumber(String(Double(minor) / pow(10, Double(MinorUnits.exponent(code)))))
            case .number(let number, let unit):
                picked = "number"
                text = ItemDetailText.localNumber(number) + (unit.map { " \($0)" } ?? "")
            case .link(let url): (text, picked) = (url, "link")
            case .place(let place): (text, picked) = (place, "place")
            case .text(let words), .choice(let words): (text, picked) = (words, "text")
            case nil: break
            }
        } else if let fact = facts.dates.first(where: { "dates:\($0.id)" == part }) {
            role = fact.role ?? .unknown
            if role == .past { role = .unknown }
            if let due = ItemDetailText.pickerDate(fact.when) { (date, hasTime) = (due, fact.when.first?.minute != nil) }
        } else if let place = facts.places.first(where: { "places:\($0.id)" == part }) {
            (text, second) = (place.name ?? "", place.address ?? "")
        } else if let link = facts.links.first(where: { "links:\($0.id)" == part }) {
            text = link.url
        } else if let held = facts.status {
            status = held.value
        }
    }

    private func save() {
        let message = part.isEmpty ? String(localized: "Detail added") : String(localized: "Detail changed")
        let kept = model.change(item, message) { item in
            let facts = item.details
            switch form {
            case .field: return saveField(item, facts)
            case .date:
                guard let id = facts.dates.first(where: { "dates:\($0.id)" == part }) else { return false }
                // A range, a zone or "every year" stays unless the date itself was changed.
                let when = dateChanged ? ItemDetailText.picked(date, time: hasTime, was: id.when) : id.when
                return facts.setDate(id: id.id, role: role, when: when).map(item.setDetails) ?? false
            case .place:
                guard var place = facts.places.first(where: { "places:\($0.id)" == part }) else { return false }
                let address = second.isEmpty ? nil : second
                // A new address is no longer at the old position.
                if address != place.address { (place.lat, place.lon, place.accuracy, place.at, place.maps) = (nil, nil, nil, nil, nil) }
                (place.name, place.address) = (text.isEmpty ? nil : text, address)
                return facts.setPlace(id: place.id, place).map(item.setDetails) ?? false
            case .link:
                if facts.links.contains(where: { "links:\($0.id)" == part && $0.url == text }) { return true }
                return facts.remove(part).addLink(text).map(item.setDetails) ?? false
            case .status: return item.setDetails(facts.setStatus(status))
            }
        }
        if kept { dismiss() }
    }

    private func saveField(_ item: ListItem, _ facts: ItemFacts) -> Bool {
        let id = facts.fields.first { "fields:\($0.id)" == part }?.id
        // Unchanged words keep the value exactly as it was (a choice, a price "per night", a date range).
        if let id, let old = facts.fields.first(where: { $0.id == id }), picked == "date" && !dateChanged, let value = old.value {
            return item.setDetail(id: id, label: name, value: value)
        }
        guard let value else { return false }
        return item.setDetail(id: id, label: name, value: value)
    }
}
