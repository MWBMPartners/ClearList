//
//  ViewsListAbout.swift
//  Clearlist
//
//  "Learn What My Lists Are For" on screen (ServicesListAbout.swift): the switch with its notice and state in Settings ▸ Smart
//  Inbox, and the words it learned in Learned Rules, each removable. Where the phone's own model does it there is no notice, since
//  nothing is sent. Android: `ListAboutSettings.kt`.
//
//  Identifiers: `lists-about`, `lists-about-phone`, `lists-about-note`, `lists-about-hint`, `lists-about-again`,
//  `lists-about-words-<id>`, `lists-about-remove-<id>`, `lists-about-remove-all`.
//

import SwiftUI

struct ListAboutSettingsRows: View {
    /// Smart filing is on: only then is the setting offered. While it is on it always shows, so it can be turned off.
    var isOffered: Bool
    var reader: ListAboutReader = .shared
    @State private var asks = false

    var body: some View {
        if reader.onPhone {
            if isOffered {
                Toggle(isOn: Binding(get: { reader.isOn }, set: { on in
                    reader.setOnPhone(on)
                    if on { ListAboutWatch.shared.start() }
                })) {
                    Label(ListAboutText.title, systemImage: "text.magnifyingglass")
                }
                .accessibilityIdentifier("lists-about-phone")
                Text(ListAboutText.phoneState(isOn: reader.isOn, isPreparing: reader.phone == .preparing, isReading: reader.isReading,
                                              read: reader.counts.read, waiting: reader.counts.waiting))
                    .sectionNote()
                    .accessibilityIdentifier("lists-about-note")
            }
        } else {
            haiku
            if isOffered, reader.phone == .switchedOff {
                Text(ListAboutText.switchedOff).sectionNote().accessibilityIdentifier("lists-about-hint")
            }
        }
    }

    @ViewBuilder private var haiku: some View {
        if reader.isOn || isOffered && (reader.isAvailable == true || reader.stopped == "offline" || reader.message != nil) {
            Toggle(isOn: Binding(get: { reader.isOn }, set: { on in
                if on { asks = true } else { Task { await reader.turnOff() } }
            })) {
                Label(ListAboutText.title, systemImage: "text.magnifyingglass")
            }
            .disabled(reader.isChanging || !reader.isOn && reader.isAvailable != true)
            .accessibilityIdentifier("lists-about")
            .confirmationDialog(ListAboutText.noticeTitle, isPresented: $asks, titleVisibility: .visible) {
                Button("Continue") {
                    Task {
                        await reader.turnOn()
                        await reader.run()
                    }
                }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text(ListAboutText.notice)
            }
            Text(ListAboutText.state(isOn: reader.isOn, isReading: reader.isReading, stopped: reader.stopped,
                                     read: reader.counts.read, waiting: reader.counts.waiting))
                .sectionNote()
                .accessibilityIdentifier("lists-about-note")
            if let message = reader.message {
                Text(message).appFont(size: 13).foregroundStyle(Color.warningText)
            }
            if reader.isOn, reader.stopped != nil, reader.counts.waiting > 0 {
                Button("Try Again") { Task { await reader.run(byHand: true) } }
                    .disabled(reader.isReading)
                    .accessibilityIdentifier("lists-about-again")
            }
        }
    }
}

/// In Learned Rules, beside the words the lists have learned from filing.
struct ListAboutWordsSection: View {
    let memory: FilingMemory
    /// The lists on this device, by name.
    let lists: [(id: String, name: String)]
    let change: ((inout FilingMemory) -> Void) -> Void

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
                // OWNER REVIEW: this section's words. One wording on both phones (strings_list_about.xml).
                StyleSectionTitle(title: "What Your Lists Are For")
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
