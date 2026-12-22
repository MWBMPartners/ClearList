//
//  UtilitiesCookingUITestSeed.swift
//  Clearlist
//
//  Debug builds only: `-ClearlistCooking <demo|fresh|shared>` opens cooking on a made-up two-step recipe, so the screens
//  can be tested and screenshotted without a saved recipe. `fresh` forgets any session first; `demo` carries one on.
//  `shared` cooks it with a made-up second cook against a pretend server held in memory.
//

#if DEBUG
import Foundation

@MainActor
enum CookingDemo {
    static var document: RecipeDocument {
        var doc = RecipeDocument()
        doc.title = "Test Tomato Pasta"
        doc.servings = 2
        for line in ["200 g spaghetti", "400 g chopped tomatoes"] {
            doc.ingredients.append(.reading(line, id: doc.nextID("i")))
        }
        doc.steps = [
            RecipeDocument.Step(id: doc.nextID("s"), text: "Simmer the tomato sauce.", minutes: 10, handsOn: true,
                                equipment: ["hob"]),
            RecipeDocument.Step(id: doc.nextID("s"), text: "Boil the spaghetti.", minutes: 12, handsOn: true, after: [],
                                equipment: ["hob"]),
        ]
        return doc
    }

    /// What the launch argument asks for, set up and ready to present.
    static func requested() async -> CookingRequest? {
        let arguments = ProcessInfo.processInfo.arguments
        guard let index = arguments.firstIndex(of: "-ClearlistCooking"), index + 1 < arguments.count else { return nil }
        let engine = CookingEngine.shared
        let dishes = [CookingDish(document: document)]
        switch arguments[index + 1] {
        case "none":
            // Ends a session an earlier test left, so its bar isn't over this one's screens.
            engine.leave()
            return nil
        case "fresh":
            engine.leave()
        case "shared":
            engine.leave()
            let server = PretendCookingServer()
            engine.use(server)
            var payload = CookPayload.make(dishes)
            payload.serveAt = engine.wall + 1800
            try? await engine.startTogether(payload, project: UUID(), me: "me-demo", cooks: ["me-demo", "sam-demo"],
                                            names: ["sam-demo": "Sam"])
            return CookingRequest()
        default:
            break
        }
        return CookingRequest(dishes: dishes)
    }
}

/// `clearlist_cook_*` in memory. Sam has already started the second step.
@MainActor
final class PretendCookingServer: CookingTransport {
    private var plan = ""
    private var cooks: [String] = []
    private var events: [CookEvent] = []
    private var startedAt: Int64 = 0

    private func reply(after: Int) -> CookReply {
        let now = Int64(Date().timeIntervalSince1970)
        return CookReply(sessionId: "demo-session", now: now, startedAt: startedAt, expiresAt: now + 43_200, endedAt: nil,
                         plan: after == 0 ? plan : nil, cooks: cooks.map { .init(id: $0, onProject: true) },
                         events: events.filter { $0.seq > after })
    }

    func start(project: UUID, plan: String, cooks: [String]) async throws(CookRefusal) -> CookReply {
        self.plan = plan
        self.cooks = cooks
        startedAt = Int64(Date().timeIntervalSince1970) - 120
        if cooks.count > 1, let step = CookPayload.decode(plan)?.steps.last {
            events = [CookEvent(id: "demo-1", kind: "started", step: step.id, at: startedAt + 60, by: cooks[1], seq: 1)]
        }
        return reply(after: 0)
    }

    func sync(project: UUID, session: String?, after: Int, events taps: [[String: Any]]) async throws(CookRefusal) -> CookReply {
        for tap in taps {
            guard let id = tap["id"] as? String, let kind = tap["kind"] as? String, let step = tap["step"] as? String,
                  !events.contains(where: { $0.id == id }) else { continue }
            events.append(CookEvent(id: id, kind: kind, step: step, at: Int64(Date().timeIntervalSince1970), by: cooks.first,
                                    seq: events.count + 1))
        }
        return reply(after: after)
    }

    func end(project: UUID, session: String) async throws(CookRefusal) {}
}
#endif
