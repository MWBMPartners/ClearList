//
//  ItemDetailsPageTests.swift
//  ClearlistTests
//
//  The item page's side of details (V2 A12): the app's own places, one Undo, and a list's rows. Made-up data only.
//

import Foundation
import Testing
@testable import Clearlist

@MainActor @Suite struct ItemDetailsPageTests {

    @Test func aDetailTheAppHasAPlaceForGoesThere() {
        let item = ListItem(name: "Kettle")
        #expect(item.setDetail(label: "Link", value: .link("https://example.com/kettle")))
        #expect(item.link == "https://example.com/kettle")
        #expect(item.details.fields.isEmpty)

        #expect(item.setDetail(label: "Deposit", value: .text("Paid")))
        #expect(item.details.fields.map(\.label) == ["Deposit"])
        #expect(item.details.fields.first?.basis == .you)
    }

    @Test func theItemsOwnValueIsNeverReplacedByATypedDetail() {
        let item = ListItem(name: "Kettle")
        item.link = "https://example.com/mine"
        item.notes = "My note"
        item.estimatedPrice = 20
        #expect(item.setDetail(label: "Link", value: .link("https://example.com/other")))
        #expect(item.setDetail(label: "Notes", value: .text("Another note")))
        #expect(item.setDetail(label: "Price", value: .money(minor: 3000, currency: CurrencyFormat.currencyCode, per: nil)))
        #expect(item.link == "https://example.com/mine")
        #expect(item.notes == "My note")
        #expect(item.estimatedPrice == 20)
        #expect(item.details.fields.map(\.label) == ["Link", "Notes", "Price"])
    }

    @Test func removingTheLastDetailSaysItWasTakenAway() {
        let item = ListItem(name: "Coat")
        #expect(item.setDetail(label: "Size", value: .number("42", unit: nil)))
        #expect(item.setDetails(item.details.remove("fields:\(item.details.fields[0].id)")))
        #expect(item.factsJSON == "")
    }

    @Test func detailsReadTwiceFollowTheText() {
        let item = ListItem(name: "Coat"), other = ListItem(name: "Scarf")
        #expect(item.setDetail(label: "Size", value: .text("M")))
        let first = item.details
        #expect(item.details == first)
        #expect(item.setDetail(id: first.fields.first?.id, label: "Size", value: .text("L")))
        #expect(item.details.fields.map(\.value) == [.text("L")])
        other.factsJSON = item.factsJSON
        #expect(other.details == item.details)
        item.factsJSON = "{"
        #expect(item.detailReading == .damaged && other.details.fields.count == 1)
    }

    @Test func aNewerValueIsNeverWrittenOver() {
        let item = ListItem(name: "Coat")
        item.factsJSON = #"{"v":2,"odd":true}"#
        let model = ItemDetailsModel()
        #expect(!model.change(item, "Added") { $0.setDetail(label: "Size", value: .text("M")) })
        #expect(item.factsJSON == #"{"v":2,"odd":true}"#)
        #expect(model.undo == nil)
        #expect(model.problem != nil)
    }

    @Test func undoPutsBackOnlyWhatTheChangeAltered() {
        let item = ListItem(name: "Kettle")
        let model = ItemDetailsModel()
        model.change(item, "Added") { $0.setDetail(label: "Link", value: .link("https://example.com/a")) }
        item.notes = "Typed since"
        model.performUndo(item)
        #expect(item.link == nil)
        #expect(item.notes == "Typed since")

        model.change(item, "Added") { $0.setDetail(label: "Seat", value: .text("12A")) }
        model.performUndo(item)
        #expect(item.details.isEmpty)
    }

    @Test func rowsShowAndSortByTheChosenDetails() {
        let small = ListItem(name: "Small"), large = ListItem(name: "Large"), plain = ListItem(name: "Plain")
        #expect(small.setDetail(label: "Size", value: .number("8", unit: nil)))
        #expect(large.setDetail(label: "Size", value: .number("12", unit: nil)))
        let items = [large, plain, small]

        #expect(ListDetails.offered(items))
        #expect(ListDetails.names(items) == ["Size"])
        #expect(ListDetails.rowLine(small, ["size"]) == "Size: 8")
        #expect(ListDetails.rowLine(plain, ["Size"]) == nil)

        let runs = ListDetails.runs(items, sort: "field:Size", descending: false)
        #expect(runs.map { $0.items.map(\.name) } == [["Small", "Large"], ["Plain"]])

        let eight = ListDetails.values(items, by: "field:Size").first
        #expect(eight?.words == "8")
        #expect(ListDetails.filtered(items, ListDetailFilter(by: "field:Size", key: eight?.key ?? "")).map(\.name) == ["Small"])
    }

    @Test func theChoiceIsKeptForTheListAndForgottenWhenUsual() throws {
        let defaults = try #require(UserDefaults(suiteName: "item-details-\(UUID())"))
        let list = UUID()
        var choice = ListDetailChoice()
        choice.toggleRow("Size")
        choice.toggleRow("Colour")
        choice.toggleRow("Brand")
        #expect(choice.rows == ["Colour", "Brand"])
        choice.save(list, to: defaults)
        #expect(ListDetailChoice.load(list, from: defaults) == choice)
        ListDetailChoice().save(list, to: defaults)
        #expect(defaults.data(forKey: ListDetailChoice.key(list)) == nil)
    }
}
