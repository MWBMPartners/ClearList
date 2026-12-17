//
//  UtilitiesFoldGallery.swift
//  Clearlist
//
//  Debug builds only: `-ClearlistGallery <screen>` screens for the half-folded
//  layouts, in states no list screen opens on its own:
//    trip, triptogether, tripdone   Shopping Mode on a bigger shop (solo, two
//                                   lists combined, the Done summary)
//    barcodescan, barcodefound      the barcode scanner, empty and with products
//    receiptscan, receiptread       receipts: ready to photograph, and one read
//    listscan, listread             handwritten lists: the same
//    receiptsplit                   a read receipt to review on a shared list ("Split shop", account Alex, editor; Sam
//                                   and Jo are its other members), so Save Receipt offers the grocery split (M9.9) with no
//                                   server: SharedBills and the engine's members are seeded in memory
//    sharesheet                     the share sheet of a shared list the account owns ("Team shop", account Alex; Sam an
//                                   editor, Jo a viewer; two invite links) with no server: the engine's members, links and
//                                   the sheet's account are seeded in memory (simplify run TB4, IOS-T29)
//    sharesheettrip                 the same for a shared trip ("Lisbon trip") the account owns: Sam an editor, Mia a delegated
//                                   admin, Jo a viewer; the server has membership authority (Leave names Mia, who would take over)
//    sharesheetadmin                a shared trip the account (Sam) is a delegated admin of: Mia is another admin, Alex the owner,
//                                   Jo an editor (membership succession)
//    sharesheetlast                 the same trip with Alex alone on it: leaving deletes it
//    recipeurl, reciperead          recipe import: the link, and a recipe read
//    foldlab                        the raw arrangement and reserved regions
//  The photos "read" are drawn here, so text recognition runs for real.
//

#if DEBUG && canImport(UIKit)
import SwiftUI
import SwiftData

enum FoldGallery {
    static let screens: Set<String> = [
        "trip", "triptogether", "tripdone", "barcodescan", "barcodefound", "receiptscan", "receiptread",
        "listscan", "listread", "recipeurl", "reciperead", "foldlab", "receiptsplit", "sharesheet",
        "sharesheettrip", "sharesheetadmin", "sharesheetlast",
    ]
    static let tripName = "Big shop"

    /// `-FoldLabStyle overlay|overlayV|split|splitV|fold` for `foldlab`.
    static let labStyle: String = {
        let arguments = ProcessInfo.processInfo.arguments
        guard let index = arguments.firstIndex(of: "-FoldLabStyle"), index + 1 < arguments.count else { return "overlay" }
        return arguments[index + 1]
    }()

    /// A week's shop across the aisles: two items already in the trolley.
    static func trip(in context: ModelContext) -> ClearList {
        let existing = (try? context.fetch(FetchDescriptor<ClearList>())) ?? []
        if let trip = existing.first(where: { $0.name == tripName }) { return trip }
        let list = ClearList(name: tripName, emoji: "🛒", listType: .grocery, accentColorHex: "#34C759")
        AccountDataMigration.bindNewPersonalList(list)
        list.budget = 60
        context.insert(list)
        let rows: [(String, String, AisleCategory, Double, String, String?, Double?, Bool)] = [
            ("Bananas", "", .produce, 6, "each", nil, 1.10, true),
            ("Spinach", "🥬", .produce, 1, "each", "Baby leaf, 200 g bag", 1.50, false),
            ("Sourdough", "", .bakery, 1, "each", nil, 2.80, true),
            ("Milk", "🥛", .dairy, 2, "L", "Semi-skimmed", 1.65, false),
            ("Eggs", "🥚", .dairy, 12, "each", "Free range", 3.20, false),
            ("Chicken thighs", "", .meatSeafood, 1, "kg", nil, 5.50, false),
            ("Salmon fillets", "", .meatSeafood, 2, "each", nil, 4.75, false),
            ("Frozen peas", "", .frozen, 1, "each", nil, 1.30, false),
            ("Penne", "", .cannedPantry, 1, "each", nil, 0.95, false),
            ("Chopped tomatoes", "", .cannedPantry, 3, "each", nil, 1.80, false),
            ("Washing-up liquid", "", .cleaning, 1, "each", nil, 1.60, false),
        ]
        for (index, row) in rows.enumerated() {
            let item = ListItem(name: row.0, emoji: row.1, quantity: row.3, unit: row.4, category: row.2,
                                notes: row.5, estimatedPrice: row.6, sortOrder: index)
            item.list = list
            context.insert(item)
            if row.7 { item.toggleChecked() }
            // Items show an emoji only when someone chose it.
            if !row.1.isEmpty { CustomEmojiService.saveMapping(itemName: row.0, emoji: row.1, in: context) }
        }
        try? context.save()
        return list
    }

