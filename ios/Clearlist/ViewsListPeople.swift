//
//  ViewsListPeople.swift
//  Clearlist
//

import Combine
import SwiftUI

/// The people on a list, for a row that names them. They arrive after the row is drawn: this part of it is drawn again when
/// they do, and not for everything else the sync engine announces.
struct ListPeople<Content: View>: View {
    private let id: UUID
    private let content: ([ListShareMember]) -> Content
    @State private var people: [ListShareMember]

    init(of id: UUID, @ViewBuilder content: @escaping ([ListShareMember]) -> Content) {
        self.id = id
        self.content = content
        _people = State(initialValue: SharedListSyncEngine.shared.members(of: id))
    }

    var body: some View {
        let engine = SharedListSyncEngine.shared
        content(people)
            .onReceive(engine.$membersByList.map { $0[engine.memberListID(of: id)] ?? [] }.removeDuplicates()) { people = $0 }
    }
}
