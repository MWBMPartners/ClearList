//
//  UtilitiesStyleTour.swift
//  Clearlist
//
//  Debug builds only: the screenshot tour (`V2StyleTourUITests`, `ios/scripts/style-tour-sheets.sh`). `-ClearlistTour YES`
//  gives the launch a store in memory and lets the test change the style and light or dark while a page stays open, by
//  posting the Darwin notification `ClearlistTour.<style>.<light|dark>`. Neither change is saved: the style is not
//  written to the defaults (`StyleStore`), and dark is a window override, not the `clearlist.colorScheme` setting.
//  `-ClearlistTourPage <key>` shows one real page over made-up data in place of the app's root. No network, no
//  notification prompt.
//
//  A new page: a case in `StyleTourHost.page(_:)` (and its fixtures in `seed`), then a row in the test's tables. A page
//  the app reaches in a tap or two needs only the row, with those taps as its steps.
//

#if DEBUG && canImport(UIKit)
import SwiftData
import SwiftUI
import UIKit

enum StyleTour {
    static let isOn = argument("-ClearlistTour") != nil
    static let page = isOn ? argument("-ClearlistTourPage") : nil

    private static func argument(_ name: String) -> String? {
        let arguments = ProcessInfo.processInfo.arguments
        guard let index = arguments.firstIndex(of: name), index + 1 < arguments.count else { return nil }
        return arguments[index + 1]
    }

    // MARK: Looks

    private static var label: UILabel?
    private static var window: UIWindow?
    private static var dark = false

    /// Listens for the looks, and puts up the label the test reads them back from.
    @MainActor static func start() {
        guard isOn, window == nil, let scene = UIApplication.shared.connectedScenes.compactMap({ $0 as? UIWindowScene }).first
        else { return }
        for style in AppStyle.allCases {
            for scheme in ["light", "dark"] {
                CFNotificationCenterAddObserver(CFNotificationCenterGetDarwinNotifyCenter(), nil, { _, _, name, _, _ in
                    guard let parts = (name?.rawValue as String?)?.split(separator: "."), parts.count == 3 else { return }
                    let style = String(parts[1]), dark = parts[2] == "dark"
                    Task { @MainActor in StyleTour.apply(style, dark: dark) }
                }, "ClearlistTour.\(style.rawValue).\(scheme)" as CFString, nil, .deliverImmediately)
            }
        }
        // A window of its own: a sheet hides what is behind it from the test, but not another window.
        let text = UILabel(frame: CGRect(x: 0, y: 0, width: 4, height: 4))
        text.textColor = .clear
        text.accessibilityIdentifier = "tour-look"
        let root = UIViewController()
        root.view.addSubview(text)
        let marker = UIWindow(windowScene: scene)
        marker.frame = CGRect(x: 0, y: scene.screen.bounds.midY, width: 4, height: 4)
        marker.windowLevel = .alert + 1
        marker.isUserInteractionEnabled = false
        marker.rootViewController = root
        marker.isHidden = false
        window = marker
        label = text
        report()
    }

    @MainActor private static var appWindows: [UIWindow] {
        UIApplication.shared.connectedScenes.flatMap { ($0 as? UIWindowScene)?.windows ?? [] }.filter { $0 !== window }
    }

    @MainActor private static func apply(_ style: String, dark: Bool) {
        guard let style = AppStyle(rawValue: style) else { return }
        self.dark = dark
        StyleStore.shared.style = style
        for window in appWindows {
            window.overrideUserInterfaceStyle = dark ? .dark : .light
            restyleSegments(window)
        }
        Task { @MainActor in
            try? await Task.sleep(for: .milliseconds(250))
            report()
        }
    }

    /// `Theme.applyChrome` restyles bars on screen but not segmented controls, which a fresh launch would.
    @MainActor private static func restyleSegments(_ view: UIView) {
        if let control = view as? UISegmentedControl {
            for state in [UIControl.State.normal, .selected] {
                control.setTitleTextAttributes([.font: Theme.current.uiFont(size: 13, weight: state == .selected ? .semibold : .medium)],
                                               for: state)
            }
        }
        view.subviews.forEach(restyleSegments)
    }

