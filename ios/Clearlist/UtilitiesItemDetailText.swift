//
//  UtilitiesItemDetailText.swift
//  Clearlist
//
//  The words and formats for an item's details (ClearList V2 A12), and the places the app already has for some of them.
//  What goes where is `ItemDetailsLayout`'s; this is only this platform's side of it. Words are OWNER REVIEW.
//

import Foundation

enum ItemDetailText {

    // MARK: - Dates

    /// A written date as the person reads dates. Wall-clock numbers, so no time zone moves them.
    static func moment(_ m: ItemFacts.Moment, locale: Locale = .current) -> String {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = .gmt
        calendar.locale = locale
        var parts = DateComponents()
        // A leap year stands in for no year, so 29 February is kept.
        parts.year = m.year ?? 2000
        parts.month = m.month ?? 1
        parts.day = m.day ?? 1
        if let minute = m.minute { (parts.hour, parts.minute) = (minute / 60, minute % 60) }
        guard let date = calendar.date(from: parts) else { return "" }
        var style = Date.FormatStyle(date: .omitted, time: .omitted, locale: locale, calendar: calendar, timeZone: .gmt)
        switch m.exact {
        case .year: style = style.year()
        case .month: style = style.month(.wide).year()
        case .day: style = style.day().month(.abbreviated).year()
        case .minute: style = style.day().month(.abbreviated).year().hour().minute()
        case .dayNoYear:
            style = style.day().month(.abbreviated)
            if m.minute != nil { style = style.hour().minute() }
        }
        return date.formatted(style)
    }

    static func date(_ when: ItemFacts.ShownWhen) -> String {
        var out = moment(when.start)
        if let end = when.end { out += " – " + moment(end) }
        if let repeats = when.repeats { out += " · " + repeating(repeats) }
        return out
    }

    static func date(_ when: ItemFacts.When) -> String { ItemFacts.shown(when).map(date) ?? when.start }

    /// Both readings of an ambiguous date, or the one.
    static func date(_ when: ItemFacts.When, or other: ItemFacts.When?) -> String {
        guard let other else { return date(when) }
        return String(localized: "\(date(when)) or \(date(other))")   // OWNER REVIEW
    }

    static var checkWeekday: String { String(localized: "Check the date: its weekday doesn't match.") }   // OWNER REVIEW

    /// Where the date picker starts: the date's own day, or the next one when no year was printed.
    static func pickerDate(_ when: ItemFacts.When, now: Date = .now, calendar: Calendar = .current) -> Date? {
        if let due = due(when) { return due }
        guard let m = when.first, let month = m.month, let day = m.day else { return nil }
        let minute = m.minute ?? 18 * 60
        return calendar.nextDate(after: calendar.startOfDay(for: now).addingTimeInterval(-1),
                                 matching: DateComponents(month: month, day: day, hour: minute / 60, minute: minute % 60),
                                 matchingPolicy: .nextTime)
    }

    /// What the picker now holds, for a date that was `old`. A date with no year stays one while its day is unchanged.
    static func picked(_ date: Date, time: Bool, was old: ItemFacts.When, calendar: Calendar = .current) -> ItemFacts.When {
        let typed = when(date, time: time, calendar: calendar)
        guard old.first?.exact == .dayNoYear, old.start.suffix(5) == typed.start.dropFirst(5).prefix(5) else { return typed }
        var out = old
        out.time = time ? String(typed.start.suffix(5)) : nil
        out.endTime = time ? old.endTime : nil
        return out
    }

    static func repeating(_ repeats: ItemFacts.Repeats) -> String {
        switch (repeats.unit, repeats.every) {
        case ("day", 1): String(localized: "Every day")
        case ("week", 1): String(localized: "Every week")
        case ("month", 1): String(localized: "Every month")
        case ("year", 1): String(localized: "Every year")
        case ("day", let n): String(localized: "Every \(n) days")
        case ("week", let n): String(localized: "Every \(n) weeks")
        case ("month", let n): String(localized: "Every \(n) months")
        case (_, let n): String(localized: "Every \(n) years")
        }
    }

