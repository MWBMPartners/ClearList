//
//  ProjectLogicCheck.swift
//  scripts/check-projects.sh compiles this with the project summary and runs it on macOS, with no simulator: every case in
//  `ClearlistTests/ProjectVectors.json`.
//

import Foundation

@main
struct ProjectLogicCheck {
    static func main() {
        let arguments = CommandLine.arguments
        guard arguments.count > 1, let data = FileManager.default.contents(atPath: arguments[1]) else {
            print("usage: project-logic-check <ProjectVectors.json>")
            exit(2)
        }
        let result = ProjectVectorRunner.run(data)
        for failure in result.failures { print("FAIL \(failure)") }
        guard result.failures.isEmpty else {
            print("project-logic: \(result.failures.count) failure(s)")
            exit(1)
        }
        print("project-logic: \(result.checked) vector cases passed")
    }
}
