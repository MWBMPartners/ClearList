import Foundation
import SwiftData
import Testing
@testable import Clearlist

@Suite struct RealtimeJoinRefTests {
    @Test func framesTaggedWithASupersededJoinAreStale() {
        #expect(!RealtimeClient.belongsToCurrentJoin(event: "phx_close", ref: "3", joinRef: "3", currentJoinRef: "7"))
        #expect(!RealtimeClient.belongsToCurrentJoin(event: "postgres_changes", ref: nil, joinRef: "3", currentJoinRef: "7"))
        #expect(RealtimeClient.belongsToCurrentJoin(event: "postgres_changes", ref: nil, joinRef: "7", currentJoinRef: "7"))
    }

    @Test func v1LifecycleEventsWithoutJoinRefAreMatchedByRef() {
        #expect(!RealtimeClient.belongsToCurrentJoin(event: "phx_close", ref: "3", joinRef: nil, currentJoinRef: "7"))
        #expect(!RealtimeClient.belongsToCurrentJoin(event: "phx_error", ref: "3", joinRef: nil, currentJoinRef: "7"))
        #expect(RealtimeClient.belongsToCurrentJoin(event: "phx_close", ref: "7", joinRef: nil, currentJoinRef: "7"))
        #expect(RealtimeClient.belongsToCurrentJoin(event: "phx_error", ref: nil, joinRef: nil, currentJoinRef: "7"))
    }

    @Test func v1DataFramesAndOtherRepliesAreKept() {
        #expect(RealtimeClient.belongsToCurrentJoin(event: "postgres_changes", ref: nil, joinRef: nil, currentJoinRef: "7"))
        #expect(RealtimeClient.belongsToCurrentJoin(event: "presence_diff", ref: nil, joinRef: nil, currentJoinRef: "7"))
        #expect(RealtimeClient.belongsToCurrentJoin(event: "phx_reply", ref: "9", joinRef: nil, currentJoinRef: "7"))
    }

    @Test func backoffDoublesThenCapsAtThirtySeconds() {
        #expect((0...6).map { RealtimeClient.backoffDelay(attempt: $0) } == [1, 2, 4, 8, 16, 30, 30])
        #expect(RealtimeClient.backoffDelay(attempt: 5_000) == 30)
    }
}

@MainActor
@Suite struct HouseholdCurrentUserTests {
    private func makeContext() throws -> (ModelContainer, ModelContext) {
        let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
        let container = try ModelContainer(for: HouseholdMember.self, Receipt.self, configurations: config)
        return (container, ModelContext(container))
    }

    private func currentUsers(in context: ModelContext) throws -> [HouseholdMember] {
        try context.fetch(FetchDescriptor<HouseholdMember>()).filter(\.isCurrentUser)
    }

    @Test func insertsYouOnlyWhenNoneExists() throws {
        let (_, context) = try makeContext()
        context.insert(HouseholdMember(name: "Sam"))
        try HouseholdMember.ensureSingleCurrentUser(in: context)
        try HouseholdMember.ensureSingleCurrentUser(in: context)
        try context.save()

        let you = try currentUsers(in: context)
        #expect(you.count == 1)
        #expect(you.first?.name == "You")
        #expect(try context.fetchCount(FetchDescriptor<HouseholdMember>()) == 2)
    }

    @Test func keepsOldestCurrentUserAndMovesDuplicateReceiptsToIt() throws {
        let (_, context) = try makeContext()
        let oldest = HouseholdMember(name: "Xav", isCurrentUser: true, createdAt: Date(timeIntervalSince1970: 100))
        let newer = HouseholdMember(name: "You", isCurrentUser: true, createdAt: Date(timeIntervalSince1970: 200))
        let newest = HouseholdMember(name: "You", isCurrentUser: true, createdAt: Date(timeIntervalSince1970: 300))
        let partner = HouseholdMember(name: "Sam", createdAt: Date(timeIntervalSince1970: 50))
        for member in [newest, partner, newer, oldest] { context.insert(member) }
        let fromNewer = Receipt(storeName: "Tesco", total: 12, householdMemberId: newer.id)
        let fromPartner = Receipt(storeName: "Aldi", total: 8, householdMemberId: partner.id)
        let unassigned = Receipt(storeName: "Lidl", total: 5)
        for receipt in [fromNewer, fromPartner, unassigned] { context.insert(receipt) }

        try HouseholdMember.ensureSingleCurrentUser(in: context)
        try context.save()

        let remaining = try context.fetch(FetchDescriptor<HouseholdMember>())
        #expect(Set(remaining.map(\.id)) == [oldest.id, partner.id])
        #expect(fromNewer.householdMemberId == oldest.id)
        #expect(fromPartner.householdMemberId == partner.id)
        #expect(unassigned.householdMemberId == nil)
    }

    @Test func equalCreationDatesKeepTheSameSurvivorRegardlessOfInsertOrder() throws {
        let created = Date(timeIntervalSince1970: 100)
        let lowID = try #require(UUID(uuidString: "00000000-0000-0000-0000-00000000000A"))
        let highID = try #require(UUID(uuidString: "00000000-0000-0000-0000-00000000000B"))

        for order in [[lowID, highID], [highID, lowID]] {
            let (_, context) = try makeContext()
            for id in order {
                let member = HouseholdMember(name: "You", isCurrentUser: true, createdAt: created)
                member.id = id
                context.insert(member)
            }
            try HouseholdMember.ensureSingleCurrentUser(in: context)
            try context.save()
            #expect(try currentUsers(in: context).map(\.id) == [lowID])
        }
    }
}