    /// How far off a date is, from `ItemDetailsLayout.Row.days`.
    static func distance(_ days: Int, expires: Bool) -> String {
        switch days {
        case 0: return String(localized: "Today")
        case 1: return String(localized: "Tomorrow")
        case -1: return expires ? String(localized: "Expired yesterday") : String(localized: "Yesterday")
        default:
            let count = abs(days)
            if days > 0 { return String(localized: "In \(count) days") }
            return expires ? String(localized: "Expired \(count) days ago") : String(localized: "\(count) days ago")
        }
    }

    static func role(_ role: ItemFacts.DateRole?) -> String {
        switch role ?? .unknown {
        case .starts: String(localized: "Starts")
        case .ends: String(localized: "Ends")
        case .bookBy: String(localized: "Book by")
        case .cancelBy: String(localized: "Cancel by")
        case .expires: String(localized: "Expires")
        case .delivery: String(localized: "Delivery")
        case .renews: String(localized: "Renews")
        case .serviceDue: String(localized: "Service due")
        case .issued: String(localized: "Issued")
        case .made: String(localized: "Made")
        case .past, .unknown: String(localized: "Date")
        }
    }

    /// What a date is for, in plain words. nil when its name says it all.
    static func meaning(_ role: ItemFacts.DateRole?) -> String? {
        switch role ?? .unknown {
        case .bookBy: String(localized: "The last chance to book")
        case .cancelBy: String(localized: "The last chance to cancel")
        case .expires: String(localized: "It can't be used after this")
        case .delivery: String(localized: "When it should arrive")
        case .renews: String(localized: "It renews on this date")
        case .serviceDue: String(localized: "A service is due")
        case .issued: String(localized: "When it was issued, not a deadline")
        case .made: String(localized: "When it was made, not a deadline")
        case .starts, .ends, .past, .unknown: nil
        }
    }

    static func status(_ status: ItemFacts.Status) -> String {
        switch status {
        case .saved: String(localized: "Saved")
        case .todo: String(localized: "To do")
        case .confirmed: String(localized: "Confirmed")
        case .done: String(localized: "Done")
        case .cancelled: String(localized: "Cancelled")
        }
    }

    /// Said in words, never by colour alone. nil when the value is sure.
    static func known(_ basis: ItemFacts.Basis?) -> String? {
        switch ItemFacts.known(basis) {
        case "seen": String(localized: "Seen in the picture")
        case "guess": String(localized: "A guess")
        default: nil
        }
    }

    static func kind(_ kind: String) -> String {
        switch kind {
        case "number": String(localized: "Number")
        case "money": String(localized: "Amount")
        case "flag": String(localized: "Yes or No")
        case "date": String(localized: "Date")
        case "link": String(localized: "Link")
        case "place": String(localized: "Place")
        default: String(localized: "Text")
        }
    }

    // MARK: - Values

    /// One value in one line: a detail's row, a list's row and an offer all say it the same way.
    static func value(_ value: ItemFacts.Value) -> String {
        switch value {
        case .text(let text), .place(let text), .choice(let text): text
        case .number(let number, let unit): [localNumber(number), unit].compactMap { $0 }.joined(separator: " ")
        case .money(let minor, let currency, let per):
            MinorUnits.text(minor, code: currency) + (per.map { " / \($0)" } ?? "")
        case .flag(let flag): flag ? String(localized: "Yes") : String(localized: "No")
        case .date(let when): date(when)
        case .link(let url): ItemFacts.host(url) ?? url
        }
    }

    static func value(_ field: ItemFacts.Field) -> String { field.value.map(value) ?? field.said ?? "" }

    static func localNumber(_ number: String, locale: Locale = .current) -> String {
        number.replacingOccurrences(of: ".", with: locale.decimalSeparator ?? ".")
    }

    static func place(_ place: ItemFacts.Place) -> String {
        [place.name, place.address].compactMap { $0 }.joined(separator: ", ")
    }

    /// Where Maps finds it; nothing is looked up until the person taps.
    static func mapsURL(_ text: String, lat: String? = nil, lon: String? = nil) -> URL? {
        var parts = URLComponents(string: "https://maps.apple.com/")
        var query: [URLQueryItem] = text.isEmpty ? [] : [URLQueryItem(name: "q", value: text)]
        if let lat, let lon { query.append(URLQueryItem(name: "ll", value: "\(lat),\(lon)")) }
        guard !query.isEmpty else { return nil }
        parts?.queryItems = query
        return parts?.url
    }