    /// The style, and light or dark as the front screen really draws it (not as it was asked for).
    @MainActor private static func report() {
        var front = appWindows.first(where: \.isKeyWindow)?.rootViewController ?? appWindows.first?.rootViewController
        while let next = front?.presentedViewController { front = next }
        let scheme = front?.traitCollection.userInterfaceStyle == .dark ? "dark" : "light"
        label?.text = "\(StyleStore.shared.style.rawValue) \(scheme)"
    }
}

extension View {
    /// The tour, and in place of `self` the page it asks for.
    @ViewBuilder
    func styleTour() -> some View {
        if let page = StyleTour.page {
            StyleTourHost(key: page)
        } else {
            self.onAppear { StyleTour.start() }
        }
    }
}

// MARK: - Pages

/// One page: seeds what it shows, then opens it as the app does (pushed, as a sheet, or as the whole screen).
private struct StyleTourHost: View {
    let key: String

    @Environment(\.modelContext) private var modelContext
    @State private var seeded: Seeded?

    var body: some View {
        Group {
            if let seeded { page(seeded) } else { Color.clear }
        }
        .environmentObject(SupabaseManager.shared)
        .task {
            seeded = await seed()
            StyleTour.start()
        }
    }

    @ViewBuilder
    private func page(_ s: Seeded) -> some View {
        switch key {
        // The app itself: its tabs, and what a few taps reach from them.
        case "app", "app-cooking", "app-more", "app-no-projects": ContentView()

        case "customise": sheet { CustomiseHomeSheet() }
        case "insights": sheet { InsightsSheet() }
        case "settings": sheet { SettingsView() }
        case "running-low": pushed { ListDestination(list: s.groceries) { _ in } }

        case "project": pushed { ListDestination(list: s.project) { _ in } }
        case "project-restore": pushed { ListDestination(list: s.wasProject) { _ in } }
        case "project-new": sheet { ProjectSheet() }
        case "project-edit": sheet { ProjectSheet(project: s.project) }
        case "project-link": sheet { ProjectLinkSheet(project: s.project) }

        case "recipes": sheet { RecipeLibraryView() }
        case "recipe": pushed { RecipePage(subject: .mine(s.recipe)) }
        case "recipe-edit": sheet { RecipeEditorSheet(recipe: s.recipe, base: s.recipe.document ?? RecipeDocument()) }
        case "pantry": pushed { PantryView() }
        case "recipe-import": sheet { RecipeImportFlow(way: .text) }
        case "recipe-import-pages": sheet { RecipeImportFlow(way: .photo, pages: s.pages) }
        case "recipe-import-list": sheet { RecipeImportSheet(list: s.groceries, recipe: Self.parsed) }

        case "receipts": sheet { ReceiptsSheet() }
        case "receipt": sheet { ReceiptsSheet(opening: ReceiptsOpening(receipt: s.receipt.id)) }
        // What Home's bar says of them.
        case "receipts-answers":
            pushed {
                ScrollView {
                    VStack(spacing: 12) {
                        ForEach(["last Corner Shop receipt", "Tesco receipts", "how much did I spend on milk", "when did I last buy batteries"], id: \.self) {
                            if let found = AskReceipts(actions: AskActions(context: modelContext)).result(for: $0, askAvailable: false) {
                                AskCommandCardView(card: found.card) { _ in }
                            }
                        }
                    }
                    .padding(16)
                }
                .styledCanvas()
            }
        case "receipts-search": sheet { ReceiptsSheet(opening: ReceiptsOpening(search: "milk")) }

        case "meal-plan": pushed { ListDestination(list: s.mealPlan) { _ in } }
        case "meal-add": sheet { AddMealSheet(plan: s.mealPlan) }
        case "meal":
            sheet {
                if let item = s.mealPlan.orderedItems.first {
                    MealSheet(plan: s.mealPlan, item: item, people: [], days: MealWeek.days(containing: Date()))
                }
            }
        case "shopping": sheet { ShoppingSheet(document: CookingDemo.document, recipeName: s.recipe.name, servings: 4) }

        case "cooking-choose", "cooking-stopped": CookingEntry(request: CookingRequest()).appStyled()
        case "cooking-review":
            CookingEntry(request: CookingRequest(dishes: [CookingDish(document: CookingDemo.document)], atSetTime: true)).appStyled()
        case "cooking", "cooking-steps", "cooking-timers": CookingEntry(request: CookingRequest()).appStyled()

        case "inbox": sheet { InboxSheet(store: InboxStore.shared, openList: { _ in }, launchScanner: .constant(false)) }
        // Settings shows these rows only to someone signed in, which the tour never is.
        case "inbox-choices":
            sheet {
                NavigationStack {
                    Form {
                        Section { InboxChoiceSettingsRows() } header: { StyleSectionTitle(title: "Smart Inbox") }.styledRow()
                    }
                    .styledList()
                    .navigationTitle("Settings")
                    .navigationBarTitleDisplayMode(.inline)
                }
            }

        case "inbox-rules":
            // Two the person said yes to, one for a list that is here with `-clearlist.uiTestSeedDestinations YES`.
            let _ = InboxStore.shared.filingMemory.change {
                $0.agreed = [AgreedPattern(id: "a", pattern: FilingPattern(kind: "T-Shirt", by: "Abercrombie & Fitch"), place: "list:33333333-0000-4000-8000-000000000001", shared: false),
                             AgreedPattern(id: "b", pattern: FilingPattern(group: "clothes", who: "kids"), place: "list:33333333-0000-4000-8000-000000000001", shared: false)]
            }
            sheet { NavigationStack { InboxRulesView() } }

        case "trip": pushed { if let trip = s.trip { TripRootView(rootID: trip.id) } }
        case "trip-stay": sheet { if let trip = s.trip { StaySheet(rootID: trip.id, canEdit: true) } }
        case "trip-copy": sheet { if let trip = s.trip { TripCopySheet(rootID: trip.id) } }
        case "booking-change": sheet { if let request = s.bookingChange { BookingChangeSheet(request: request) } }
        case "booking-rows": sheet { if let museum = s.museum { ItemDetailSheet(item: museum, accentColor: .teal) } }

        case "booking-import": sheet { if let trip = s.trip { BookingImportView(target: .trip(trip.id)) } }
        case "bill-line":
            sheet {
                BillEditLineSheet(line: .init(id: UUID(), name: "Test pizza", quantity: 2, unitPriceMinor: 950, totalMinor: 1900, position: 0),
                                  currency: "GBP") { _ in }
            }
        case "archived-list": pushed { ArchivedListDetailView(list: s.groceries, onRestore: {}, onDelete: {}) }

        case "pictures": pushed { ListDestination(list: s.pictures) { _ in } }
        case "pictures-jobs": pushed { ListDestination(list: s.jobs) { _ in } }
        case "pictures-shopping": ShoppingModeView(list: s.pictures)

        case "item-details": sheet { if let boots = s.boots { ItemDetailSheet(item: boots, accentColor: .teal) } }
        case "inbox-item": sheet { TourItemCard(kind: "item.save", target: s.boots) }
        case "inbox-details": sheet { TourItemCard(kind: "item.set_details", target: s.boots) }

        case "lists-about": sheet { TourListAbout(list: s.groceries, phone: .switchedOff) }
        case "lists-about-on": sheet { TourListAbout(list: s.groceries, phone: .switchedOff, page: .on) }
        case "lists-about-phone": sheet { TourListAbout(list: s.groceries, phone: .ready) }
        case "lists-review": sheet { TourListAbout(list: s.groceries, phone: .switchedOff, page: .review) }
        case "lists-private": sheet { TourListAbout(list: s.groceries, phone: .switchedOff, page: .privateLists) }
        case "list-settings-ai": sheet { TourListAbout(list: s.groceries, phone: .switchedOff, page: .listSettings) }

        default: Text("No tour page called \(key)")
        }
    }

