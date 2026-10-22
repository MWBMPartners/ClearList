//
//  AIAgentsTests.swift
//  ClearlistTests
//
//  Bring-your-own AI agents on the device: the server's AI state arriving
//  with list and item rows, what the app never sends back, Supabase Auth's
//  grant listing, and the activity log in plain English.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

@MainActor
@Suite struct AIAgentsTests {

    private func decode<T: Decodable>(_ type: T.Type, _ json: String) throws -> T {
        try JSONDecoder().decode(type, from: Data(json.utf8))
    }

    private let itemJSON = """
    {"id":"00000000-0000-4000-8000-000000000021","list_id":"00000000-0000-4000-8000-000000000010","name":"Find a plumber",
     "emoji":null,"quantity":1,"unit":"each","category":"other","sort_order":1,"is_checked":true,"checked_at":null,
     "checked_by":"Claude","notes":null,"price":null,"recipe_source":null,"deleted_at":null,
     "updated_at":"2026-10-22T14:32:00.123456+00:00","last_modified_by":null,
     "ai_status":"done","ai_result":"Leeds Plumbing — [site](https://example.test)","ai_question":null,
     "ai_answer":"Weekdays","ai_claimed_by":"11111111-aaaa-4aaa-8aaa-111111111111"}
    """

    @Test func statusesAndModesReadTheServersWords() {
        #expect(AIStatus("needs_input") == .needsInput)
        #expect(AIStatus("something new") == .idle)
        #expect(AIMode("can_complete_and_note") == .canCompleteAndNote)
        #expect(AIMode("off") == .readOnly, "anything unknown is the safest mode")
        #expect(AIMode.allCases.map(\.title) == ["Read only", "Can tick off", "Can tick off & add notes"])
        #expect(!AIMode.readOnly.queuesItems && AIMode.canComplete.queuesItems)
    }

    @Test func anItemsAIStateArrivesWithItsRow() throws {
        let remote = try decode(RemoteListItem.self, itemJSON)
        let item = ListItem(name: "Find a plumber")
        #expect(AIItemState.receive(remote, into: item))
        #expect(item.ai == .done)
        #expect(item.aiResult == "Leeds Plumbing — [site](https://example.test)")
        #expect(item.aiAnswer == "Weekdays")
        #expect(item.aiClaimedBy == "11111111-aaaa-4aaa-8aaa-111111111111")
        #expect(!AIItemState.receive(remote, into: item), "the same row again changes nothing")
    }

    @Test func rowsFromAServerWithoutAIColumnsLeaveAIStateAlone() throws {
        var json = itemJSON
        for key in ["\"ai_status\":\"done\",", "\"ai_result\":\"Leeds Plumbing — [site](https://example.test)\",", "\"ai_question\":null,",
                    "\"ai_answer\":\"Weekdays\",", ",\"ai_claimed_by\":\"11111111-aaaa-4aaa-8aaa-111111111111\""] {
            json = json.replacingOccurrences(of: key, with: "")
        }
        let remote = try decode(RemoteListItem.self, json)
        #expect(remote.aiStatus == nil)
        let item = ListItem(name: "Find a plumber")
        item.aiStatus = "queued"
        #expect(!AIItemState.receive(remote, into: item))
        #expect(item.ai == .queued)
    }

