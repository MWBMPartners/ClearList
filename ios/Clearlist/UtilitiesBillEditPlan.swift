//
//  UtilitiesBillEditPlan.swift
//  Clearlist
//
//  Saving an edited bill without undoing anyone else's edits (holiday plan M7, docs/plans/designs/M7-bills.md
//  §7.2: "two managers editing different fields don't clobber each other"). The editor keeps the snapshot it
//  was loaded from (`BillEditorForm.baseline`); a save diffs the form against THAT, field by field, and
//  applies only those changes onto the bill as it is now. Lines or people someone else added stay; header
//  fields the user didn't touch keep their current value; a change to a line someone else deleted is
//  skipped, with a note. The whole edit is checked first (every intermediate state, in the order the steps
//  run), and each step that lands is written back into the form so a second Save after a failure never
//  repeats it. Pure apart from `save(through:)`, so the rules are tested without a screen.
//

import Foundation

/// The bill's four extras.
enum BillExtraKind: Equatable {
    case service, tip, tax, discount

    var path: WritableKeyPath<BillSnapshot, BillMath.Extra> {
        switch self {
        case .service: \.service
        case .tip: \.tip
        case .tax: \.tax
        case .discount: \.discount
        }
    }
}

/// One header field the user changed.
enum BillHeaderChange: Equatable {
    case merchant(String?)
    case date(String?)
    case currency(String)
    case mode(BillMode)
    /// Who paid (nil: nobody, for everyone-pays-at-the-table), by the editor's key for the person.
    case payer(BillEditorForm.Person.Key?)
    case extraAmount(BillExtraKind, Int64)
    case extraSplit(BillExtraKind, BillSplit)
    case receiptTotal(Int64?)

    /// This change written onto `bill`; `place` resolves a person's key to their place on the bill.
    func apply(to bill: inout BillSnapshot, place: (BillEditorForm.Person.Key) -> UUID?) {
        switch self {
        case .merchant(let value): bill.merchant = value
        case .date(let value): bill.billDate = value
        case .currency(let value): bill.currency = value
        case .mode(let value): bill.mode = value
        case .payer(let key): bill.payerParticipantID = key.flatMap(place)
        case .extraAmount(let kind, let amount): bill[keyPath: kind.path].amountMinor = amount
        case .extraSplit(let kind, let split): bill[keyPath: kind.path].split = split
        case .receiptTotal(let value): bill.receiptTotalMinor = value
        }
    }
}

/// The fields of one line the user changed (nil: untouched).
struct BillLineChange: Equatable {
    var name: String?
    var quantity: Int64?
    var totalMinor: Int64?
    /// The price of one: nil untouched, .some(nil) cleared, .some(x) set.
    var unitPrice: Int64??

    var isEmpty: Bool { name == nil && quantity == nil && totalMinor == nil && unitPrice == nil }

    /// What differs between the line as it was loaded and as it is now in the form.
    static func diff(from original: BillSnapshot.Line, to edited: BillSnapshot.Line) -> BillLineChange {
        var change = BillLineChange()
        if bounded(edited.name) != bounded(original.name) { change.name = edited.name }
        if edited.quantity != original.quantity { change.quantity = edited.quantity }
        if edited.totalMinor != original.totalMinor { change.totalMinor = edited.totalMinor }
        if edited.unitPriceMinor != original.unitPriceMinor { change.unitPrice = .some(edited.unitPriceMinor) }
        return change
    }

    private static func bounded(_ name: String) -> String {
        ServerBounds.billText(name, limit: ServerBounds.billLineNameLength) ?? name
    }

    /// The line as it is now, with these fields changed. A kept price of one that no longer adds up to the
    /// total is dropped (the same rule the editor applies).
    func applied(to line: BillSnapshot.Line) -> BillSnapshot.Line {
        var result = line
        if let name { result.name = name }
        if let quantity { result.quantity = quantity }
        if let totalMinor { result.totalMinor = totalMinor }
        if let unitPrice { result.unitPriceMinor = unitPrice }
        if let unit = result.unitPriceMinor, unit * result.quantity != result.totalMinor { result.unitPriceMinor = nil }
        return result
    }
}