    private func pushed(@ViewBuilder _ content: @escaping () -> some View) -> some View {
        NavigationStack(path: .constant([0])) {
            Color.clear.pushes(for: Int.self) { _ in content() }
        }
    }

    private func sheet(@ViewBuilder _ content: @escaping () -> some View) -> some View {
        Color.clear.styledCanvas().sheet(isPresented: .constant(true), content: content)
    }

    // MARK: Fixtures

    private struct Seeded {
        var groceries, project, wasProject, mealPlan, pictures, jobs: ClearList
        var recipe: Recipe
        var receipt: Receipt
        var pages: RecipePages
        var trip: ClearList?
        var museum: ListItem?
        var bookingChange: BookingChangeRequest?
        var boots: ListItem?
    }

    private static let parsed = ParsedRecipe(
        name: "Test Tomato Pasta", imageURL: nil, servings: "2", prepTime: "5 min", cookTime: "20 min",
        ingredients: ["200 g spaghetti", "400 g chopped tomatoes", "1 clove garlic"],
        instructions: ["Simmer the tomato sauce.", "Boil the spaghetti."], sourceURL: "https://www.example.com/pasta")

    /// Steps whose timers are only in their words.
    private static var pasta: RecipeDocument {
        var document = CookingDemo.document
        document.steps = ["Chop the onion and garlic.", "Simmer the tomatoes for 10 minutes.", "Boil the spaghetti for 12 minutes.",
                          "Toss the pasta through the sauce.", "Rest for 2 minutes, then serve with basil."].map {
            RecipeDocument.Step(id: document.nextID("s"), text: $0)
        }
        return document
    }

