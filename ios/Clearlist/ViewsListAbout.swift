//
//  ViewsListAbout.swift
//  Clearlist
//
//  Lists the AI may see (A13; ServicesListAbout.swift) on screen: in Settings ▸ Smart Inbox the phone's own reading, the switch
//  with its notice and state and the way to Private Lists; what each list is for, in Learned Rules and in the list's own settings,
//  with its lock; a private list's mark on Lists; and the one suggestion to turn the switch on. Android: `ListAboutSettings.kt`.
//
//  Identifiers: `lists-about-phone`, `lists-about-phone-note`, `lists-about-hint`, `lists-about`, `lists-about-note`,
//  `lists-about-again`, `lists-private-link`, `lists-private-<id>`, `lists-private-note-<id>`,
//  `list-private`, `list-private-note`, `list-private-mark`, `list-about-words`, `list-about-remove`, `lists-about-words-<id>`,
//  `lists-about-edit-<id>`, `lists-about-remove-<id>`, `lists-about-remove-all`, `lists-about-offer`, `lists-about-offer-accept`,
//  `lists-about-offer-dismiss`, `lists-review-row`, `lists-review-body`, `lists-review-done`.
//

import SwiftUI

struct ListAboutSettingsRows: View {
    /// Smart filing is on: only then are the settings offered. While one is on it always shows, so it can be turned off.
    var isOffered: Bool
    var reader: ListAboutReader = .shared
    @State private var asks = false

    var body: some View {
        if reader.onPhone {
            if isOffered {
                Toggle(isOn: Binding(get: { reader.isPhoneOn }, set: { on in
                    reader.setOnPhone(on)
                    if on { ListAboutWatch.shared.start() }
                })) {
                    Label(ListAboutText.phoneTitle, systemImage: "iphone")
                }
                .accessibilityIdentifier("lists-about-phone")
                Text(ListAboutText.phoneState(isOn: reader.isPhoneOn, isPreparing: reader.phone == .preparing, isReading: reader.isReading,
                                              read: reader.counts.read, waiting: reader.counts.waiting))
                    .sectionNote()
                    .accessibilityIdentifier("lists-about-phone-note")
            }
        } else if isOffered, reader.phone == .switchedOff {
            Text(ListAboutText.switchedOff).sectionNote().accessibilityIdentifier("lists-about-hint")
        }
        if reader.isOn || isOffered && (reader.isAvailable == true || reader.stopped == "offline" || reader.message != nil) {
            switchRows
        }
    }

    @ViewBuilder private var switchRows: some View {
        Toggle(isOn: Binding(get: { reader.isOn }, set: { on in
            if on { asks = true } else { Task { await reader.turnOff() } }
        })) {
            Label(ListAboutText.title, systemImage: "sparkles")
        }
        .disabled(reader.isChanging || !reader.isOn && reader.isAvailable != true)
        .accessibilityIdentifier("lists-about")
        .listAccessNotice(isPresented: $asks, reader: reader)
        Text(ListAboutText.state(isOn: reader.isOn, isReading: reader.isReading, stopped: reader.stopped, isUnsaved: reader.isUnsaved,
                                 seen: reader.lists.count - reader.privateIDs.count, kept: reader.privateIDs.count,
                                 needsReview: reader.needsReview))
            .sectionNote()
            .accessibilityIdentifier("lists-about-note")
        if let message = reader.message {
            Text(message).appFont(size: 13).foregroundStyle(Color.warningText)
        }
        if reader.needsReview {
            ListReviewRow(reader: reader)
        } else if reader.isOn {
            if reader.isUnsaved || reader.stopped != nil && reader.counts.waiting > 0 {
                Button(ListAboutText.tryAgain) { Task { await reader.run(byHand: true) } }
                    .frame(minHeight: 44)
                    .disabled(reader.isReading)
                    .accessibilityIdentifier("lists-about-again")
            }
            NavigationLink { Pushed { PrivateListsView(reader: reader) } } label: {
                Label(ListAboutText.privateTitle, systemImage: "lock")
            }
            .accessibilityIdentifier("lists-private-link")
        }
    }
}

extension View {
    /// The notice. Its Continue is the agreement.
    func listAccessNotice(isPresented: Binding<Bool>, reader: ListAboutReader) -> some View {
        confirmationDialog(ListAboutText.noticeTitle, isPresented: isPresented, titleVisibility: .visible) {
            Button(ListAboutText.agree) {
                Task {
                    await reader.turnOn()
                    await reader.run()
                }
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text(ListAboutText.notice(phoneDescribes: reader.onPhone))
        }
    }
}

/// The look at the lists before anything goes: opens by itself once, and stays as a row until Done.
struct ListReviewRow: View {
    let reader: ListAboutReader
    @State private var shows = false