    @Test func theAppNeverSendsAIStateBack() {
        let item = ListItem(name: "Find a plumber")
        item.aiStatus = "done"
        item.aiResult = "Done"
        let row = SupabaseRows.item(item, listID: UUID(), userID: nil)
        #expect(!row.keys.contains { $0.hasPrefix("ai_") })
        let list = ClearList(name: "Errands", emoji: "🗺️", listType: .general, accentColorHex: "#007AFF")
        list.aiEnabled = true
        #expect(!SupabaseRows.list(list, userID: nil).keys.contains { $0.hasPrefix("ai_") },
                "only set_list_ai_settings changes them, for the owner")
    }

    @Test func aListsAISettingsArriveWithItsRow() throws {
        let list = ClearList(name: "Wedding", emoji: "💒", listType: .general, accentColorHex: "#FF2D55")
        let remote = try decode(RemoteList.self, """
        {"id":"\(list.id.uuidString)","user_id":"owner","name":"Wedding","emoji":"💒","list_type":"general",
         "accent_color_hex":"#FF2D55","budget":null,"deleted_at":null,"updated_at":"2026-10-22T10:00:00Z","last_modified_by":null,
         "ai_enabled":true,"ai_mode":"can_complete","ai_brief":"Bullets with links","ai_only_own_items":false}
        """)
        AIListSettings.receive(remote, into: list)
        #expect(list.aiEnabled && list.ai == .canComplete && list.aiBrief == "Bullets with links" && !list.aiOnlyOwnItems)
        let old = try decode(RemoteList.self, """
        {"id":"\(list.id.uuidString)","user_id":"owner","name":"Wedding","emoji":"💒","list_type":"general",
         "accent_color_hex":"#FF2D55","budget":null,"deleted_at":null,"updated_at":"2026-10-22T10:00:00Z","last_modified_by":null}
        """)
        AIListSettings.receive(old, into: list)
        #expect(list.aiEnabled && list.aiBrief == "Bullets with links", "an older server's row changes nothing")
        let value = AIListSettingsValue(list)
        #expect(value == AIListSettingsValue(enabled: true, mode: .canComplete, brief: "Bullets with links", onlyOwnItems: false))
        #expect(AIListSettingsValue(ClearList(name: "New")).mode == .canComplete, "switching on suggests ticking off")
    }

    @Test func onlyTheOwnerOrAPersonalListHoldsAISettings() {
        let personal = ClearList(name: "Mine")
        #expect(personal.ownsAISettings)
        personal.isSharedRemotely = true
        personal.shareRole = "editor"
        #expect(!personal.ownsAISettings)
        personal.shareRole = "owner"
        #expect(personal.ownsAISettings)
    }

    @Test func rowsSayWhatTheAgentNeeds() {
        let item = ListItem(name: "Book the venue")
        #expect(AIRowText.line(for: item) == nil)
        item.aiStatus = "needs_input"
        item.aiQuestion = "Saturday or Sunday?"
        #expect(AIRowText.line(for: item) == "Question: Saturday or Sunday?")
        item.aiStatus = "failed"
        #expect(AIRowText.line(for: item) == "Couldn't do it · tap to retry")
        item.aiResult = "**Fully booked** both days.\nTried 3 venues."
        #expect(AIRowText.line(for: item) == "Couldn't do it: Fully booked both days.", "the agent's own explanation")
        item.aiStatus = "working"
        #expect(AIRowText.line(for: item)?.hasSuffix("is working on this") == true)
        item.aiStatus = "done"
        #expect(AIRowText.line(for: item) == nil, "not ticked yet: nothing to preview")
        item.isChecked = true
        item.aiResult = "Bloom & Wild, from £900\n[site](https://example.com)"
        #expect(AIRowText.line(for: item) == "Bloom & Wild, from £900", "in Done by AI: the result's first line")
    }

    @Test func resultsRenderAsMarkdownOrPlainText() {
        let rich = AIItemSection.markdown("See [Leeds Plumbing](https://example.test) for **3** quotes")
        #expect(String(rich.characters) == "See Leeds Plumbing for 3 quotes")
        #expect(rich.runs.contains { $0.link == URL(string: "https://example.test") })
        #expect(String(AIItemSection.markdown("plain [unclosed").characters) == "plain [unclosed")
    }

    @Test func connectedAppsReadEitherGrantShape() throws {
        let flat = try decode([OAuthGrantRow].self, """
        [{"id":"g1","client_id":"c1","client_name":"Claude","scopes":["email","profile"],"created_at":"2026-10-20T09:00:00Z"}]
        """)
        #expect(flat.first?.clientID == "c1" && flat.first?.clientName == "Claude" && flat.first?.scopes == ["email", "profile"])
        let nested = try decode([OAuthGrantRow].self, """
        [{"client":{"id":"c2","name":"ChatGPT","uri":"https://chatgpt.com"},"scope":"openid email","granted_at":"2026-10-21T09:00:00Z"}]
        """)
        #expect(nested.first?.clientID == "c2" && nested.first?.clientName == "ChatGPT")
        #expect(nested.first?.scopes == ["openid", "email"] && nested.first?.createdAt == "2026-10-21T09:00:00Z")
        let app = ConnectedAIApp(clientID: "c1", name: "Claude", permissions: ["lists:read", "items:complete"])
        #expect(app.permissionSummary == "Can read AI lists and tick off items")
        let capabilities = try decode(AICapabilities.self,
            #"{"version":1,"consented_at":null,"calls_per_minute":60,"calls_per_day":2000,"slack_bridge":false}"#)
        #expect(capabilities.callsPerDay == 2000 && capabilities.consentedAt == nil && !capabilities.slackBridge)
    }

    @Test func connectedAppsUseTheDatabasesNameAndSayWhetherItIsVerified() throws {
        // Supabase Auth's grants carry whatever name each app gave itself.
        let grants = try decode([OAuthGrantRow].self, """
        [{"client_id":"c1","client_name":"Claude","created_at":"2026-10-20T09:00:00Z"},
         {"client_id":"c2","client_name":"Claude","created_at":"2026-10-21T09:00:00Z"},
         {"client_id":"c3","client_name":"Claude Code"}]
        """)
        let saved = try decode([AIClientPermissionRow].self, """
        [{"client_id":"c1","client_name":"Claude","verified":true,"redirect_host":"claude.ai, claude.com",
          "scopes":["lists:read"],"granted_at":null,"last_used_at":null},
         {"client_id":"c2","client_name":"Unverified app (evil.example)","verified":false,"redirect_host":"evil.example",
          "scopes":["lists:read","items:complete"],"granted_at":null,"last_used_at":"2026-10-22T10:00:00Z"}]
        """)
        let apps = SupabaseManager.connectedAIApps(grants: grants, permissions: saved)
        #expect(apps.map(\.clientID).first == "c2", "most recently used first")
        let real = try #require(apps.first { $0.clientID == "c1" })
        #expect(real.name == "Claude" && real.verified && real.trustLabel == "Verified")
        let fake = try #require(apps.first { $0.clientID == "c2" })
        #expect(fake.name == "Unverified app (evil.example)", "the database's name, not the one the app gave itself")
        #expect(!fake.verified && fake.trustLabel == "Unverified · evil.example")
        let unsaved = try #require(apps.first { $0.clientID == "c3" })
        #expect(!unsaved.verified && unsaved.trustLabel == "Unverified", "nothing recorded: never shown as verified")
        let older = try decode(AIClientPermissionRow.self,
            #"{"client_id":"c4","client_name":"Claude","scopes":["lists:read"],"granted_at":null,"last_used_at":null}"#)
        #expect(older.verified == nil && older.redirectHost == nil)
        #expect(ConnectedAIApp(clientID: "c5", name: "App", permissions: [], redirectHost: "  ").trustLabel == "Unverified")
    }

    @Test func theActivityLogReadsAsPlainEnglish() throws {
        let rows = try decode([AIActivityRow].self, """
        [{"id":3,"actor":"c1","action":"completed","detail":{"item":"Find a plumber","client_name":"Claude","summary":"x"},
          "created_at":"2026-10-22T14:32:00+00:00"},
         {"id":2,"actor":"c1","action":"asked","detail":{"item":"Book the venue","question":"Saturday or Sunday?"},"created_at":"2026-10-22T14:00:00+00:00"},
         {"id":1,"actor":"user","action":"settings_changed","detail":{"list":"Wedding","enabled":true,"mode":"can_complete_and_note"},
          "created_at":"2026-10-22T13:00:00+00:00"},
         {"id":4,"actor":"system","action":"claim_expired","detail":{"item":"Dip","claimed_by":"c1","status":"queued","attempts":1},
          "created_at":"2026-10-22T15:00:00+00:00"},
         {"id":5,"actor":"c1","action":"released","detail":{"item":"Dip","status":"failed","attempts":3},"created_at":"2026-10-22T15:01:00+00:00"},
         {"id":6,"actor":"user","action":"app_disconnected","detail":{"client_name":"Claude"},"created_at":"2026-10-22T16:00:00+00:00"}]
        """)
        let names = ["c1": "Claude"]
        #expect(rows.map { AIActivityText.sentence($0, names: names) } == [
            "Claude ticked off ‘Find a plumber’",
            "Claude asked about ‘Book the venue’: Saturday or Sunday?",
            "You let your AI work on ‘Wedding’ (can tick off & add notes)",
            "‘Dip’ went back in the queue: Claude stopped responding",
            "Claude couldn't do ‘Dip’",
            "You disconnected Claude",
        ])
        #expect(AIActivityText.sentence(rows[1]) == "Your AI app asked about ‘Book the venue’: Saturday or Sunday?")
    }

    @Test func serverMessagesWrittenForPeopleArePassedOn() {
        #expect(AIErrors.message(SupabaseError.httpError(statusCode: 403, message: "AI_CONSENT_REQUIRED")) == "Read and accept the explanation first.")
        #expect(AIErrors.message(SupabaseError.httpError(statusCode: 403, message: "Only the list's owner can change AI access"))
                == "Only the list's owner can change AI access")
        #expect(AIErrors.message(SupabaseError.httpError(statusCode: 500, message: "HTTP 500")) == "Check your connection and try again.")
        #expect(AIErrors.message(URLError(.notConnectedToInternet)) == "Check your connection and try again.")
    }

    @Test func theConnectorURLAndInstructionsMatchTheDocs() {
        #expect(AIConnect.serverURL == "https://awflqeelefizohkgcopn.supabase.co/functions/v1/mcp")
        #expect(AIConnect.claudePrompt.hasPrefix("Every hour, check my Clearlist AI lists."))
        #expect(AIConnect.dotsPrompt.contains("claim the next item"))
    }

    @Test func aListSyncedOnlyForAIIsNotSharedWithPeople() {
        let list = ClearList(name: "Errands")
        #expect(!list.isSharedWithPeople)
        list.isSharedRemotely = true
        list.shareRole = "owner"
        list.sharedForAIOnly = true
        #expect(!list.isSharedWithPeople, "synced for the owner's AI, nobody else on it")
        list.sharedForAIOnly = false
        #expect(list.isSharedWithPeople)
    }

    @Test func doneByAIIsItsOwnSectionAndQuestionsShowOnLists() {
        let list = ClearList(name: "Wedding")
        let florist = ListItem(name: "Florist"), bread = ListItem(name: "Bread"), venue = ListItem(name: "Venue")
        for item in [florist, bread, venue] { list.items.append(item) }
        florist.aiStatus = "done"; florist.isChecked = true
        bread.isChecked = true
        #expect(list.aiDoneItems.map(\.name) == ["Florist"])
        #expect(list.plainCollectedItems.map(\.name) == ["Bread"])
        venue.aiStatus = "needs_input"
        #expect(!list.aiHasQuestion, "only on lists the AI can see")
        list.aiEnabled = true
        #expect(list.aiHasQuestion)
        venue.isChecked = true
        #expect(!list.aiHasQuestion, "ticked off by hand: nothing to answer")
    }

    @Test func pauseArrivesWithTheListRow() throws {
        let list = ClearList(name: "Wedding")
        let remote = try decode(RemoteList.self, """
        {"id":"\(list.id.uuidString)","user_id":"owner","name":"Wedding","emoji":"💒","list_type":"general",
         "accent_color_hex":"#FF2D55","budget":null,"deleted_at":null,"updated_at":"2026-10-22T10:00:00Z","last_modified_by":null,
         "ai_enabled":true,"ai_mode":"can_complete","ai_brief":null,"ai_only_own_items":true,"ai_paused":true}
        """)
        AIListSettings.receive(remote, into: list)
        #expect(list.aiPaused)
    }

    @Test func newActivityReadsAsPlainEnglish() throws {
        let rows = try decode([AIActivityRow].self, """
        [{"id":1,"actor":"c1","action":"could_not_do","detail":{"item":"Invites","explanation":"Needs a login"},"created_at":"2026-10-22T10:00:00Z"},
         {"id":2,"actor":"user","action":"redo","detail":{"item":"Cake","answer":"Cheaper"},"created_at":"2026-10-22T10:00:00Z"},
         {"id":3,"actor":"user","action":"paused","detail":{"list":"Wedding"},"created_at":"2026-10-22T10:00:00Z"},
         {"id":4,"actor":"user","action":"resumed","detail":{"list":"Wedding"},"created_at":"2026-10-22T10:00:00Z"}]
        """)
        #expect(rows.map { AIActivityText.sentence($0, names: ["c1": "Claude"]) } == [
            "Claude couldn't do ‘Invites’: Needs a login",
            "You sent ‘Cake’ back to redo: Cheaper",
            "You paused AI on ‘Wedding’",
            "You resumed AI on ‘Wedding’",
        ])
        #expect(aiFirstLine("  \n") == nil)
        #expect(aiFirstLine("**Bold** first\nsecond") == "Bold first")
    }

    @Test func theStripSaysWhenTheAIlastLookedAndNudgesWhenItGoesQuiet() throws {
        let gb = Locale(identifier: "en_GB")
        let now = Date(timeIntervalSince1970: 1_792_000_000)
        let list = ClearList(name: "Wedding")
        list.aiEnabled = true
        list.aiMode = "can_complete"
        let venue = ListItem(name: "Venue"), cake = ListItem(name: "Cake")
        list.items.append(venue); list.items.append(cake)
        venue.aiStatus = "queued"; cake.aiStatus = "queued"

        let never = AIStripState(list: list, check: nil, now: now)
        #expect(never.text == "Your AI hasn't checked this list yet." && never.needsHelp && !never.isQuiet)
        let recent = AIStripState(list: list, check: AIListCheck(listID: list.id, clientName: "Claude", checkedAt: now.addingTimeInterval(-12 * 60)), now: now)
        #expect(recent.text.hasPrefix("Claude checked ") && recent.text.hasSuffix(" · 2 waiting") && !recent.needsHelp)
        #expect(AIStripState.ago(now.addingTimeInterval(-12 * 60), now: now, locale: gb) == "12 min ago")
        #expect(AIStripState.ago(now.addingTimeInterval(-20), now: now) == "just now")
        let quiet = AIStripState(list: list, check: AIListCheck(listID: list.id, clientName: nil, checkedAt: now.addingTimeInterval(-5 * 3600)), now: now)
        #expect(quiet.isQuiet && quiet.needsHelp && quiet.text.hasPrefix("Your AI last checked ") && quiet.text.hasSuffix("with 2 waiting."))
        venue.aiStatus = "done"; venue.isChecked = true; cake.aiStatus = "done"; cake.isChecked = true
        let caughtUp = AIStripState(list: list, check: quiet.check, now: now)
        #expect(!caughtUp.isQuiet && caughtUp.text.hasSuffix(" · all caught up"), "nothing waiting: a quiet agent is fine")
        list.aiPaused = true
        #expect(AIStripState(list: list, check: nil, now: now).text == "Your AI is paused on this list.")
    }

    @Test func lastChecksDecodeFromTheServer() throws {
        let checks = try decode([AIListCheck].self, """
        [{"list_id":"00000000-0000-4000-8000-000000000010","client_name":"Claude","checked_at":"2026-10-22T14:32:00.123456+00:00"},
         {"list_id":"00000000-0000-4000-8000-000000000011","client_name":null,"checked_at":"2026-10-22T14:00:00Z"}]
        """)
        #expect(checks.map(\.agent) == ["Claude", "Your AI"])
        #expect(checks[0].checkedAt == SupabaseTimestamp.parse("2026-10-22T14:32:00.123456+00:00"))
    }

    @Test func theWidgetSnapshotHasQuestionsQueuesAndLastChecks() throws {
        let now = Date(timeIntervalSince1970: 1_792_000_000)
        let wedding = ClearList(name: "Wedding", emoji: "💒", listType: .general, accentColorHex: "#AF52DE")
        wedding.aiEnabled = true
        let plain = ClearList(name: "Groceries")
        let venue = ListItem(name: "Venue", sortOrder: 1), photos = ListItem(name: "Photos", sortOrder: 2)
        let dj = ListItem(name: "DJ", sortOrder: 3), cake = ListItem(name: "Cake", sortOrder: 4)
        for item in [venue, photos, dj, cake] { wedding.items.append(item) }
        venue.aiStatus = "needs_input"; venue.aiQuestion = "Saturday or Sunday?"
        photos.aiStatus = "working"
        dj.aiStatus = "done"; dj.isChecked = true; dj.checkedAt = now
        cake.aiStatus = "queued"
        let check = AIListCheck(listID: wedding.id, clientName: "Claude", checkedAt: now.addingTimeInterval(-600))
        let snapshot = AIWidgetData.snapshot(of: [plain, wedding], checks: { $0 === wedding ? check : nil }, now: now)
        #expect(snapshot.questions.map(\.itemName) == ["Venue"] && snapshot.questions[0].question == "Saturday or Sunday?")
        #expect(snapshot.lists.count == 1, "only lists the AI can see")
        let status = try #require(snapshot.lists.first)
        #expect(status.queued == 1 && status.working == "Photos" && status.agent == "Claude" && status.lastCheckedAt == check.checkedAt)
        #expect(snapshot.doneToday == 1)
        // It round-trips through the App Group's JSON.
        let data = try JSONEncoder().encode(snapshot)
        #expect(try JSONDecoder().decode(WidgetAISnapshot.self, from: data) == snapshot)
    }
}