    /// The store is in memory, so every launch starts from exactly this.
    private func list(_ name: String, _ type: ListType, _ names: [(String, AisleCategory)]) -> ClearList {
        let list = ClearList(name: name)
        list.listType = type
        modelContext.insert(list)
        for (index, (name, aisle)) in names.enumerated() {
            let item = ListItem(name: name, emoji: "", category: aisle, sortOrder: index)
            modelContext.insert(item)
            list.addItem(item)
        }
        return list
    }

    private func seed() async -> Seeded {
        StyleGallery.seedIfNeeded(in: modelContext)
        UITestTripSeed.seedIfRequested(in: modelContext)
        let all = (try? modelContext.fetch(FetchDescriptor<ClearList>())) ?? []

        let recipe = Recipe(name: "Test Tomato Pasta", servings: "2", ingredients: Self.parsed.ingredients,
                            instructions: Self.parsed.instructions)
        recipe.documentJSON = (key.hasPrefix("recipe") ? Self.pasta : CookingDemo.document).encoded()
        recipe.tags = ["Italian", "Weeknight"]
        recipe.isFavourite = true
        modelContext.insert(recipe)
        let groceries = all.first { $0.name == StyleGallery.groceriesName } ?? ClearList(name: StyleGallery.groceriesName)
        groceries.listType = .grocery
        // Coffee bought every week, last ten days ago: running low.
        for week in 0..<5 {
            modelContext.insert(PurchaseHistory(itemName: "coffee", quantity: 1, unit: "each",
                                                purchasedAt: Date(timeIntervalSinceNow: -Double(10 + week * 7) * 86_400),
                                                listName: groceries.name))
        }

        // Enough habits for What's at Home: things bought at a steady gap, some lately and some due.
        for (name, every, ago) in [("spaghetti", 14, 3), ("eggs", 9, 2), ("rice", 30, 12), ("olive oil", 40, 15), ("milk", 5, 4), ("bread", 7, 6)] {
            for time in 0..<5 {
                modelContext.insert(PurchaseHistory(itemName: name, quantity: 1, unit: "each",
                                                    purchasedAt: Date(timeIntervalSinceNow: -Double(ago + time * every) * 86_400),
                                                    listName: groceries.name))
            }
        }
        // More recipes, for the list of them.
        for (name, tags, prep, cook, lines) in [("Green Curry", ["Thai"], 10, 25, ["400 ml coconut milk", "300 g chicken", "2 tbsp curry paste"]),
                                                ("Roast Chicken", ["Sunday"], 15, 75, ["1 chicken", "2 tbsp olive oil"]),
                                                ("Egg Fried Rice", ["Quick"], 5, 10, ["200 g rice", "2 eggs", "1 tbsp olive oil"])] {
            var document = RecipeDocument()
            (document.title, document.servings, document.prepMinutes, document.cookMinutes) = (name, 4, prep, cook)
            for line in lines { document.ingredients.append(.reading(line, id: document.nextID("i"))) }
            document.steps = [RecipeDocument.Step(id: document.nextID("s"), text: "Cook it for \(cook) minutes.")]
            RecipeLibrary.add(document, in: modelContext)?.tags = tags
        }

        // Receipts over two months, made up.
        var receipts: [Receipt] = []
        for (store, ago, payment, lines) in [
            ("Corner Shop", 2, "Visa", [("Semi Skimmed Milk", AisleCategory.dairy, 2, 1.55), ("Bananas Loose", .produce, 6, 0.18), ("AA Batteries", .household, 1, 6.75)]),
            ("Tesco Express", 9, "Apple Pay", [("Semi Skimmed Milk", .dairy, 1, 1.45), ("Free Range Eggs", .dairy, 1, 2.75), ("Wholemeal Bread", .bakery, 2, 1.35)]),
            ("Garden Centre", 34, "Cash", [("Terracotta Pot", .other, 3, 4.50)]),
            ("Tesco Express", 41, "Visa", [("Salmon Fillets", .meatSeafood, 2, 4.50), ("Milk Chocolate", .snacks, 1, 1.50)]),
        ] {
            let total = lines.reduce(0) { $0 + Double($1.2) * $1.3 }
            let receipt = Receipt(storeName: store, receiptDate: Date(timeIntervalSinceNow: -Double(ago) * 86_400), total: total,
                                  storeAddress: ago == 2 ? "1 Test Street, Testville" : nil, subtotal: ago == 2 ? total - 1.12 : nil, tax: ago == 2 ? 1.12 : nil,
                                  paymentMethod: payment, isFullyVerified: ago == 2, notes: ago == 2 ? "Batteries are for the smoke alarm." : nil)
            modelContext.insert(receipt)
            for (name, category, quantity, price) in lines {
                let item = ReceiptItem(name: name, emoji: ago == 41 ? "📦" : category.emoji, category: category, quantity: quantity, unitPrice: price)
                modelContext.insert(item)
                item.receipt = receipt
            }
            receipts.append(receipt)
        }
        let pages = RecipePages()
        pages.add(["Test Tomato Pasta\n\n200 g spaghetti\n400 g tomatoes\n1 clove garlic", "Method\n\n1. Simmer the sauce.\n2. Boil the spaghetti."].compactMap { words in
            RecipePages.page(UIGraphicsImageRenderer(size: CGSize(width: 300, height: 420)).image { drawing in
                UIColor.white.setFill()
                drawing.fill(CGRect(x: 0, y: 0, width: 300, height: 420))
                (words as NSString).draw(in: CGRect(x: 24, y: 24, width: 252, height: 372), withAttributes: [.font: UIFont.systemFont(ofSize: 22), .foregroundColor: UIColor.black])
            })
        })

        let project = ProjectEdits.create(name: "Summer party", type: .general, date: Date(timeIntervalSinceNow: 12 * 86_400),
                                          budget: nil, in: modelContext)
        for (index, name) in ["Book the hall", "Order the cake", "Send invites"].enumerated() {
            let item = ListItem(name: name, emoji: "", category: .other, sortOrder: index)
            modelContext.insert(item)
            project.addItem(item)
            if index == 0 { item.toggleChecked() }
        }
        let wasProject = ProjectEdits.create(name: "Garden makeover", type: .general, date: nil, budget: nil, in: modelContext)
        wasProject.layout = nil

        let mealPlan = ProjectEdits.create(name: "Meal plan", type: .mealPlan, date: nil, budget: nil, in: modelContext)
        let planner = MealPlanner(plan: mealPlan, context: modelContext)
        for (day, name) in zip(MealWeek.days(containing: Date()), ["Tomato pasta", "Fish pie", "Vegetable curry"]) {
            planner.add(PlannedMeal(date: day, slot: .dinner, servings: 2), named: name)
        }
        _ = try? await planner.plan(recipe, date: MealWeek.day(.now), slot: .dinner, servings: 4)
        // Groups with nothing on it.
        if key == "app-no-projects" { for made in [project, mealPlan] { made.isArchived = true } }
        // More pinned lists than Home shows, for its "more" page.
        if key == "app-more" {
            for index in 1...8 {
                let list = ClearList(name: "Pinned \(index)", isPinned: true)
                AccountDataMigration.bindNewPersonalList(list)
                modelContext.insert(list)
            }
        }
        try? modelContext.save()

        // Lists whose items show their pictures (`ItemIcons`): one emoji someone chose, one name without a drawing.
        let pictures = list("Weekly shop", .grocery, [("Bananas", .produce), ("Vine tomatoes", .produce), ("Semi skimmed milk", .dairy),
            ("Sourdough loaf", .bakery), ("Fish fingers", .frozen), ("Spaghetti", .cannedPantry), ("Baked beans", .cannedPantry),
            ("Zzqx", .snacks), ("Washing up liquid", .cleaning), ("Toothpaste", .healthPharmacy), ("Birthday cake", .bakery)])
        pictures.items.first { $0.name == "Birthday cake" }?.emoji = "🎂"
        let jobs = list("This week", .todo, [("Pay the gas bill", .other), ("Call Sam about the cake", .other), ("Walk the dog", .other),
            ("Book the dentist for Tom", .other), ("Think about the garden", .other), ("Screws", .other)])

        var seeded = Seeded(groceries: groceries, project: project, wasProject: wasProject, mealPlan: mealPlan, pictures: pictures, jobs: jobs,
                            recipe: recipe, receipt: receipts[0], pages: pages)
        seeded.trip = all.first { $0.name == UITestTripSeed.tripName && $0.parentListID == nil }
        let items = (try? modelContext.fetch(FetchDescriptor<ListItem>())) ?? []
        seeded.museum = items.first { $0.name == "British Museum" }
        if let trip = seeded.trip, let museum = seeded.museum {
            seeded.bookingChange = BookingChangeRequest(
                rootID: trip.id, itemID: museum.id,
                captured: BookingFacts(reference: "ABC123", startDate: museum.dayDate, startTime: "11:15",
                                       startZone: "Europe/London", costMinor: 2600, currency: "GBP"))
        }

        // An item with details of several kinds, for its page and for a review of more of them.
        let boots = ListItem(name: "Walking boots", emoji: "", category: .other, sortOrder: 90)
        modelContext.insert(boots)
        groceries.addItem(boots)
        var facts = ItemFacts().setType("walking boots")
        facts = facts.setField(label: "Size", value: .number("42", unit: nil)) ?? facts
        facts = facts.setField(label: "Colour", value: .text("Forest green")) ?? facts
        facts = facts.setField(label: "Waterproof", value: .flag(true)) ?? facts
        facts = facts.setDate(role: .expires, when: .init(start: "2027-03-12")) ?? facts
        facts = facts.addLink("https://www.example.com/boots") ?? facts
        boots.setDetails(facts)
        try? modelContext.save()
        seeded.boots = boots

        // No session left over from an earlier launch; the cooking pages make their own.
        let engine = CookingEngine.shared
        engine.restore()
        engine.leave()
        if key == "cooking" || key == "app-cooking" {
            var payload = CookPayload.make([CookingDish(document: CookingDemo.document)])
            payload.serveAt = engine.wall + 1800
            engine.startAlone(payload)
        }
        if key == "cooking-steps" || key == "cooking-timers" {
            engine.startAlone(.stepByStep([CookingDish(document: Self.pasta)]))
            let steps = engine.state?.payload.steps.map(\.id) ?? []
            engine.show(steps[1])
            // The sauce is left to simmer while the pasta boils.
            if key == "cooking-timers" {
                await engine.tap(.started, step: steps[1])
                engine.show(steps[2])
                await engine.tap(.started, step: steps[2])
            }
        }
        if key == "cooking-stopped" { engine.notice = "This session ended on another phone." }
        if UITestInboxSeed.isActive { await InboxStore.shared.refresh() }
        return seeded
    }
}