    static let splitShopName = "Split shop"
    static let splitMe = "00000000-0000-4000-8000-0000000000c1"
    static let splitSam = "00000000-0000-4000-8000-0000000000c2"
    static let splitJo = "00000000-0000-4000-8000-0000000000c3"
    static let splitMia = "00000000-0000-4000-8000-0000000000c4"
    static let teamTripName = "Lisbon trip"

    /// A shared grocery list for the grocery split's UI test: Milk (Sam's), Eggs (added by Jo, unassigned, so matched by
    /// name while the adders can't be asked) and Rice (unrelated). The device's user is Alex, an editor.
    @MainActor static func splitShop(in context: ModelContext) -> ClearList {
        let existing = (try? context.fetch(FetchDescriptor<ClearList>())) ?? []
        for old in existing where old.name == splitShopName { context.delete(old) }
        // The receipts earlier launches saved go too: dated today, they'd pile up at the top of Receipts and push the
        // receipt-history test's seeded receipts out of its reach (the app's store outlives a test).
        let receipts = (try? context.fetch(FetchDescriptor<Receipt>())) ?? []
        for old in receipts where old.storeName == splitReceiptStore { context.delete(old) }
        let list = ClearList(name: splitShopName, emoji: "🛍️", listType: .grocery, accentColorHex: "#34C759")
        list.isSharedRemotely = true
        list.sharedAccountScope = UITestTripSeed.votesAccountScope
        list.shareRole = "editor"
        list.isPermanent = true
        context.insert(list)
        func add(_ name: String, order: Int, assignedTo: String? = nil, assignedToUserID: String? = nil, addedBy: String? = nil) {
            let item = ListItem(name: name, emoji: "", category: .other, sortOrder: order)
            item.assignedTo = assignedTo
            item.assignedToUserID = assignedToUserID
            item.addedBy = addedBy
            item.list = list
            context.insert(item)
        }
        add("Milk", order: 0, assignedTo: "Sam", assignedToUserID: splitSam)
        add("Eggs", order: 1, addedBy: "Jo")
        add("Rice", order: 2)
        try? context.save()
        SharedBills.shared.seedForUITests(me: splitMe, role: "editor", listID: list.id)
        SharedListSyncEngine.shared.seedMembersForUITests([
            ListShareMember(id: "m1", listId: list.id.uuidString, userId: splitMe, role: "editor", displayName: "Alex"),
            ListShareMember(id: "m2", listId: list.id.uuidString, userId: splitSam, role: "editor", displayName: "Sam"),
            ListShareMember(id: "m3", listId: list.id.uuidString, userId: splitJo, role: "editor", displayName: "Jo"),
        ], of: list.id)
        return list
    }

    static let splitReceiptStore = "Split Shop Tesco"

    static let teamShopName = "Team shop"
    /// The share sheet's two links: an editor link made on this phone (its token is kept here, so it can be sent) and a
    /// view-only one made on another device (no token here).
    static let teamEditorLinkID = "00000000-0000-4000-8000-0000000000e1"
    static let teamViewerLinkID = "00000000-0000-4000-8000-0000000000e2"

