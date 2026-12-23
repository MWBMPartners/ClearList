//
//  StayLogicCheck.swift
//  ClearList
//
//  Every case in ClearlistTests/StayVectors.json and BookingShapeVectors.json through the Swift engines
//  (ios/scripts/check-stay.sh). A case's `expected` names what must hold: an object lists only the keys it checks
//  (`null`: the key is absent), an array gives every element in order.
//

import Foundation

@main
struct StayLogicCheck {
    static func main() throws {
        let arguments = CommandLine.arguments
        var failures: [String] = []
        let stay = try runCases(vectorCases(arguments[1]), StayInput.self, StayPlanner.plan, into: &failures)
        let shape = try runCases(vectorCases(arguments[2]), ShapeInput.self, BookingShape.classify, into: &failures)
        guard failures.isEmpty else {
            failures.forEach { print($0) }
            print("\(failures.count) differences")
            exit(1)
        }
        print("stay planner: \(stay) cases passed; booking shape: \(shape) cases passed")
    }
}
