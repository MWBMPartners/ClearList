//
//  ShareAndCycleTests.swift
//  ClearlistTests
//
//  Invite links, universal-link parsing, widget budget, and the permanent-list
//  archive-and-reset cycle.
//

import Testing
import Foundation
import SwiftData
@testable import Clearlist

@Suite struct ShareLinkTests {
    @Test func listInviteUsesTheClearlistSite() {
        let url = ShareLinks.listInvite(token: "abc123")
        #expect(url == "https://clearl1st.mwbm.io/join?token=abc123")
    }

    @Test func appShareUsesTheGetPage() {
        #expect(ShareLinks.app == "https://clearl1st.mwbm.io/get")
    }

    @Test func anOutgoingShareDoesNotComeBackAsAJoin() {
        OutgoingShare.suppress("abc123")
        let url = URL(string: "https://clearl1st.mwbm.io/join?token=abc123")!
        #expect(OutgoingShare.isSuppressed("abc123"))
        #expect(OutgoingShare.incomingToken(from: url) == nil)
        OutgoingShare.release("abc123")
        #expect(OutgoingShare.incomingToken(from: url) == "abc123")
    }

    @Test func joinTokenAcceptsTheSiteAndTheCustomScheme() {
        let web = URL(string: "https://clearl1st.mwbm.io/join?token=abc123")!
        let app = URL(string: "clearlist://joinList?token=abc123")!
        let other = URL(string: "https://clearl1st.mwbm.io/lists")!
        #expect(ClearlistApp.joinToken(from: web) == "abc123")
        #expect(ClearlistApp.joinToken(from: app) == "abc123")
        #expect(ClearlistApp.joinToken(from: other) == nil)
        let insecure = URL(string: "http://clearl1st.mwbm.io/join?token=abc123")!
        #expect(ClearlistApp.joinToken(from: insecure) == nil)
        #expect(ClearlistApp.joinToken(from: URL(string: "https://clearl1st.mwbm.io/join?token=a%20b")!) == nil)
        #expect(ClearlistApp.joinToken(from: URL(string: "https://clearl1st.mwbm.io/join?token=%3Cscript%3E")!) == nil)
        #expect(ClearlistApp.joinToken(from: URL(string: "clearlist://joinList?token=a%2Bb")!) == nil)
        #expect(ClearlistApp.joinToken(from: URL(string: "clearlist://joinList?token=x%26next%3D")!) == nil)
        #expect(ClearlistApp.joinToken(from: URL(string: "clearlist://joinList?token=abc_DEF-123")!) == "abc_DEF-123")
    }

    @Test func budgetRatioNeedsBothNumbers() {
        var snapshot = WidgetListSnapshot(
            id: "1", name: "Groceries", emoji: "🛒",
            accentColorHex: "#34C759", isPinned: true,
            items: []
        )
        #expect(snapshot.budgetUsageRatio == nil)
        snapshot.budget = 40
        snapshot.estimatedSpend = 10
        #expect(snapshot.budgetUsageRatio == 0.25)
    }
}

@MainActor
private func groceriesWithMilkCollected() throws -> (ModelContext, ClearList) {
    let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
    let container = try ModelContainer(for: ClearList.self, configurations: config)
    let context = ModelContext(container)

    let list = ClearList(name: "Groceries", emoji: "🛒", listType: .grocery)
    context.insert(list)
    let milk = ListItem(name: "Milk", emoji: "🥛", quantity: 2, unit: "L", sortOrder: 0)
    milk.isChecked = true
    milk.list = list
    context.insert(milk)
    let eggs = ListItem(name: "Eggs", emoji: "🥚", sortOrder: 1)
    eggs.list = list
    context.insert(eggs)
    try context.save()
    return (context, list)
}

@MainActor
@Suite struct PermanentListCycleTests {
    @Test func finishingATripArchivesItAndClearsTheLiveList() throws {
        let (context, list) = try groceriesWithMilkCollected()
        list.isPermanent = true

        var deleted: [String] = []
        let cleared = PermanentListCycle.archiveTripAndClear(list, in: context) { deleted.append($0.name) }
        try context.save()

        #expect(cleared == 1)
        #expect(deleted == ["Milk"])
        #expect(list.items.map(\.name) == ["Eggs"])

        let archived = try context.fetch(FetchDescriptor<ClearList>()).filter(\.isArchived)
        #expect(archived.count == 1)
        #expect(archived.first?.archiveReason == "Completed")
        #expect(archived.first?.items.contains(where: { $0.name == "Milk" && $0.isChecked }) == true)
    }
}

@MainActor
@Suite struct CollectedItemsTests {
    @Test func clearingRemovesOnlyCollectedItems() throws {
        let (context, list) = try groceriesWithMilkCollected()
        list.completedAt = Date()

        let cleared = CollectedItems.clear(from: list, in: context)
        try context.save()

        #expect(cleared == 1)
        #expect(list.items.map(\.name) == ["Eggs"])
        #expect(list.completedAt == nil)
        let remaining = try context.fetch(FetchDescriptor<ListItem>())
        #expect(remaining.map(\.name) == ["Eggs"])
    }