    /// A shared list the device's user (Alex) owns, for the share sheet's UI test: Sam (an editor) and Jo (a viewer) are
    /// on it, with two live links. Members, links and the sheet's account are seeded in the engine, in memory.
    @MainActor static func teamShop(in context: ModelContext) -> ClearList {
        let existing = (try? context.fetch(FetchDescriptor<ClearList>())) ?? []
        for old in existing where old.name == teamShopName { context.delete(old) }
        let list = ClearList(name: teamShopName, emoji: "🧺", listType: .grocery, accentColorHex: "#34C759")
        list.isSharedRemotely = true
        list.sharedAccountScope = UITestTripSeed.votesAccountScope
        list.shareRole = "owner"
        list.shareOwnerId = splitMe
        list.isPermanent = true
        context.insert(list)
        try? context.save()
        let id = list.id.uuidString
        SharedListSyncEngine.shared.seedMembersForUITests([
            ListShareMember(id: "t1", listId: id, userId: splitMe, role: "owner", displayName: "Alex"),
            ListShareMember(id: "t2", listId: id, userId: splitSam, role: "editor", displayName: "Sam"),
            ListShareMember(id: "t3", listId: id, userId: splitJo, role: "viewer", displayName: "Jo"),
        ], of: list.id)
        // The server has membership authority: Sam, who joined first, would take over if Alex left.
        SharedListSyncEngine.shared.seedMembershipForUITests(MembersState(
            listId: id, ownerId: splitMe, isTrip: false, myRole: "owner", canManageMembers: true, canManageAdmins: false,
            canTransfer: true, successorId: splitSam,
            members: [.init(userId: splitMe, role: "owner", displayName: "Alex"),
                      .init(userId: splitSam, role: "editor", displayName: "Sam"),
                      .init(userId: splitJo, role: "viewer", displayName: "Jo")]), of: list.id)
        let expires = SupabaseTimestamp.string(from: Date().addingTimeInterval(7 * 24 * 3600))
        InviteTokenStore.save("0123456789abcdef0123456789abcdef", forInvite: teamEditorLinkID)
        InviteTokenStore.remove(forInvite: teamViewerLinkID)
        SharedListSyncEngine.shared.seedInvitesForUITests([
            ShareInvite(id: teamEditorLinkID, listId: id, role: "editor", expiresAt: expires),
            ShareInvite(id: teamViewerLinkID, listId: id, role: "viewer", expiresAt: expires),
        ], of: list.id, me: splitMe)
        return list
    }

    /// A shared trip for the People sheet's membership tests (`sharesheettrip`: the account, Alex, owns it; `sharesheetadmin`:
    /// the account is Sam, a delegated admin). Members and the server's members state are seeded in memory.
    @MainActor static func teamTrip(in context: ModelContext, asAdmin: Bool, alone: Bool = false) -> ClearList {
        let existing = (try? context.fetch(FetchDescriptor<ClearList>())) ?? []
        for old in existing where old.name == teamTripName { context.delete(old) }
        let list = ClearList(name: teamTripName, emoji: "🧭", accentColorHex: "#2DD4BF")
        list.layout = TripLayout.itinerary
        let me = asAdmin ? splitSam : splitMe
        list.isSharedRemotely = true
        list.sharedAccountScope = UITestTripSeed.votesAccountScope
        list.shareRole = asAdmin ? "editor" : "owner"
        list.shareOwnerId = splitMe
        list.isPermanent = true
        context.insert(list)
        try? context.save()
        let id = list.id.uuidString
        let members: [MembersState.Member] = asAdmin
            ? [.init(userId: splitMe, role: "owner", displayName: "Alex"),
               .init(userId: splitSam, role: "editor", displayName: "Sam", isAdmin: true),
               .init(userId: splitMia, role: "editor", displayName: "Mia", isAdmin: true),
               .init(userId: splitJo, role: "editor", displayName: "Jo")]
            : [.init(userId: splitMe, role: "owner", displayName: "Alex"),
               .init(userId: splitSam, role: "editor", displayName: "Sam"),
               .init(userId: splitMia, role: "editor", displayName: "Mia", isAdmin: true),
               .init(userId: splitJo, role: "viewer", displayName: "Jo")]
        let state = MembersState(listId: id, ownerId: splitMe, isTrip: true, myRole: asAdmin ? "editor" : "owner",
                                 canManageMembers: true, canManageAdmins: !asAdmin, canTransfer: !asAdmin,
                                 successorId: alone ? nil : splitMia, members: alone ? [members[0]] : members)
        SharedListSyncEngine.shared.seedMembersForUITests(state.shareMembers, of: list.id)
        SharedListSyncEngine.shared.seedMembershipForUITests(state, of: list.id)
        SharedListSyncEngine.shared.seedInvitesForUITests([], of: list.id, me: me)
        return list
    }