    var body: some View {
        Button { shows = true } label: {
            Label(ListAboutText.reviewTitle, systemImage: "lock").frame(minHeight: 44)
        }
        .accessibilityIdentifier("lists-review-row")
        .sheet(isPresented: $shows) {
            NavigationStack {
                PrivateListsView(reader: reader, done: {
                    shows = false
                    Task { await reader.finishReview() }
                })
            }
            .appStyled()
        }
        .onAppear {
            guard !reader.reviewShown else { return }
            reader.reviewShown = true
            shows = true
        }
    }
}

/// Every list, with its lock and why.
struct PrivateListsView: View {
    var reader: ListAboutReader = .shared
    /// Set where this is the review, a step of turning the switch on.
    var done: (() -> Void)?

    var body: some View {
        List {
            if done != nil {
                Section {
                    Text(ListAboutText.reviewBody)
                        .appFont(size: 15)
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityIdentifier("lists-review-body")
                } header: {
                    StyleSectionTitle(title: ListAboutText.reviewTitle)
                }
                .styledRow()
            }
            Section {
                ForEach(reader.lists) { list in
                    ListLockRows(list: list, reader: reader, title: list.name, identifier: "lists-private-\(list.id)",
                                 noteIdentifier: "lists-private-note-\(list.id)")
                }
            } footer: {
                Text(ListAboutText.privateFooter).sectionNote()
            }
            .styledRow()
        }
        .styledList()
        .navigationTitle(ListAboutText.privateTitle)
        .toolbar {
            if let done {
                ToolbarItem(placement: .confirmationAction) {
                    Button(ListAboutText.reviewDone, action: done).accessibilityIdentifier("lists-review-done")
                }
            }
        }
        .onAppear { reader.refresh() }
        .task { await reader.sync() }
    }
}

/// One list's lock: the switch, and why it is as it is.
struct ListLockRows: View {
    let list: ListAccess
    let reader: ListAboutReader
    let title: String
    let identifier: String
    let noteIdentifier: String
    @State private var confirms = false

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Toggle(isOn: Binding(get: { list.lock.isOn }, set: { on in
                if !on && list.automatic != nil { confirms = true }
                else { Task { await reader.setPrivate(on, id: list.id) } }
            })) {
                Text(verbatim: title).fixedSize(horizontal: false, vertical: true)
            }
            .frame(minHeight: 44)
            .disabled(list.lock.isFixed)
            .accessibilityIdentifier(identifier)
            .confirmationDialog(ListAboutText.unlockTitle(list.name), isPresented: $confirms, titleVisibility: .visible) {
                Button(ListAboutText.unlock) { Task { await reader.setPrivate(false, id: list.id) } }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text(ListAboutText.unlockMessage(list.automatic, sendsItems: !reader.onPhone))
            }
            Text(ListAboutText.reason(list.lock))
                .sectionNote()
                .foregroundStyle(list.lock.isUnsaved ? Color.warningText : Theme.current.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityIdentifier(noteIdentifier)
        }
    }
}

/// In a list's own settings: its lock while the switch is on, and what has been learned of what it is for.
struct ListAccessSections: View {
    let listID: String
    let name: String
    let reader: ListAboutReader
    let store: FilingMemoryStore
    /// Read from the start: with nothing to show there is no view to read it from.
    @State private var memory: FilingMemory

    init(listID: String, name: String, reader: ListAboutReader, store: FilingMemoryStore) {
        (self.listID, self.name, self.reader, self.store) = (listID, name, reader, store)
        _memory = State(initialValue: store.memory)
    }

    var body: some View {
        Group {
            if let list = reader.lists.first(where: { $0.id == listID }) {
                Section {
                    ListLockRows(list: list, reader: reader, title: ListAboutText.privateToggle, identifier: "list-private",
                                 noteIdentifier: "list-private-note")
                } footer: {
                    Text(ListAboutText.privateFooter).sectionNote()
                }
                .styledRow()
            }
            if let words = memory.about?.words(for: listID, named: name), !words.isEmpty {
                Section {
                    VStack(alignment: .leading, spacing: 2) {
                        if let line = memory.about?.lists[listID]?.line { Text(verbatim: line).appFont(size: 15) }
                        Text(verbatim: words.joined(separator: ", ")).sectionNote()
                    }
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityElement(children: .combine)
                    .accessibilityIdentifier("list-about-words")
                    Button(ListAboutText.remove, role: .destructive) {
                        store.change { $0.about?.removeAll(from: listID) }
                        memory = store.memory
                        ListAboutWatch.shared.start()
                    }
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("list-about-remove")
                } header: {
                    StyleSectionTitle(title: ListAboutText.forTitle)
                }
                .styledRow()
            }
        }
    }
}