/// A stand-in for the phone's own model.
private struct TourListDescriber: ListDescribing {
    let phone: PhoneModelState

    func state(_ locale: Locale) -> PhoneModelState { phone }
    func describe(_ list: ListToDescribe, locale: Locale) async throws -> (line: String, words: [String]) {
        ("Everyday things for the kitchen", ["weekly shop", "supermarket", "household"])
    }
}

/// Lists the AI may see: the settings, over stand-ins for the server and the phone's own model, with what was learned; the Private
/// Lists page; and a list's own settings. Nothing is sent.
private struct TourListAbout: View {
    static let scope = "tour-lists-about"
    enum Page { case off, on, review, privateLists, listSettings }

    let list: ClearList
    let page: Page
    @State private var reader: ListAboutReader
    @State private var memory = FilingMemory()
    private let store: FilingMemoryStore

    init(list: ClearList, phone: PhoneModelState, page: Page = .off) {
        self.list = list
        self.page = page
        list.backupAccountScope = Self.scope
        // One of each kind of lock beside it.
        let shared = ClearList(name: "Flat share")
        (shared.isSharedRemotely, shared.sharedAccountScope, shared.shareRole) = (true, Self.scope, "owner")
        let sensitive = ClearList(name: "Prescriptions")
        sensitive.backupAccountScope = Self.scope
        let onlyHere = ClearList(name: "Scribbles")
        let lists = [list, shared, sensitive, onlyHere]
        FilingMemoryStore.removeAll(scope: Self.scope, defaults: .standard)
        let store = FilingMemoryStore(defaults: .standard, scope: Self.scope)
        self.store = store
        _reader = State(initialValue: ListAboutReader(
            client: AskClient(transport: UITestAskService.shared),
            places: { InboxPlaces(lists: lists, scope: Self.scope, canAdd: { _ in true }) },
            store: { store }, isAllowed: { true }, describer: TourListDescriber(phone: phone)))
    }

