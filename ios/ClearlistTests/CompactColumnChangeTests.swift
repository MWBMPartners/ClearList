import Testing
@testable import Clearlist

/// Back on a narrow Home: leaving the list closes it, popping a screen pushed inside it (a trip's stop) does not.
struct CompactColumnChangeTests {
    @Test func backFromTheListRootClosesTheList() {
        #expect(CompactColumnChange.reaching(sidebar: true, sideBySide: false, pushedDepth: 0) == .closeList)
    }

    @Test func backFromAPushedScreenKeepsTheList() {
        #expect(CompactColumnChange.reaching(sidebar: true, sideBySide: false, pushedDepth: 1) == .keepDetail)
        #expect(CompactColumnChange.reaching(sidebar: true, sideBySide: false, pushedDepth: 3) == .keepDetail)
    }

    @Test func sideBySideNeverCloses() {
        #expect(CompactColumnChange.reaching(sidebar: true, sideBySide: true, pushedDepth: 0) == .ignore)
        #expect(CompactColumnChange.reaching(sidebar: true, sideBySide: true, pushedDepth: 2) == .ignore)
    }

    @Test func reachingTheDetailChangesNothing() {
        #expect(CompactColumnChange.reaching(sidebar: false, sideBySide: false, pushedDepth: 0) == .ignore)
    }
}