    @Test func clearingANothingCollectedListChangesNothing() throws {
        let (context, list) = try groceriesWithMilkCollected()
        list.items.first { $0.name == "Milk" }?.isChecked = false
        #expect(CollectedItems.clear(from: list, in: context) == 0)
        #expect(list.items.count == 2)
    }
}

@MainActor
@Suite struct ListTemplateTests {
    @Test func savingATemplateKeepsTheOriginal() throws {
        let (context, list) = try groceriesWithMilkCollected()
        list.budget = 60

        let template = ListTemplates.saveAsTemplate(list, in: context)
        try context.save()

        #expect(template.isTemplate)
        #expect(!list.isTemplate)
        #expect(list.items.count == 2)
        #expect(template.items.count == 2)
        #expect(template.items.allSatisfy { !$0.isChecked })
        #expect(template.budget == 60)
    }

    @Test func startingFromATemplateMakesAFreshUncheckedList() throws {
        let (context, list) = try groceriesWithMilkCollected()
        list.isTemplate = true

        let started = ListTemplates.startList(from: list, named: "  Holiday Shop  ", in: context)
        try context.save()

        #expect(started.name == "Holiday Shop")
        #expect(!started.isTemplate)
        #expect(started.id != list.id)
        #expect(started.items.sorted { $0.sortOrder < $1.sortOrder }.map(\.name) == ["Milk", "Eggs"])
        #expect(started.items.allSatisfy { !$0.isChecked })
        #expect(started.items.first { $0.name == "Milk" }?.quantity == 2)
        #expect(list.items.count == 2)
    }

    @Test func aBlankNameKeepsTheTemplateName() throws {
        let (context, list) = try groceriesWithMilkCollected()
        let started = ListTemplates.startList(from: list, named: "   ", in: context)
        #expect(started.name == "Groceries")
    }
}

// MARK: - Import into a Trip (M9b §1.12, the share extension's booking path)

@Suite struct ShareBookingTests {
    private func folder() throws -> URL {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
        return url
    }

    @Test func sharedPdfIsCopiedIntoTheInbox() throws {
        let work = try folder()
        defer { try? FileManager.default.removeItem(at: work) }
        let source = work.appendingPathComponent("Ticket.pdf")
        try Data("%PDF-1.4 body".utf8).write(to: source)
        let inbox = work.appendingPathComponent("BookingInbox", isDirectory: true)
        let id = UUID()
        let result = BookingInbox.copyPDF(from: source, into: inbox, id: id)
        let name = id.uuidString.lowercased() + ".pdf"
        #expect(result == .copied(name))
        #expect(BookingInbox.isValidPDFFileName(name))
        #expect(try Data(contentsOf: inbox.appendingPathComponent(name)) == Data("%PDF-1.4 body".utf8))
        // The queue item points at the copy, and the app finds it there.
        let item = try #require(BookingInbox.shareItem(text: nil, pdfFile: name, pdfName: "Ticket.pdf"))
        #expect(BookingInbox.pdfURL(for: item, in: inbox) == inbox.appendingPathComponent(name))
    }

