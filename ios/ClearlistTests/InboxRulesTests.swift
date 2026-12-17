//
//  InboxRulesTests.swift
//  ClearlistTests
//
//  Learned Rules on the device (S2-02): how a rule is read, the words and buttons for each state, the note on a row a
//  rule filed, "Always do this", and the six RPC calls the Learned Rules screen makes, against a fake server.
//

import Foundation
import Testing
@testable import Clearlist

@MainActor
private final class RulesFakeTransport: InboxTransport {
    private(set) var calls: [(name: String, body: [String: Any])] = []
    var answers: [String: (status: Int, body: String)] = [:]

    func rpc(_ name: String, _ body: [String: Any]) async throws -> (status: Int, data: Data) {
        calls.append((name, body))
        let answer = answers[name] ?? (200, "{}")
        return (answer.status, Data(answer.body.utf8))
    }

    func bodies(_ name: String) -> [[String: Any]] { calls.filter { $0.name == name }.map(\.body) }
    var names: [String] { calls.map(\.name) }
}

@MainActor
@Suite struct InboxRulesTests {
    private let ruleID = UUID(uuidString: "aaaaaaaa-0000-4000-8000-000000000001")!

    private func ruleJSON(id: UUID? = nil, origin: String = "explicit", state: String = "active", version: Int = 1, outcome: String = "file",
                          label: String = "Tesco", domain: String = "receipt", fields: String = "{}") -> String {
        """
        {"id":"\(id ?? ruleID)","origin":"\(origin)","domain":"\(domain)","signal":"merchant","value_key":"tesco","label":"\(label)",
         "outcome":"\(outcome)","fields":\(fields),"min_evidence":5,"support":5,"against":0,"expires_at":"2027-06-18T00:00:00Z",
         "disabled_at":null,"last_used_at":null,"version":\(version),"state":"\(state)","needed":0,
         "explanation":"You said to always file receipts from \(label)."}
        """
    }

    private func model(_ server: RulesFakeTransport) -> InboxRulesModel { InboxRulesModel(api: InboxRulesAPI(transport: server)) }

    private func rule(state: String = "active", version: Int = 3, domain: String = "receipt") -> InboxRule {
        InboxRule(id: ruleID, domain: domain, label: "Tesco", version: version, state: state)
    }

    // MARK: Reading

    @Test func aRuleIsReadWithItsStateExplanationAndTarget() throws {
        let data = Data(ruleJSON(origin: "learned", state: "suggested", label: "youtube.com", domain: "link", fields: "{\"list_hint\":\"Watch later\"}").utf8)
        let rule = try JSONDecoder().decode(InboxRule.self, from: data)
        #expect(rule.id == ruleID)
        #expect(rule.state == "suggested")
        #expect(rule.listHint == "Watch later")
        #expect(InboxRulesText.target(rule) == "File in “Watch later”")
        #expect(InboxRulesText.scope(rule) == "Links from youtube.com")
        #expect(rule.explanation.contains("youtube.com"))
    }

    @Test func aMissingFieldReadsAsASafeDefaultAndNeverActive() throws {
        let rule = try JSONDecoder().decode(InboxRule.self, from: Data("{\"id\":\"\(ruleID)\"}".utf8))
        #expect(rule.state == "suggested", "an unknown rule is only a suggestion")
        #expect(rule.outcome == "file")
        #expect(rule.version == 1)
    }

    // MARK: Words and buttons

    @Test func everyStateHasAWordAndTheRightButtons() {
        #expect(InboxRulesText.stateLabel("suggested") == "Suggested")
        #expect(InboxRulesText.stateLabel("active") == "Active")
        #expect(InboxRulesText.stateLabel("conflict") == "Paused")
        #expect(InboxRulesText.stateLabel("disabled") == "Paused")
        #expect(InboxRulesText.stateLabel("expired") == "Expired")
        #expect(InboxRulesText.actions(for: "active") == [.edit, .pause, .reset])
        #expect(InboxRulesText.actions(for: "suggested") == [.use, .edit, .reset])
        #expect(InboxRulesText.actions(for: "disabled") == [.resume, .reset])
        #expect(InboxRulesText.actions(for: "expired") == [.use, .reset])
        for state in ["active", "suggested", "conflict", "expired", "disabled"] {
            #expect(InboxRulesText.actions(for: state).last == .reset, "reset is always the last button")
        }
        #expect(InboxRulesText.title(.edit) == "Edit…", "it opens a sheet")
    }