/// Why an edit can't be saved (besides the store's own refusals).
enum BillEditError: LocalizedError, Equatable {
    case discountTooBig
    case lineRemoved(String)

    var errorDescription: String? {
        switch self {
        case .discountTooBig: return "The discount can't be more than the lines."
        case .lineRemoved(let name): return "“\(name)” was removed by someone else, so your change to it was skipped."
        }
    }
}

/// What a save will do, in the order it does it.
struct BillEditPlan: Equatable {
    enum Step: Equatable {
        case removePerson(UUID)
        case addPerson(BillEditorForm.Person.Key)
        case header([BillHeaderChange])
        case removeLine(UUID)
        case updateLine(UUID, BillLineChange)
        case addLine(BillDraft.Line)
    }

    var steps: [Step] = []
    /// Changes left out, and why (shown after the save).
    var skipped: [String] = []

    var isEmpty: Bool { steps.isEmpty }
    var headerChanges: [BillHeaderChange] {
        steps.flatMap { step -> [BillHeaderChange] in if case .header(let changes) = step { changes } else { [] } }
    }
}

/// What a save did.
struct BillEditOutcome: Equatable {
    var skipped: [String] = []
}

extension BillEditorForm {
    // MARK: Planning

    /// The user's own changes, as steps to apply onto `current` (the bill as it is now): validated whole, in order.
    func plan(against current: BillSnapshot, locale: Locale = .current) throws -> BillEditPlan {
        guard let baseline else { throw BillStoreError.notFound }
        let base = baseline.bill
        let draft = draft(locale: locale)
        var plan = BillEditPlan()

        // People: only those the user added or took off.
        var removeNow: [UUID] = [], removeLater: [UUID] = []
        var adds: [Person.Key] = []
        for person in people {
            if let id = person.participantID {
                guard !person.included, base.participant(id) != nil, current.participant(id) != nil else { continue }
                if current.payerParticipantID == id { removeLater.append(id) } else { removeNow.append(id) }
            } else if person.included, person.person != nil {
                adds.append(person.key)
            }
        }

        // Header: field by field against the loaded bill.
        var header: [BillHeaderChange] = []
        let merchant = ServerBounds.billText(draft.merchant, limit: ServerBounds.billMerchantLength)
        if merchant != ServerBounds.billText(base.merchant, limit: ServerBounds.billMerchantLength) { header.append(.merchant(merchant)) }
        if draft.billDate != base.billDate { header.append(.date(draft.billDate)) }
        if currency != base.currency { header.append(.currency(currency)) }
        if mode != base.mode { header.append(.mode(mode)) }
        let basePayer = baseline.payerKey
        let formPayer: Person.Key? = mode == .onePaid ? effectivePayer : nil
        if formPayer != basePayer { header.append(.payer(formPayer)) }
        for (kind, extra) in [(BillExtraKind.service, draft.service), (.tip, draft.tip), (.tax, draft.tax), (.discount, draft.discount)] {
            let was = base[keyPath: kind.path]
            if extra.amountMinor != was.amountMinor { header.append(.extraAmount(kind, extra.amountMinor)) }
            if extra.split != was.split { header.append(.extraSplit(kind, extra.split)) }
        }
        if draft.receiptTotalMinor != base.receiptTotalMinor { header.append(.receiptTotal(draft.receiptTotalMinor)) }
        // A payer who is gone (someone else removed them) can't be chosen.
        header = header.filter { change in
            guard case .payer(let key?) = change, key != .me else { return true }
            let known = people.first { $0.key == key }
            if let id = known?.participantID, current.participant(id) == nil {
                plan.skipped.append("The person who paid was removed by someone else, so the payer was left as it is.")
                return false
            }
            return true
        }
        // A discount that rises waits until the lines have; every other header change goes first.
        var late: [BillHeaderChange] = []
        header.removeAll { change in
            guard case .extraAmount(.discount, let amount) = change, amount > current.discount.amountMinor else { return false }
            late.append(change)
            return true
        }

        // Lines: added, removed and edited field by field.
        let wanted = Dictionary(draft.lines.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        var removeLines: [UUID] = []
        for line in base.lines where wanted[line.id] == nil && current.line(line.id) != nil { removeLines.append(line.id) }
        var updates: [(UUID, BillLineChange, Int64)] = []
        var addLines: [BillDraft.Line] = []
        for line in draft.lines {
            if let original = base.line(line.id) {
                let edited = BillSnapshot.Line(id: line.id, name: line.name, quantity: line.quantity, unitPriceMinor: line.unitPriceMinor,
                                               totalMinor: line.totalMinor, position: original.position)
                let change = BillLineChange.diff(from: original, to: edited)
                guard !change.isEmpty else { continue }
                if let now = current.line(line.id) {
                    updates.append((line.id, change, change.applied(to: now).totalMinor - now.totalMinor))
                } else {
                    plan.skipped.append(BillEditError.lineRemoved(original.name).errorDescription ?? "")
                }
            } else if current.line(line.id) == nil {
                addLines.append(line)
            }
        }
        // Lowered totals before raised ones, so the lines never pass the bound on the way.
        updates.sort { $0.2 < $1.2 }

        plan.steps += removeNow.map { .removePerson($0) }
        plan.steps += adds.map { .addPerson($0) }
        if !header.isEmpty { plan.steps.append(.header(header)) }
        plan.steps += removeLater.map { .removePerson($0) }
        plan.steps += removeLines.map { .removeLine($0) }
        plan.steps += updates.map { .updateLine($0.0, $0.1) }
        plan.steps += addLines.map { .addLine($0) }
        if !late.isEmpty { plan.steps.append(.header(late)) }

        try validate(plan, against: current)
        return plan
    }

    /// Runs the plan on a copy of `current` with the stores' own rules, step by step: any refusal comes before
    /// anything is queued, and every intermediate state is a valid bill.
    private func validate(_ plan: BillEditPlan, against current: BillSnapshot) throws {
        var bill = current
        var placeholders: [Person.Key: UUID] = [:]
        for person in people { if let id = person.participantID { placeholders[person.key] = id } }
        for step in plan.steps {
            switch step {
            case .removePerson(let id):
                guard bill.payerParticipantID != id else { throw BillStoreError.choosePayerFirst }
                bill.participants.removeAll { $0.id == id }
                bill.claims.removeAll { $0.participantID == id }
            case .addPerson(let key):
                let id = UUID()
                placeholders[key] = id
                let kind: BillSnapshot.Participant.Kind
                switch key {
                case .member(let user): kind = .member(userID: user)
                case .guest: kind = .guest
                default: kind = .me
                }
                bill.participants.append(.init(id: id, kind: kind, name: people.first { $0.key == key }?.name,
                                               position: BillRules.nextPosition(bill.participants.map(\.position))))
                try BillRules.requireWithinBounds(bill)
            case .header(let changes):
                var edited = bill
                for change in changes { change.apply(to: &edited) { placeholders[$0] } }
                var updated = BillRules.header(edited, over: bill)
                if let payer = updated.payerParticipantID, updated.participant(payer) == nil { updated.payerParticipantID = bill.payerParticipantID }
                try BillRules.requireWithinBounds(updated)
                bill = updated
            case .removeLine(let id):
                bill.lines.removeAll { $0.id == id }
                bill.claims.removeAll { $0.lineID == id }
            case .updateLine(let id, let change):
                guard let now = bill.line(id), let line = BillRules.boundedLine(change.applied(to: now)) else { continue }
                try BillRules.requireQuantityHoldsClaims(line, in: bill)
                if let index = bill.lines.firstIndex(where: { $0.id == id }) { bill.lines[index] = line }
                try BillRules.requireWithinBounds(bill)
            case .addLine(let line):
                let new = BillSnapshot.Line(id: line.id, name: line.name, quantity: line.quantity, unitPriceMinor: line.unitPriceMinor,
                                            totalMinor: line.totalMinor, position: BillRules.nextPosition(bill.lines.map(\.position)))
                guard let bounded = BillRules.boundedLine(new) else { continue }
                bill.lines.append(bounded)
                try BillRules.requireWithinBounds(bill)
            }
        }
        if bill.problems.contains(.discountExceedsItems), !current.problems.contains(.discountExceedsItems) {
            throw BillEditError.discountTooBig
        }
    }

    // MARK: Applying

    /// Saves the user's changes onto the stored bill. Plans against the bill as it is now, applies each step
    /// through the store, and writes every step that lands back into the form (the new places' ids, the loaded
    /// snapshot), so pressing Save again after a failure carries on instead of repeating what was done.
    mutating func save(through store: BillStore, bill id: UUID, locale: Locale = .current) throws -> BillEditOutcome {
        guard let current = store.bill(id: id) else { throw BillStoreError.notFound }
        let plan = try plan(against: current, locale: locale)
        for step in plan.steps {
            switch step {
            case .removePerson(let place):
                try store.removeParticipant(place, bill: id)
                landed(removedPerson: place)
            case .addPerson(let key):
                guard let who = people.first(where: { $0.key == key })?.person else { continue }
                let place = try store.addParticipant(who, bill: id)
                landed(addedPerson: key, place: place)
            case .header(let changes):
                guard var edited = store.bill(id: id) else { throw BillStoreError.notFound }
                let places = people
                for change in changes { change.apply(to: &edited) { key in places.first { $0.key == key }?.participantID } }
                try store.update(bill: edited)
                landed(header: changes)
            case .removeLine(let line):
                try store.removeLine(line, bill: id)
                landed(removedLine: line)
            case .updateLine(let line, let change):
                // The line as it is now: someone may have changed other fields (or removed it) since the plan.
                guard let now = store.bill(id: id)?.line(line) else { continue }
                try store.updateLine(change.applied(to: now), bill: id)
                landed(updatedLine: line, change: change)
            case .addLine(let line):
                try store.addLine(line, bill: id)
                landed(addedLine: line)
            }
        }
        return BillEditOutcome(skipped: plan.skipped)
    }

    private mutating func landed(removedPerson place: UUID) {
        baseline?.bill.participants.removeAll { $0.id == place }
        baseline?.keys[place] = nil
    }

    private mutating func landed(addedPerson key: Person.Key, place: UUID) {
        guard let index = people.firstIndex(where: { $0.key == key }) else { return }
        people[index].participantID = place
        let person = people[index]
        let kind: BillSnapshot.Participant.Kind
        switch key {
        case .member(let user): kind = .member(userID: user)
        case .guest: kind = .guest
        default: kind = .me
        }
        let position = BillRules.nextPosition(baseline?.bill.participants.map(\.position) ?? [])
        baseline?.bill.participants.append(.init(id: place, kind: kind, name: person.name, position: position))
        baseline?.keys[place] = key
    }

    private mutating func landed(header changes: [BillHeaderChange]) {
        guard var base = baseline else { return }
        let places = people
        for change in changes {
            change.apply(to: &base.bill) { key in places.first { $0.key == key }?.participantID }
            if case .payer(let key) = change { base.payerKey = key }
        }
        baseline = base
    }

    private mutating func landed(removedLine line: UUID) {
        baseline?.bill.lines.removeAll { $0.id == line }
    }

    private mutating func landed(updatedLine line: UUID, change: BillLineChange) {
        guard let index = baseline?.bill.lines.firstIndex(where: { $0.id == line }), let old = baseline?.bill.lines[index] else { return }
        baseline?.bill.lines[index] = change.applied(to: old)
    }

    private mutating func landed(addedLine line: BillDraft.Line) {
        let position = BillRules.nextPosition(baseline?.bill.lines.map(\.position) ?? [])
        baseline?.bill.lines.append(.init(id: line.id, name: line.name, quantity: line.quantity, unitPriceMinor: line.unitPriceMinor,
                                          totalMinor: line.totalMinor, position: position))
    }
}

extension BillLineChange {
    /// Edit Line: only the fields the user changed in the sheet, onto the line as it is now. A line someone
    /// else removed meanwhile is a note, not a silent re-add.
    @MainActor static func save(original: BillSnapshot.Line, edited: BillSnapshot.Line, bill id: UUID, through store: BillStore) throws {
        guard let current = store.bill(id: id)?.line(original.id) else { throw BillEditError.lineRemoved(original.name) }
        let change = diff(from: original, to: edited)
        guard !change.isEmpty else { return }
        try store.updateLine(change.applied(to: current), bill: id)
    }
}