    var body: some View {
        content
            .appStyled()
            .task {
                await reader.load()
                if page != .off {
                    await reader.turnOn()
                    if page != .review { await reader.finishReview() }
                }
                await reader.describe()
                memory = store.memory
            }
            .onChange(of: reader.counts.read) { memory = store.memory }
    }

    @ViewBuilder private var content: some View {
        switch page {
        case .privateLists:
            NavigationStack { PrivateListsView(reader: reader) }
        case .review:
            NavigationStack { PrivateListsView(reader: reader, done: {}) }
        case .listSettings:
            // Something to hang the task on while the switch is still going on.
            Color.clear.styledCanvas()
                .sheet(isPresented: .constant(reader.isOn)) { ListPurposeSheet(list: list, reader: reader, store: { store }) }
        case .off, .on:
            NavigationStack {
                List {
                    Section { ListAboutSettingsRows(isOffered: true, reader: reader) } header: { StyleSectionTitle(title: "Smart Inbox") }
                        .styledRow()
                    ListAboutWordsSection(memory: memory, lists: [(list.id.uuidString.lowercased(), list.name)]) { body in
                        store.change(body)
                        memory = store.memory
                    }
                }
                .styledList()
            }
        }
    }
}

/// The Smart Inbox's card for a thing of any kind, over a made-up proposal.
private struct TourItemCard: View {
    let kind: String
    let target: ListItem?
    @State private var working = false