    /// What the review shows for `receiptsplit`: milk, eggs and bread, £7.80.
    static var splitReceipt: ParsedReceipt {
        func item(_ name: String, _ price: Double) -> ParsedReceiptItem {
            ParsedReceiptItem(name: name, normalizedName: ProductName.canonical(name), emoji: "", category: .other, quantity: 1,
                              unitPrice: price, totalPrice: price, confidence: 0.95, needsReview: false)
        }
        return ParsedReceipt(storeName: splitReceiptStore, receiptDate: Date(), items: [item("Milk", 1.75), item("Eggs", 3.25), item("Bread", 2.80)],
                             subtotal: 7.80, tax: nil, total: 7.80, paymentMethod: "Card")
    }

    static func groceries(in context: ModelContext) -> ClearList? {
        let lists = (try? context.fetch(FetchDescriptor<ClearList>())) ?? []
        return lists.first { $0.name == StyleGallery.groceriesName } ?? lists.first { $0.listType == .grocery }
    }

    static let recipe = ParsedRecipe(
        name: "Lemon Herb Roast Chicken",
        imageURL: nil,
        servings: "4 servings",
        prepTime: "15 min",
        cookTime: "1 hr 20 min",
        ingredients: [
            "1 whole chicken (about 1.6 kg)",
            "2 lemons",
            "1 head of garlic",
            "A small bunch of thyme",
            "2 tbsp olive oil",
            "800 g new potatoes",
            "1 red onion",
            "Sea salt and black pepper",
        ],
        instructions: [
            "Heat the oven to 200°C (180°C fan). Halve the potatoes and onion and toss them in a roasting tin with half the oil.",
            "Halve one lemon and the garlic, push them inside the chicken with half the thyme, and sit the bird on the potatoes.",
            "Rub with the rest of the oil, zest the second lemon over the top, season and roast for 1 hr 20 min.",
            "Rest for 15 minutes before carving; squeeze over the juice of the zested lemon.",
        ],
        sourceURL: "https://www.example.com/recipes/lemon-herb-roast-chicken"
    )

    static let products: [ScannedProduct] = [
        ScannedProduct(barcode: "5000168001142",
                       product: BarcodeProductResult(name: "Heinz Baked Beanz", emoji: "🥫", category: .cannedPantry)),
        ScannedProduct(barcode: "5010029000016",
                       product: BarcodeProductResult(name: "Weetabix Original", emoji: "🥣", category: .cannedPantry)),
        ScannedProduct(barcode: "5000112548167",
                       product: BarcodeProductResult(name: "Coca-Cola Zero Sugar 330 ml", emoji: "🥤", category: .beverages)),
    ]

    /// A printed receipt, drawn: the text recognition reads it like a photo.
    @MainActor static var receiptPhoto: UIImage? {
        let lines = [
            ("SEMI SKIMMED MILK 2L", "1.65"), ("FREE RANGE EGGS 12", "3.20"), ("BABY SPINACH 200G", "1.50"),
            ("CHICKEN THIGHS 1KG", "5.50"), ("PENNE PASTA 500G", "0.95"), ("CHOPPED TOMATOES", "0.60"),
        ]
        let receipt = VStack(alignment: .leading, spacing: 10) {
            Text("TESCO EXPRESS").font(.system(size: 30, weight: .bold, design: .monospaced))
                .frame(maxWidth: .infinity)
            Text("24/10/2026 18:42").font(.system(size: 20, design: .monospaced))
                .frame(maxWidth: .infinity)
                .padding(.bottom, 14)
            ForEach(lines, id: \.0) { line in
                Text("\(line.0)  \(line.1)").font(.system(size: 22, design: .monospaced))
            }
            Text("TOTAL  13.40").font(.system(size: 24, weight: .bold, design: .monospaced))
                .padding(.top, 14)
            Text("VISA CONTACTLESS").font(.system(size: 20, design: .monospaced))
        }
        .foregroundStyle(.black)
        .padding(40)
        .frame(width: 560)
        .background(Color.white)
        return render(receipt)
    }