/// Beside a private list's name on Lists, only while the switch is on.
struct PrivateListMark: View {
    let list: ClearList
    var reader: ListAboutReader = .shared

    var body: some View {
        if reader.privateIDs.contains(list.id.uuidString.lowercased()) {
            Image(systemName: "lock.fill")
                .appFont(size: 12)
                .foregroundStyle(Theme.current.textSecondary)
                .accessibilityLabel(ListAboutText.privateMark)
                .accessibilityIdentifier("list-private-mark")
        }
    }
}

/// The one suggestion to turn the switch on, in the inbox. One tap opens the notice; dismissed, it never comes back.
struct ListAccessOfferSection: View {
    var reader: ListAboutReader = .shared
    @State private var asks = false
    /// Its button was tapped: the review follows from here.
    @State private var accepted = false

    var body: some View {
        // Whether there is anything to offer is asked when it falls due (`checkOffer`): an empty section runs nothing.
        if accepted && reader.needsReview {
            Section { ListReviewRow(reader: reader) }.styledRow()
        } else if reader.isOfferDue && reader.isAvailable == true {
            Section {
                Text(ListAboutText.offer)
                    .appFont(size: 15)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("lists-about-offer")
                Button { (asks, accepted) = (true, true) } label: {
                    Label(ListAboutText.offerAccept, systemImage: "sparkles").frame(minHeight: 44)
                }
                .listAccessNotice(isPresented: $asks, reader: reader)
                .accessibilityIdentifier("lists-about-offer-accept")
                Button(ListAboutText.offerDismiss) { reader.dismissOffer() }
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("lists-about-offer-dismiss")
            } header: {
                StyleSectionTitle(title: ListAboutText.suggested)
            }
            .styledRow()
        }
    }
}

/// In Learned Rules, beside the words the lists have learned from filing.
struct ListAboutWordsSection: View {
    let memory: FilingMemory
    /// The lists on this device, by name.
    let lists: [(id: String, name: String)]
    let change: ((inout FilingMemory) -> Void) -> Void
    /// Opens the list's own settings, to say what it is for in their words.
    var edit: (String) -> Void = { _ in }

    private var found: [(id: String, name: String, line: String?, words: [String])] {
        lists.compactMap { list in
            memory.about?.words(for: list.id, named: list.name).flatMap {
                $0.isEmpty ? nil : (list.id, list.name, memory.about?.lists[list.id]?.line, $0)
            }
        }
    }

    var body: some View {
        if !found.isEmpty {
            Section {
                ForEach(found, id: \.id) { list in
                    HStack {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(verbatim: list.name).appFont(size: 17, weight: .semibold)
                            if let line = list.line { Text(verbatim: line).appFont(size: 15) }
                            Text(verbatim: list.words.joined(separator: ", ")).sectionNote()
                        }
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityElement(children: .combine)
                        .accessibilityIdentifier("lists-about-words-\(list.id)")
                        Spacer()
                        Button { edit(list.id) } label: {
                            Image(systemName: "pencil").frame(width: 44, height: 44).contentShape(Rectangle())
                        }
                        .buttonStyle(.borderless)
                        .accessibilityLabel("\(ListAboutText.ownWords): \(list.name)")
                        .accessibilityIdentifier("lists-about-edit-\(list.id)")
                        Menu {
                            ForEach(list.words, id: \.self) { word in
                                Button("Remove “\(word)”", role: .destructive) { change { $0.about?.remove(word, from: list.id) } }
                            }
                            Button("Remove All of These", role: .destructive) { change { $0.about?.removeAll(from: list.id) } }
                        } label: {
                            Image(systemName: "trash").frame(width: 44, height: 44).contentShape(Rectangle())
                        }
                        .accessibilityLabel("Remove words for \(list.name)")
                        .accessibilityIdentifier("lists-about-remove-\(list.id)")
                    }
                }
                Button("Remove All", role: .destructive) { change { $0.about?.clear() } }
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("lists-about-remove-all")
            } header: {
                // One wording on both phones (strings_list_about.xml).
                StyleSectionTitle(title: "What Your Lists Are For")   // OWNER REVIEW
            } footer: {
                Text(memory.about?.onPhone == true
                     ? "Learned on this iPhone from what's on your lists. These words only help suggest a list, and yours count for more. Words you remove don't come back."
                     : "Learned by reading your lists. These words only help suggest a list, and yours count for more. Lists you remove words from aren't read again.")
                    .sectionNote()
            }
            .styledRow()
        }
    }
}
