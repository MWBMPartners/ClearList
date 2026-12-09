//
//  TypedAmountTests.swift
//  ClearlistTests
//
//  An amount typed with an item's name (F3, docs/plans/designs/F3-fewer-taps-everywhere.md §1). Android:
//  `core/features-logic` `TypedAmountTest` (same names, same answers).
//

import Foundation
import Testing
@testable import Clearlist

private func typed(_ name: String, _ quantity: Double, _ unit: String = "each") -> TypedAmount.Typed {
    TypedAmount.Typed(name: name, quantity: quantity, unit: unit)
}

@Suite struct TypedAmountTests {
    @Test func aCountFirstIsTheQuantity() {
        #expect(TypedAmount.parse("2 milk") == typed("milk", 2))
        #expect(TypedAmount.parse("12 Eggs") == typed("Eggs", 12))
        #expect(TypedAmount.parse("2x milk") == typed("milk", 2))
        #expect(TypedAmount.parse("2 x milk") == typed("milk", 2))
        #expect(TypedAmount.parse("2× milk") == typed("milk", 2))
        #expect(TypedAmount.parse("2 X milk") == typed("milk", 2))
    }

    @Test func aUnitJoinedOrSpaced() {
        #expect(TypedAmount.parse("500g mince") == typed("mince", 500, "g"))
        #expect(TypedAmount.parse("500 g mince") == typed("mince", 500, "g"))
        #expect(TypedAmount.parse("500g of mince") == typed("mince", 500, "g"))
        #expect(TypedAmount.parse("1.5kg potatoes") == typed("potatoes", 1.5, "kg"))
        #expect(TypedAmount.parse("1,5 KG potatoes") == typed("potatoes", 1.5, "kg"))
        #expect(TypedAmount.parse("2 L milk") == typed("milk", 2, "L"))
        #expect(TypedAmount.parse("2l milk") == typed("milk", 2, "L"))
        #expect(TypedAmount.parse("250ml cream") == typed("cream", 250, "ml"))
        #expect(TypedAmount.parse("2 lbs beef") == typed("beef", 2, "lb"))
        #expect(TypedAmount.parse("8 oz cheddar") == typed("cheddar", 8, "oz"))
        #expect(TypedAmount.parse("2 packs crisps") == typed("crisps", 2, "pack"))
        #expect(TypedAmount.parse("2 bunches of coriander") == typed("coriander", 2, "bunch"))
        #expect(TypedAmount.parse("1 dozen eggs") == typed("eggs", 1, "dozen"))
        #expect(TypedAmount.parse("0.25 kilos cheese") == typed("cheese", 0.25, "kg"))
    }

    @Test func aCountLastAfterAnX() {
        #expect(TypedAmount.parse("milk x2") == typed("milk", 2))
        #expect(TypedAmount.parse("Oat milk X 2") == typed("Oat milk", 2))
        #expect(TypedAmount.parse("eggs ×12") == typed("eggs", 12))
    }

    @Test func theNameKeepsItsWordsAndCase() {
        #expect(TypedAmount.parse("  3   Tins of chopped tomatoes ") == typed("Tins of chopped tomatoes", 3))
        #expect(TypedAmount.parse("2 Café crème") == typed("Café crème", 2))
    }

    @Test func textThatIsNotAnAmountStaysTheName() {
        let texts = [
            "", "milk", "2", "2 kg", "2 x", "1 of", "x2", "2 7",
            "2% milk", "7up", "1st aid kit", "100s and 1000s", "10:30 dentist", "4x4 tyres",
            "Toy Story 2", "Malcolm X", "Size 2", "iPhone x",
            "0 milk", "100 balloons", "1,000g flour", "12345g flour", "2.5 milk", "1.5 dozen eggs", "2.555 kg rice",
            "2️⃣ milk", "٢ milk",
        ]
        for text in texts {
            #expect(TypedAmount.parse(text) == nil, "\(text)")
        }
    }

    @Test func theLimits() {
        #expect(TypedAmount.parse("99 pegs") == typed("pegs", 99))
        #expect(TypedAmount.parse("100 pegs") == nil)
        #expect(TypedAmount.parse("9999g flour") == typed("flour", 9999, "g"))
        #expect(TypedAmount.parse("10000g flour") == nil)
        #expect(TypedAmount.parse("pegs x99") == typed("pegs", 99))
        #expect(TypedAmount.parse("pegs x100") == nil)
        #expect(TypedAmount.parse("pegs x0") == nil)
    }

    @Test func toDoListsKeepTheNumberInTheName() {
        #expect(!TypedAmount.applies(to: .todo))
        for type in [ListType.grocery, .packing, .gift, .general] {
            #expect(TypedAmount.applies(to: type), "\(type.rawValue)")
        }
    }
}