    // MARK: - A price whose currency isn't settled

    /// Signs that several currencies are written with.
    private static let sharedSigns = [("$", ["USD", "CAD", "AUD", "NZD", "HKD", "SGD", "MXN"]), ("¥", ["JPY", "CNY"]),
                                      ("￥", ["JPY", "CNY"]), ("kr", ["SEK", "NOK", "DKK", "ISK"]),
                                      ("Rs", ["INR", "PKR", "LKR", "NPR"]), ("₨", ["INR", "PKR", "LKR", "NPR"]),
                                      ("£", ["GBP", "EGP", "LBP", "SDG", "SYP"])]

    /// The amounts a price of unsettled currency can be (§19.1, `amount`): in each currency its sign can mean, the person's own
    /// first when it is one; with no sign, in their own. A currency that can't hold the amount ("8.40" in yen) isn't offered.
    static func currencyOffers(_ field: ItemFacts.Field, own: String) -> [ItemFacts.Value] {
        guard case .text(let text) = field.value, let amount = field.extra["amount"]?.stringValue, ItemFacts.isDecimal(amount),
              let number = Decimal(string: amount, locale: Locale(identifier: "en_US_POSIX")) else { return [] }
        let parts = text.components(separatedBy: " / ")
        let per = parts.count > 1 ? parts.last : nil
        let words = parts[0].split { !($0.isLetter || $0.isCurrencySymbol) }.map(String.init)
        var meant: [String] = []
        for (sign, codes) in sharedSigns where words.contains(where: { sign.first!.isLetter ? $0 == sign : $0.contains(sign) }) {
            meant += codes.filter { !meant.contains($0) }
        }
        let codes = words.isEmpty ? [own] : meant.filter { $0 == own } + meant.filter { $0 != own }
        return codes.compactMap { code in
            var scaled = number * pow(10, MinorUnits.exponent(code)), whole = Decimal()
            NSDecimalRound(&whole, &scaled, 0, .plain)
            guard whole == scaled, abs(whole) < 1_000_000_000_000_000 else { return nil }
            return .money(minor: NSDecimalNumber(decimal: whole).int64Value, currency: code, per: per)
        }
    }

    // MARK: - How the person writes

    static func writing(locale: Locale = .current, currency: String = CurrencyFormat.currencyCode) -> ItemDetailsLayout.Writing {
        var codes = ["GBP", "USD", "EUR", "JPY", "CHF", "CAD", "AUD", "NZD", "CNY", "INR", "SEK", "NOK", "DKK", "PLN",
                     "ZAR", "BRL", "MXN", "HKD", "SGD", "KRW", "AED", "THB", "TRY"]
        if !codes.contains(currency) { codes.append(currency) }
        let plain = ["GBP": "£", "USD": "$", "EUR": "€", "JPY": "¥", "CNY": "¥", "INR": "₹", "KRW": "₩", "CAD": "$",
                     "AUD": "$", "NZD": "$", "HKD": "$", "SGD": "$", "MXN": "$"]
        let currencies = codes.map { code in
            var symbols = [CurrencyFormat.symbol(for: code, locale: locale)]
            if let bare = plain[code], !symbols.contains(bare) { symbols.append(bare) }
            return ItemDetailsLayout.Writing.Currency(code: code, symbols: symbols, digits: MinorUnits.exponent(code))
        }
        let order = DateFormatter.dateFormat(fromTemplate: "yMd", options: 0, locale: locale) ?? "d/M/y"
        let day = order.firstIndex(of: "d") ?? order.startIndex, month = order.firstIndex(of: "M") ?? order.startIndex
        let dateOrder = order.first == "y" ? "ymd" : day < month ? "dmy" : "mdy"
        let formatter = DateFormatter()
        formatter.locale = locale
        let forms = [formatter.monthSymbols, formatter.shortMonthSymbols, formatter.standaloneMonthSymbols,
                     formatter.shortStandaloneMonthSymbols].compactMap { $0 }
        let months = (0..<12).map { index in
            forms.compactMap { $0.indices.contains(index) ? $0[index].replacingOccurrences(of: ".", with: "") : nil }
        }
        return ItemDetailsLayout.Writing(
            decimal: locale.decimalSeparator ?? ".", group: locale.groupingSeparator ?? "", currency: currency,
            currencies: currencies, dateOrder: dateOrder, months: months, joins: ["de", "of", "the"],
            yes: ["yes", String(localized: "Yes")], no: ["no", String(localized: "No")],
            notUnits: ["st", "nd", "rd", "th", "am", "pm"])
    }
}