    /// A ticket saved weeks before it is shared: the copy is dated when it was shared, so the launch sweep (7 days by
    /// modification date) keeps it for the app to read. `copyItem` alone keeps the source's date.
    @Test func aSharedPdfSavedLongAgoSurvivesTheLaunchSweep() throws {
        let work = try folder()
        defer { try? FileManager.default.removeItem(at: work) }
        let source = work.appendingPathComponent("Ticket.pdf")
        try Data("%PDF-1.4 body".utf8).write(to: source)
        let shared = Date()
        try FileManager.default.setAttributes([.modificationDate: shared.addingTimeInterval(-30 * 86_400)], ofItemAtPath: source.path)
        let inbox = work.appendingPathComponent("BookingInbox", isDirectory: true)
        guard case .copied(let name) = BookingInbox.copyPDF(from: source, into: inbox, now: shared) else {
            Issue.record("expected a copy")
            return
        }
        let copy = inbox.appendingPathComponent(name)
        let dated = try #require(try copy.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate)
        #expect(abs(dated.timeIntervalSince(shared)) < 2, "dated when it was shared, not when it was saved")
        #expect(BookingInbox.sweep(directory: inbox, now: shared.addingTimeInterval(60)) == 0, "the next launch keeps it")
        #expect(FileManager.default.fileExists(atPath: copy.path))
        #expect(BookingInbox.sweep(directory: inbox, now: shared.addingTimeInterval(BookingInbox.sweepAge + 60)) == 1,
                "and a week after the share it goes")
    }

    @Test func oversizePdfIsRefused() throws {
        let work = try folder()
        defer { try? FileManager.default.removeItem(at: work) }
        let source = work.appendingPathComponent("Big.pdf")
        try Data(count: 1_001).write(to: source)
        let inbox = work.appendingPathComponent("BookingInbox", isDirectory: true)
        #expect(BookingInbox.copyPDF(from: source, into: inbox, maxBytes: 1_000) == .tooLarge)
        #expect((try? FileManager.default.contentsOfDirectory(atPath: inbox.path)) ?? [] == [], "nothing is copied")
        #expect(BookingInbox.copyPDF(from: source, into: inbox, maxBytes: 1_001) != .tooLarge)
        #expect(BookingInbox.maxPDFBytes == 10_000_000)
        #expect(BookingInbox.copyPDF(from: work.appendingPathComponent("missing.pdf"), into: inbox) == .failed)
    }

    @Test func importBookingEnqueuesPreparedText() throws {
        let work = try folder()
        defer { try? FileManager.default.removeItem(at: work) }
        let inbox = AppGroupInbox(directory: work.appendingPathComponent("inbox"))
        try inbox.activate(scope: "alice")
        let raw = "Booking\u{200B} confirmation\u{202E}  \r\n\r\n\r\nThe Zetter Townhouse\tCheck-in 2 June  "
        let item = try #require(BookingInbox.shareItem(text: raw, pdfFile: nil, pdfName: nil, now: Date(timeIntervalSince1970: 5)))
        #expect(item.text == "Booking confirmation\n\nThe Zetter Townhouse Check-in 2 June", "hidden characters out, blank lines folded")
        try inbox.enqueue(BookingInbox.bounded(item), kind: "booking", scope: "alice")
        let queued = try inbox.read(BookingImportItem.self, kind: "booking", scope: "alice")
        #expect(queued.map(\.payload.text) == [item.text] && queued[0].payload.sharedAt == Date(timeIntervalSince1970: 5))
        // Neither text nor a PDF: nothing to queue. An unsafe file name is dropped.
        #expect(BookingInbox.shareItem(text: " \u{200B} ", pdfFile: nil, pdfName: nil) == nil)
        #expect(BookingInbox.shareItem(text: "x".padding(toLength: 30, withPad: "x", startingAt: 0), pdfFile: "../evil.pdf", pdfName: nil)?.pdfFile == nil)
        // A 20,000-unit text still fits the inbox's payload cap once prepared.
        let long = try #require(BookingInbox.shareItem(text: String(repeating: "あ", count: 30_000), pdfFile: nil, pdfName: nil))
        #expect(long.text?.utf16.count == 20_000)
        try inbox.enqueue(BookingInbox.bounded(long), kind: "booking", scope: "alice")
    }

    // MARK: Activation rule

    /// The rule string of the share extension's Info.plist (the file itself, not a copy).
    private func activationRule() throws -> String {
        let url = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("ClearlistShare/Info.plist")
        let plist = try #require(try PropertyListSerialization.propertyList(from: Data(contentsOf: url), format: nil) as? [String: Any])
        let attributes = try #require((plist["NSExtension"] as? [String: Any])?["NSExtensionAttributes"] as? [String: Any])
        return try #require(attributes["NSExtensionActivationRule"] as? String, "the rule is a predicate string")
    }

    /// A share carrying one attachment per list of type identifiers.
    private func share(_ attachments: [[String]]) -> [String: Any] {
        ["extensionItems": [["attachments": attachments.map { ["registeredTypeIdentifiers": $0] }]]]
    }

    @Test func theActivationRuleParsesAndTakesAPdfTextAndAWebLink() throws {
        let predicate = NSPredicate(format: try activationRule())
        #expect(predicate.evaluate(with: share([["com.adobe.pdf"]])), "one PDF")
        #expect(predicate.evaluate(with: share([["public.plain-text", "public.utf8-plain-text"]])), "plain text")
        #expect(predicate.evaluate(with: share([["public.url"]])), "a web link")
        #expect(predicate.evaluate(with: share([["public.jpeg"], ["com.adobe.pdf"]])), "a PDF among other attachments")
    }

    /// The rule today (S1-10, the Smart Inbox brief): a PDF, plain text, an image (a photo or a screenshot) or a web link
    /// that isn't a file link. Anything else, a file link on its own, and a share of nothing are left alone.
    @Test func theActivationRuleOffersImagesAndLeavesFileLinksAndOtherFilesAlone() throws {
        let rule = try activationRule()
        #expect(rule.contains("public.image"), "images are in the rule")
        let predicate = NSPredicate(format: rule)
        #expect(predicate.evaluate(with: share([["public.jpeg", "public.image"]])), "a photo")
        #expect(predicate.evaluate(with: share([["public.png"]])), "a screenshot")
        #expect(predicate.evaluate(with: share([["public.heic"]])), "a HEIC photo")
        #expect(predicate.evaluate(with: share([["public.file-url", "public.url"], ["public.png"]])), "a file link beside an image")
        #expect(!predicate.evaluate(with: share([["public.file-url", "public.url"]])), "a file link alone")
        #expect(!predicate.evaluate(with: share([["public.mpeg-4", "public.movie"]])), "a video")
        #expect(!predicate.evaluate(with: share([["public.mp3"]])), "audio")
        #expect(!predicate.evaluate(with: share([])), "nothing shared")
    }
}