    private var action: InboxActionRow {
        let save = kind == "item.save"
        let new = #"{"id":"n1","label":"Sole","kind":"text","text":"Rubber","basis":"seen"}"#
        let item = target?.id.uuidString.lowercased() ?? ""
        let payload = InboxFacts.json(save
            ? #"{"new_ids":{"item":"22222222-0000-4000-8000-0000000000f1"},"title":"Sage green tile","facts":{"v":1,"type":"ceramic tile sample","fields":[\#(new)]}}"#
            : #"{"new_ids":{},"target":{"item":"\#(item)","checked":false},"parts":[{"part":"fields","new":\#(new)}]}"#) ?? .null
        let id = UUID(uuidString: save ? "22222222-0000-4000-8000-000000000001" : "22222222-0000-4000-8000-000000000002")!
        return InboxActionRow(id: id, importID: id, kind: kind, payload: payload, state: "proposed", version: 1)
    }

    var body: some View {
        ScrollView {
            Group {
                if kind == "item.save" {
                    InboxItemSaveCard(action: action, store: InboxStore.shared, working: $working, finished: { _ in }) { EmptyView() }
                } else {
                    InboxSetDetailsCard(action: action, store: InboxStore.shared, working: $working, finished: { _ in }) { EmptyView() }
                }
            }
            .padding(16)
        }
        .styledCanvas()
    }
}
#endif