    /// A handwritten shopping list, drawn on a sticky note.
    @MainActor static var listPhoto: UIImage? {
        let note = VStack(alignment: .leading, spacing: 14) {
            ForEach(["Milk", "Eggs", "Bread", "Apples", "Pasta", "Tomatoes", "Coffee"], id: \.self) { item in
                Text("- \(item)").font(.custom("Noteworthy-Bold", size: 40))
            }
        }
        .foregroundStyle(Color(red: 0.12, green: 0.16, blue: 0.4))
        .padding(48)
        .frame(width: 520, alignment: .leading)
        .background(Color(red: 1, green: 0.95, blue: 0.62))
        return render(note)
    }

    @MainActor private static func render(_ view: some View) -> UIImage? {
        let renderer = ImageRenderer(content: view)
        renderer.scale = 2
        return renderer.uiImage
    }
}

/// Presents the fold gallery's screen over the app at launch.
struct FoldGalleryModifier: ViewModifier {
    @Environment(\.modelContext) private var modelContext
    @State private var page: GalleryPage?
    @State private var trip: ClearList?
    @State private var groceries: ClearList?
    @State private var together: CombinedShoppingSession?
    @State private var photo: UIImage?
    @State private var splitShop: ClearList?
    @State private var teamShop: ClearList?
    @State private var teamTrip: ClearList?

    func body(content: Content) -> some View {
        content
            .task {
                guard let screen = StyleGallery.screen, FoldGallery.screens.contains(screen) else { return }
                // After the style gallery has seeded its lists.
                try? await Task.sleep(for: .milliseconds(900))
                groceries = FoldGallery.groceries(in: modelContext)
                if screen.hasPrefix("trip") { trip = FoldGallery.trip(in: modelContext) }
                if screen == "triptogether", let trip {
                    together = CombinedShoppingSession(lists: [trip] + [groceries].compactMap { $0 })
                }
                if screen == "receiptread" { photo = FoldGallery.receiptPhoto }
                if screen == "receiptsplit" { splitShop = FoldGallery.splitShop(in: modelContext) }
                if screen == "sharesheet" { teamShop = FoldGallery.teamShop(in: modelContext) }
                if screen == "sharesheettrip" || screen == "sharesheetadmin" || screen == "sharesheetlast" {
                    teamTrip = FoldGallery.teamTrip(in: modelContext, asAdmin: screen == "sharesheetadmin", alone: screen == "sharesheetlast")
                }
                if screen == "listread" { photo = FoldGallery.listPhoto }
                page = GalleryPage(id: screen)
            }
            .fullScreenCover(item: Binding(
                get: { page.flatMap { Self.coversFullScreen.contains($0.id) ? $0 : nil } },
                set: { page = $0 }
            )) { page in
                screen(page.id)
            }
            .sheet(item: Binding(
                get: { page.flatMap { Self.coversFullScreen.contains($0.id) ? nil : $0 } },
                set: { page = $0 }
            )) { page in
                screen(page.id)
            }
    }

    /// Shopping Mode and the barcode scanner cover the screen, as in the app.
    private static let coversFullScreen: Set<String> = ["trip", "triptogether", "tripdone", "barcodescan",
                                                         "barcodefound", "foldlab"]