    @Test func aDismissingRuleOnlySuggestsAndNeverReadsAsFiling() {
        let rule = InboxRule(label: "Tesco", outcome: "dismiss")
        #expect(InboxRulesText.target(rule) == "Suggest Dismissing")
    }

    // MARK: Rows

    private func action(state: String = "applied", match: InboxJSON? = nil, kind: String = "receipt.create", payload: InboxJSON = [:]) -> InboxActionRow {
        InboxActionRow(id: UUID(), importID: UUID(), ordinal: 0, kind: kind, payload: payload, match: match, state: state, version: 2)
    }

    @Test func aRowFiledByARuleSaysSoAndOneOnlyHeldBackShowsTheExplanation() {
        let filed = action(match: ["rule": ["automated": true, "applied": true, "explanation": "Always file receipts from Tesco."]])
        #expect(InboxRulesText.ruleNote(filed) == "Filed by your rule: Always file receipts from Tesco.")
        let held = action(state: "proposed", match: ["rule": ["automated": false, "applied": true, "explanation": "Nothing is dismissed for you."]])
        #expect(InboxRulesText.ruleNote(held) == "Nothing is dismissed for you.")
        #expect(InboxRulesText.ruleNote(action()) == nil, "no rule, no line")
        #expect(InboxRulesText.ruleNote(action(match: ["rule": ["explanation": ""]])) == nil)
    }

    @Test func alwaysDoThisIsOfferedOnlyOnAConfirmedItemNoRuleDecided() {
        #expect(InboxRulesText.canOfferAlways(action()))
        #expect(!InboxRulesText.canOfferAlways(action(state: "proposed")))
        #expect(!InboxRulesText.canOfferAlways(action(state: "undone")))
        #expect(!InboxRulesText.canOfferAlways(action(match: ["rule": ["applied": true, "explanation": "x"]])))
        #expect(InboxRulesText.canOfferAlways(action(match: ["rule": ["applied": false, "explanation": "x"]])), "a suggestion is not a rule")
    }

    @Test func aLinkRulesRemembersTheListItWasFiledInAndNothingElseDoes() {
        let link = action(kind: "list.add_link", payload: ["url": "https://example.com/a", "list_hint": "Reading"])
        #expect(InboxRulesText.fieldsFor(link)["list_hint"] as? String == "Reading")
        #expect(InboxRulesText.fieldsFor(action(kind: "list.add_link", payload: ["url": "https://example.com/a"])).isEmpty)
        #expect(InboxRulesText.fieldsFor(action(payload: ["list_hint": "Reading"])).isEmpty, "only a link has a list")
    }

    // MARK: The RPC wiring

    @Test func theScreenLoadsTheRulesAndWhetherAutomationIsOn() async {
        let server = RulesFakeTransport()
        let boots = ruleJSON(id: UUID(), state: "suggested", label: "Boots")
        server.answers["inbox_rules"] = (200, "{\"automation\":true,\"rules\":[\(ruleJSON()),\(boots)]}")
        let m = model(server)
        await m.load()
        #expect(server.names == ["inbox_rules"])
        #expect(m.isLoaded && m.automation)
        #expect(m.rules.map(\.label) == ["Tesco", "Boots"])
        #expect(m.message == nil)
    }

    @Test func aFailedLoadSaysSoAndKeepsWhatWasThere() async {
        let server = RulesFakeTransport()
        server.answers["inbox_rules"] = (200, "{\"rules\":[\(ruleJSON())]}")
        let m = model(server)
        await m.load()
        server.answers["inbox_rules"] = (503, "{}")
        await m.load()
        #expect(m.rules.count == 1)
        #expect(m.message == InboxRulesText.message(for: .server(status: 503)))
    }

    @Test func usingARuleSendsTheVersionSeenAndAnEmptyChangeThenShowsTheServersAnswer() async {
        let server = RulesFakeTransport()
        server.answers["inbox_rules"] = (200, "{\"rules\":[\(ruleJSON(origin: "learned", state: "suggested", version: 3))]}")
        let m = model(server)
        await m.load()
        server.answers["inbox_rule_edit"] = (200, "{\"rule\":\(ruleJSON(state: "active", version: 4))}")
        await m.use(m.rules[0])
        let body = server.bodies("inbox_rule_edit")[0]
        #expect(body["p_rule"] as? String == ruleID.uuidString.lowercased())
        #expect(body["p_version"] as? Int == 3)
        #expect((body["p_changes"] as? [String: Any])?.isEmpty == true)
        #expect(m.rules[0].state == "active" && m.rules[0].version == 4 && m.rules[0].origin == "explicit")
    }