// MARK: - The item's own places

extension ListItem {

    /// The places the app already has for a detail (A12: "goes there, not into a second copy").
    var detailBuiltIns: [ItemDetailsLayout.BuiltIn] {
        if isDraft { return [] }
        let code = isPlan ? currency ?? CurrencyFormat.currencyCode : CurrencyFormat.currencyCode
        let minor: Int64? = isPlan ? costMinor.map(Int64.init) : estimatedPrice.flatMap { price in
            price > 0 ? Int64(exactly: (price * pow(10, Double(MinorUnits.exponent(code)))).rounded()) : nil
        }
        var out: [ItemDetailsLayout.BuiltIn] = [
            .init(slot: .price, label: String(localized: "Price"),
                  value: minor.map { .money(minor: $0, currency: code, per: nil) }),
            .init(slot: .link, label: String(localized: "Link"), value: link.flatMap { $0.isEmpty ? nil : .link($0) }),
            .init(slot: .notes, label: String(localized: "Notes"), value: notes.flatMap { $0.isEmpty ? nil : .text($0) }),
        ]
        if isPlan {
            out.append(.init(slot: .place, label: String(localized: "Place"), value: placeName.map { .place($0) }))
        } else {
            out.append(.init(slot: .date, label: String(localized: "Due"),
                             value: dueDate.map { .date(ItemDetailText.when($0)) }))
        }
        return out
    }

    /// Writes a value into the app's own place for it. false: it can't hold it, so it stays with the details.
    func setBuiltIn(_ slot: ItemDetailsLayout.Slot, _ value: ItemFacts.Value) -> Bool {
        switch (slot, value) {
        case (.price, .money(let minor, let code, nil)):
            if isPlan {
                guard let whole = Int(exactly: minor) else { return false }
                (costMinor, currency) = (whole, code)
            } else {
                // The shopping price has no currency of its own.
                guard code == CurrencyFormat.currencyCode, minor >= 0 else { return false }
                estimatedPrice = Double(minor) / pow(10, Double(MinorUnits.exponent(code)))
            }
        case (.link, .link(let url)): link = url
        case (.notes, .text(let text)): notes = text
        case (.place, .place(let text)), (.place, .text(let text)):
            guard isPlan else { return false }
            placeName = text
        case (.date, .date(let when)):
            guard !isPlan, let due = ItemDetailText.due(when) else { return false }
            dueDate = due
        default: return false
        }
        return true
    }
}

extension ItemDetailText {

    /// A moment in this device's time, to the minute.
    static func when(_ date: Date, time: Bool = true, calendar: Calendar = .current) -> ItemFacts.When {
        var gregorian = Calendar(identifier: .gregorian)
        gregorian.timeZone = calendar.timeZone
        let c = gregorian.dateComponents([.year, .month, .day, .hour, .minute], from: date)
        var text = String(format: "%04d-%02d-%02d", c.year ?? 2000, c.month ?? 1, c.day ?? 1)
        if time { text += String(format: "T%02d:%02d", c.hour ?? 0, c.minute ?? 0) }
        return ItemFacts.When(start: text)
    }

    /// The instant a written date stands for here: its own time, or 6 pm on a day.
    static func due(_ when: ItemFacts.When) -> Date? {
        guard let m = when.first, let year = m.year, let month = m.month, let day = m.day else { return nil }
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = when.zone.flatMap(TimeZone.init(identifier:)) ?? .current
        let minute = m.minute ?? 18 * 60
        return calendar.date(from: DateComponents(year: year, month: month, day: day, hour: minute / 60, minute: minute % 60))
    }

    /// Today as a `CivilDate` day.
    static func today(_ date: Date = .now) -> Int {
        CivilDate.day(String(when(date, time: false).start)) ?? 0
    }
}