    @ViewBuilder private func screen(_ id: String) -> some View {
        switch id {
        case "trip", "tripdone":
            if let trip { ShoppingModeView(list: trip) }
        case "triptogether":
            if let together { CombinedShoppingModeView(session: together) }
        case "barcodescan":
            BarcodeScannerSheet { _ in }
        case "barcodefound":
            BarcodeScannerSheet(found: FoldGallery.products) { _ in }
        case "receiptscan", "receiptread":
            ReceiptScannerView(initialImage: photo, targetList: groceries)
        case "receiptsplit":
            if let splitShop {
                NavigationStack {
                    ReceiptReviewView(parsed: FoldGallery.splitReceipt, accentColor: Color(hex: "#2DD4BF"), targetList: splitShop)
                }
            }
        case "sharesheet":
            if let teamShop { ShareListSheet(list: teamShop) }
        case "sharesheettrip", "sharesheetadmin", "sharesheetlast":
            if let teamTrip { ShareListSheet(list: teamTrip) }
        case "listscan", "listread":
            OCRScanSheet(accentColor: Theme.current.accent, onAdd: { _ in }, initialImage: photo)
        case "recipeurl", "reciperead":
            if let groceries {
                RecipeImportSheet(list: groceries, recipe: id == "reciperead" ? FoldGallery.recipe : nil)
            }
        case "foldlab":
            if #available(iOS 27.1, *) { FoldLab() } else { Text("The fold lab needs iOS 27.1.") }
        default:
            EmptyView()
        }
    }
}

extension View {
    func foldGallery() -> some View { modifier(FoldGalleryModifier()) }
}

// MARK: - Lab

/// The raw arrangement and the reserved regions it reads, to check a pose on a
/// device (`-FoldLabStyle` picks the arrangement style).
@available(iOS 27.1, *)
private struct FoldLab: View {
    var body: some View {
        GeometryReader { proxy in
            ZStack {
                arrangement
                VStack(alignment: .leading) {
                    Text("size \(Int(proxy.size.width))x\(Int(proxy.size.height)) style \(FoldGallery.labStyle)")
                    ForEach(proxy.reservedRegions(kind: .division, options: .includeInactive)) { region in
                        Text("division \(describe(region.frame)) \(region.isActive ? "active" : "inactive")")
                    }
                    ForEach(proxy.reservedRegions(kind: .occlusion, options: .includeInactive)) { region in
                        Text("occlusion \(describe(region.frame)) \(region.isActive ? "active" : "inactive")")
                    }
                }
                .font(.system(size: 11, design: .monospaced))
                .padding(6)
                .background(.white.opacity(0.85))
                .foregroundStyle(.black)
            }
        }
        .ignoresSafeArea()
    }

    @ViewBuilder private var arrangement: some View {
        let base = ArrangementView {
            LabPane(name: "PRIMARY", color: .blue)
        } secondary: {
            LabPane(name: "SECONDARY", color: .orange)
        }
        switch FoldGallery.labStyle {
        case "fold":
            FoldArrangement { posture in
                LabPane(name: "PRIMARY \(posture)", color: .blue)
            } secondary: { posture in
                LabPane(name: "SECONDARY \(posture)", color: .orange)
            }
        case "overlayV": base.arrangementViewStyle(.overlay.axes(.vertical))
        case "split": base.arrangementViewStyle(.split)
        case "splitV": base.arrangementViewStyle(.split.axes(.vertical))
        default: base.arrangementViewStyle(.overlay)
        }
    }

    private func describe(_ rect: CGRect) -> String {
        "(\(Int(rect.minX)),\(Int(rect.minY)) \(Int(rect.width))x\(Int(rect.height)))"
    }
}

@available(iOS 27.1, *)
private struct LabPane: View {
    let name: String
    let color: Color
    @Environment(\.toolbarVerticalEdge) private var verticalEdge

    var body: some View {
        GeometryReader { proxy in
            let frame = proxy.frame(in: .global)
            VStack(alignment: .leading, spacing: 4) {
                Text(name).font(.title.bold())
                Text("frame \(Int(frame.minX)),\(Int(frame.minY)) \(Int(frame.width))x\(Int(frame.height))")
                Text("bar edge \(String(describing: verticalEdge))")
            }
            .font(.system(size: 12, design: .monospaced))
            .foregroundStyle(.white)
            .padding(20)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: name.hasPrefix("PRIMARY") ? .bottomTrailing : .topLeading)
            .background(color.opacity(0.8))
            .border(.black, width: 4)
        }
    }
}
#endif