    @Test func editingSendsTheOutcomeAndOnlyALinksListName() async {
        let server = RulesFakeTransport()
        server.answers["inbox_rule_edit"] = (200, "{\"rule\":\(ruleJSON())}")
        let m = model(server)
        await m.edit(rule(domain: "link"), outcome: "file", listHint: "  Reading ")
        await m.edit(rule(domain: "receipt"), outcome: "file", listHint: "Reading")
        await m.edit(rule(domain: "link"), outcome: "dismiss", listHint: "Reading")
        let sent = server.bodies("inbox_rule_edit").map { $0["p_changes"] as? [String: Any] ?? [:] }
        #expect((sent[0]["fields"] as? [String: Any])?["list_hint"] as? String == "Reading")
        #expect(sent[0]["outcome"] as? String == "file")
        #expect((sent[1]["fields"] as? [String: Any])?.isEmpty == true, "a receipt has no list")
        #expect(sent[2]["outcome"] as? String == "dismiss" && (sent[2]["fields"] as? [String: Any])?.isEmpty == true, "a dismissal has no fields")
    }

    @Test func pauseAndResumeUseTheDisableCall() async {
        let server = RulesFakeTransport()
        server.answers["inbox_rule_disable"] = (200, "{\"rule\":\(ruleJSON(state: "disabled"))}")
        let m = model(server)
        await m.pause(rule())
        await m.resume(rule(state: "disabled"))
        let sent = server.bodies("inbox_rule_disable")
        #expect(sent.map { $0["p_disabled"] as? Bool } == [true, false])
        #expect(sent.allSatisfy { $0["p_version"] as? Int == 3 })
    }

    @Test func resettingOneRuleRemovesItEvenWhenTheServerSaysItIsAlreadyGone() async {
        let server = RulesFakeTransport()
        server.answers["inbox_rules"] = (200, "{\"rules\":[\(ruleJSON())]}")
        let m = model(server)
        await m.load()
        server.answers["inbox_rule_reset"] = (404, "{\"hint\":\"not_found\"}")
        await m.reset(m.rules[0])
        #expect(m.rules.isEmpty)
        #expect(m.message == nil, "a repeat is done, not an error")
        #expect(server.bodies("inbox_rule_reset")[0]["p_version"] as? Int == 1)
    }

    @Test func resetAllClearsEveryRuleThroughOneCall() async {
        let server = RulesFakeTransport()
        server.answers["inbox_rules"] = (200, "{\"rules\":[\(ruleJSON()),\(ruleJSON(id: UUID(), label: "Boots"))]}")
        let m = model(server)
        await m.load()
        await m.resetAll()
        #expect(server.names.last == "inbox_rules_reset")
        #expect(m.rules.isEmpty)
    }

    @Test func aStaleRuleIsReloadedAndSaysSo() async {
        let server = RulesFakeTransport()
        server.answers["inbox_rule_disable"] = (409, "{\"hint\":\"stale_version\",\"details\":\"{\\\"version\\\":5,\\\"state\\\":\\\"active\\\"}\"}")
        server.answers["inbox_rules"] = (200, "{\"rules\":[\(ruleJSON(version: 5))]}")
        let m = model(server)
        await m.pause(rule())
        #expect(server.names == ["inbox_rule_disable", "inbox_rules"], "it fetches again, never retries blind")
        #expect(m.rules.first?.version == 5)
    }

    @Test func alwaysDoThisSendsTheActionTheOutcomeAndTheListName() async throws {
        let server = RulesFakeTransport()
        server.answers["inbox_rule_from_action"] = (200, "{\"rule\":\(ruleJSON())}")
        let api = InboxRulesAPI(transport: server)
        let id = UUID()
        let made = try await api.fromAction(id, fields: ["list_hint": "Reading"])
        #expect(made.id == ruleID)
        let body = server.bodies("inbox_rule_from_action")[0]
        #expect(body["p_action"] as? String == id.uuidString.lowercased())
        #expect(body["p_outcome"] as? String == "file")
        #expect((body["p_fields"] as? [String: Any])?["list_hint"] as? String == "Reading")
    }

    @Test func aRefusalReadsAsAPlainSentence() {
        #expect(InboxRulesText.message(for: .refused(.unknown, details: nil)) == "ClearList can't make a rule from this item.")
        #expect(InboxRulesText.message(for: .refused(.staleVersion, details: nil)).contains("another device"))
        #expect(InboxRulesText.message(for: .offline).contains("Check your connection"))
    }
}
