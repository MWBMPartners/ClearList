//
//  ViewsItemDetailSheet.swift
//  Clearlist
//
//  Rich item detail / edit sheet.
//  Opened by tapping an item row in ListDetailView.
//

import SwiftUI
import SwiftData
import Combine

// MARK: - Item Detail Sheet

struct ItemDetailSheet: View {
    @Bindable var item: ListItem
    let accentColor: Color
    /// Who it can go to; empty hides the row (personal lists nobody shares).
    var people: [AssignablePerson] = []
    var onAssign: (AssignablePerson?) -> Void = { _ in }
    /// Shows the sheet read-only whatever the list's role says (a plan in an archived trip).
    var forceReadOnly = false
    /// Asked once the sheet has settled: true opens with the name field focused and its text
    /// selected (Rename from the list). A closure, because the list sets that request in the
    /// same update that presents the sheet.
    var startsRenaming: () -> Bool = { false }
    /// Deletes the item with the list's own Undo toast (the swipe's way). Without it (a trip's plan, which has no
    /// Undo) the button asks first, as it always did.
    var onDelete: ((ListItem) -> Void)?

    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var modelContext

    @State private var showEmojiPicker    = false
    @State private var showDeleteConfirm  = false
    @State private var showPhotoPicker    = false
    @State private var priceString        = ""
    @State private var itemStats: ItemStats?
    /// The name as it was when the sheet opened: an emptied name is restored on dismiss.
    @State private var originalName: String?
    #if canImport(UIKit)
    /// `photoData` decoded off the main actor, refreshed only when the data changes.
    @State private var photo: UIImage?
    #endif

    private var isReadOnly: Bool {
        forceReadOnly || !ListViewSafety.isAvailable(item, in: modelContext) || item.list?.isSharedViewer == true
    }

    /// The item's emoji as it shows: one someone chose, else none (an emoji
    /// the app once added by itself reads as none, and picking replaces it).
    /// A pick is remembered for the item's name at once, so the same item gets
    /// it when added again; removing it forgets it.
    private var chosenEmojiBinding: Binding<String> {
        Binding(get: {
            ListViewSafety.isAvailable(item, in: modelContext) ? ItemEmoji.shown(for: item) ?? "" : ""
        }, set: { value in
            guard !isReadOnly, ListViewSafety.isAvailable(item, in: modelContext) else { return }
            let name = trimmedName.isEmpty ? originalName ?? item.name : trimmedName
            if value.isEmpty {
                CustomEmojiService.removeMapping(itemName: name, in: modelContext)
            } else {
                CustomEmojiService.saveMapping(itemName: name, emoji: value, in: modelContext)
            }
            item.emoji = value
        })
    }

    private func editableBinding<Value>(_ keyPath: ReferenceWritableKeyPath<ListItem, Value>) -> Binding<Value> {
        let previousValue = item[keyPath: keyPath]
        return Binding(get: {
            ListViewSafety.isAvailable(item, in: modelContext) ? item[keyPath: keyPath] : previousValue
        }, set: { value in
            guard !isReadOnly else { return }
            item[keyPath: keyPath] = value
        })
    }

    /// The name field wraps long names (vertical axis), where Return would insert a newline. Return ends editing instead and
    /// no newline is ever stored, however it arrives (typed, pasted).
    private var nameBinding: Binding<String> {
        let base = editableBinding(\.name)
        return Binding(get: { base.wrappedValue }, set: { value in
            guard value.contains(where: \.isNewline) else { base.wrappedValue = value; return }
            base.wrappedValue = value.split(whereSeparator: \.isNewline).joined(separator: " ")
            nameFocused = false
        })
    }

    private static let notesScrollID = "item-notes-field"
    @FocusState private var notesFocused: Bool
    @State private var linkTarget: LinkTarget?
    @State private var notesSelection: TextSelection?
    @FocusState private var nameFocused: Bool
    @State private var nameSelection: TextSelection?
    @State private var capture = InboxCaptureModel()
    @State private var details = ItemDetailsModel()
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    // MARK: Body

    /// The price field is the main item's: a row that shows another has none of its own (V2 A12).
    private var priced: ListItem { item.priced }

    var body: some View {
        Group {
            if ListViewSafety.isAvailable(item, in: modelContext) {
                editorContent
            } else {
                Color.clear.onAppear { dismiss() }
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: ModelContext.didSave).receive(on: RunLoop.main)) { _ in
            if !ListViewSafety.isAvailable(item, in: modelContext) { dismiss() }
        }
    }

    private var editorContent: some View {
        NavigationStack {
            ScrollViewReader { proxy in
                ScrollView {
                    VStack(spacing: 24) {
                        headerSection
                            .disabled(isReadOnly)
                        photoSection
                            .disabled(isReadOnly)
                        if V2Flags.shell() && !isReadOnly {
                            SmartCaptureButton(model: capture, origin: InboxOrigin(item), titled: true)
                                .padding(.horizontal, 14)
                                .styledCard()
                        }
                        ItemLinkSection(link: editableBinding(\.link), baseline: editableBinding(\.linkPriceBaseline),
                                        accentColor: accentColor,
                                        ink: Theme.current.listColors(item.list?.accentColorHex ?? "#8E8E93").ink,
                                        isReadOnly: isReadOnly) {
                            linkTarget = LinkTarget(url: $0)
                        }
                        if item.isPlan {
                            PlanDetailsSection(item: item)
                                .disabled(isReadOnly)
                            if V2Flags.shell() && (!isReadOnly || !item.details.isEmpty) {
                                VStack(spacing: 0) {
                                    sectionHeader("More Details")
                                    detailsBlock
                                        .padding(16)
                                        .background(Theme.current.field, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                                }
                            }
                        } else {
                            quickDetailsSection
                            if let stats = itemStats {
                                purchaseIntelligenceSection(stats)
                            }
                        }
                        notesSection
                            .disabled(isReadOnly)
                        if V2Flags.shell() { ItemPlacesSection(item: item, readOnly: isReadOnly) }
                        metadataSection
                        if !isReadOnly { deleteSection }
                    }
                    .padding(.horizontal, 16)
                    .padding(.top, 8)
                    .padding(.bottom, 32)
                }
                .scrollDismissesKeyboard(.interactively)
                .onChange(of: notesFocused) { _, _ in followNotesCaret(proxy) }
                .onChange(of: item.notes) { _, _ in followNotesCaret(proxy) }
                .onChange(of: notesSelection) { _, _ in followNotesCaret(proxy) }
                // The keyboard and its Done bar arrive after focus; scroll again once the inset grows.
                .onGeometryChange(for: CGFloat.self) { $0.safeAreaInsets.bottom } action: { _ in
                    followNotesCaret(proxy)
                }
            }
            .stage { $0
                .navigationTitle("Item Details")
                #if canImport(UIKit)
                .navigationBarTitleDisplayMode(.inline)
                .keyboardDoneButton()
                #endif
                .barsStayPut()
                .toolbar {
                    ToolbarItem(placement: .confirmationAction) {
                        BarButton("Done", systemImage: "checkmark") { dismiss() }
                            .fontWeight(.semibold)
                            .foregroundStyle(accentColor)
                    }
                }
                .linkPresenter($linkTarget)
                // A detail that went to the item's price (or its Undo) shows in the price field.
                .onChange(of: priced.estimatedPrice) { _, price in
                    guard CurrencyFormat.parseInput(priceString) != price else { return }
                    priceString = price.map {
                        String(format: "%.2f", $0).replacingOccurrences(of: ".", with: Locale.current.decimalSeparator ?? ".")
                    } ?? ""
                }
            }
            .stage { $0
                .smartCapture(capture)
                .modifier(ItemDetailsPresentations(item: item, model: details))
                .sheet(isPresented: $showEmojiPicker) {
                    if ListViewSafety.isAvailable(item, in: modelContext) {
                        EmojiPickerSheet(selectedEmoji: chosenEmojiBinding)
                    }
                }
                #if canImport(UIKit)
                .sheet(isPresented: $showPhotoPicker) {
                    ImagePickerView { image in
                        showPhotoPicker = false
                        guard let image, !isReadOnly else { return }
                        Task {
                            // Downscale + encode off the main actor; the item may be gone by then.
                            let data = await image.receiptUploadJPEG(maxDimension: 1600, maxBytes: 1_048_576)
                            guard let data, !isReadOnly else { return }
                            item.photoData = data
                        }
                    }
                }
                .task(id: item.photoData) {
                    guard ListViewSafety.isAvailable(item, in: modelContext), let data = item.photoData else {
                        photo = nil
                        return
                    }
                    let decoded = await Task.detached(priority: .userInitiated) {
                        UIImage(data: data)?.preparingForDisplay()
                    }.value
                    // A newer photo (or its removal) restarted this task; don't show the old one.
                    if !Task.isCancelled { photo = decoded }
                }
                #endif
                .confirmationDialog(
                    "Delete \u{201C}\(item.name)\u{201D}?",
                    isPresented: $showDeleteConfirm,
                    titleVisibility: .visible
                ) {
                    Button("Delete Item", role: .destructive) {
                        guard !isReadOnly else { return }
                        SharedListSyncEngine.shared.itemWillBeDeleted(item)   // before removeItem nils item.list
                        ItemPlaces.handOver([item], in: modelContext)
                        item.list?.removeItem(item)
                        modelContext.delete(item)
                        dismiss()
                    }
                }
                #if DEBUG
                .task {
                    guard StyleGallery.screen == "emoji" else { return }
                    try? await Task.sleep(for: .milliseconds(600))
                    showEmojiPicker = true
                }
                #endif
            }
            .stage { $0
                .onAppear {
                    guard originalName == nil, ListViewSafety.isAvailable(item, in: modelContext) else { return }
                    originalName = item.name
                    Task { @MainActor in
                        try? await Task.sleep(for: .milliseconds(800))   // after the sheet has settled
                        if startsRenaming() { beginRenaming() }
                    }
                    if let price = priced.estimatedPrice, price > 0 {
                        // Seed with the locale's decimal separator so the field matches
                        // what the decimal pad produces (e.g. "4,50" in comma locales),
                        // instead of a dot the user can't reproduce or cleanly edit.
                        let separator = Locale.current.decimalSeparator ?? "."
                        priceString = String(format: "%.2f", price).replacingOccurrences(of: ".", with: separator)
                    }
                }
                .task {
                    guard ListViewSafety.isAvailable(item, in: modelContext) else { return }
                    let name = ProductName.canonical(item.name)
                    itemStats = AnalyticsService.itemStats(normalizedName: name, in: modelContext)
                }
                .onDisappear {
                    restoreEmptiedName()
                    // A changed due date (or anything else) re-arms this device's reminders.
                    let context = modelContext
                    Task { await NotificationService.shared.refreshDueReminders(in: context) }
                }
            }
            .presentationDetents([.medium, .large])
            .presentationDragIndicator(.visible)
            }
    }

    // MARK: - Header

    private var headerSection: some View {
        VStack(spacing: 12) {
            // Emoji
            Button { showEmojiPicker = true } label: {
                Group {
                    if let emoji = ItemEmoji.shown(for: item) {
                        Text(emoji).font(.app(size: 52))
                    } else {
                        Image(systemName: "face.smiling")
                            .font(.app(size: 30, weight: .light))
                            .foregroundStyle(accentColor)
                    }
                }
                .frame(width: 76, height: 76)
                .background(accentColor.opacity(0.12), in: RoundedRectangle(cornerRadius: 20, style: .continuous))
                .overlay(alignment: .bottomTrailing) {
                    Image(systemName: ItemEmoji.shown(for: item) == nil ? "plus.circle.fill" : "pencil.circle.fill")
                        .font(.app(size: 20))
                        .foregroundStyle(accentColor)
                        .background(Theme.current.surface, in: Circle())
                        .offset(x: 4, y: 4)
                }
            }
            .buttonStyle(.plain)
            .disabled(isReadOnly)
            .accessibilityLabel(ItemEmoji.shown(for: item) == nil ? "Add Emoji" : "Change Emoji")
            .accessibilityValue(ItemEmoji.shown(for: item) ?? "None")
            .accessibilityIdentifier("item-emoji")

            // Name
            HStack(spacing: 4) {
                // A hidden copy of the name sizes the field to its text, so the pencil sits right
                // after the name and the pair stays centred; a long name fills the row (the
                // pencil keeps its own room) and the field scrolls as before.
                Text(item.name.isEmpty ? "Item name" : item.name)
                    .appFont(size: 24, weight: .bold)
                    .lineLimit(1...3)
                    .multilineTextAlignment(.center)
                    .padding(.horizontal, 4)
                    .hidden()
                    .accessibilityHidden(true)
                    .overlay {
                        TextField("Item name", text: nameBinding, selection: $nameSelection, axis: .vertical)
                            .lineLimit(1...3)
                            .appFont(size: 24, weight: .bold)
                            .multilineTextAlignment(.center)
                            .submitLabel(.done)
                            .focused($nameFocused)
                            .accessibilityIdentifier("item-name-field")
                    }
                if !isReadOnly {
                    Button(action: beginRenaming) {
                        Image(systemName: "pencil")
                            .font(.app(size: 16, weight: .semibold))
                            .foregroundStyle(accentColor)
                            .frame(width: 32, height: 32)
                            // 6 pt all round makes the tap target 44 × 44 (the HIG minimum) without a bigger glyph.
                            .padding(6)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Rename")
                    .accessibilityIdentifier("item-name-edit")
                }
            }
        }
        .padding(.top, 8)
    }

    /// Focuses the name and selects all of it, so typing replaces it. The selection is set
    /// once the field has focus (set earlier it is dropped).
    private func beginRenaming() {
        guard !isReadOnly, ListViewSafety.isAvailable(item, in: modelContext) else { return }
        nameFocused = true
        Task { @MainActor in
            try? await Task.sleep(for: .milliseconds(150))
            guard nameFocused, !isReadOnly, ListViewSafety.isAvailable(item, in: modelContext) else { return }
            let name = item.name
            nameSelection = TextSelection(range: name.startIndex..<name.endIndex)
        }
    }

    // MARK: - Photo

    private var photoSection: some View {
        Group {
            if item.photoData != nil {
                #if canImport(UIKit)
                ZStack(alignment: .topTrailing) {
                    Group {
                        if let photo {
                            Image(uiImage: photo)
                                .resizable()
                                .scaledToFill()
                        } else {
                            Theme.current.field   // while decoding
                        }
                    }
                    .frame(maxWidth: .infinity)
                    .frame(height: 200)
                    .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))

                    Button {
                        guard !isReadOnly else { return }
                        item.photoData = nil
                    } label: {
                        Image(systemName: "xmark.circle.fill")
                            .font(.app(size: 24))
                            .foregroundStyle(.white)
                            .shadow(radius: 4)
                            .frame(width: 44, height: 44)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Remove Photo")
                    .padding(2)
                }
                #endif
            } else {
                #if canImport(UIKit)
                Button { showPhotoPicker = true } label: {
                    HStack(spacing: 8) {
                        Image(systemName: "camera.fill")
                            .appFont(size: 15)
                        Text("Add Photo")
                            .appFont(size: 15, weight: .medium)
                    }
                    .foregroundStyle(accentColor)
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 14)
                    .background(
                        accentColor.opacity(0.08),
                        in: RoundedRectangle(cornerRadius: 12, style: .continuous)
                    )
                }
                .buttonStyle(.plain)
                #endif
            }
        }
    }

    // MARK: - Quick Details

    /// When it should be done by; the person it's for is reminded at that time.
    private var dueRow: some View {
        VStack(spacing: 8) {
            Toggle(isOn: Binding(
                get: { item.dueDate != nil },
                set: { on in
                    guard !isReadOnly else { return }
                    item.dueDate = on ? (item.dueDate ?? Self.defaultDue()) : nil
                }
            )) {
                Text("Due")
                    .appFont(size: 15)
                    .foregroundStyle(.secondary)
            }
            .tint(accentColor)
            .accessibilityIdentifier("item-due-toggle")
            if item.dueDate != nil {
                DatePicker("Due By", selection: Binding(
                    get: { ListViewSafety.isAvailable(item, in: modelContext) ? item.dueDate ?? Self.defaultDue() : Self.defaultDue() },
                    set: { value in
                        guard !isReadOnly else { return }
                        item.dueDate = value
                    }
                ))
                    .appFont(size: 15)
                    .foregroundStyle(.secondary)
            }
        }
        .disabled(isReadOnly)
    }

    /// 6 pm today, or tomorrow once that's passed.
    static func defaultDue(now: Date = .now, calendar: Calendar = .current) -> Date {
        let today = calendar.date(bySettingHour: 18, minute: 0, second: 0, of: now) ?? now
        return today > now ? today : calendar.date(byAdding: .day, value: 1, to: today) ?? today
    }

    private var assigneeRow: some View {
        let current = item.assigneeKey.flatMap { key in people.first { $0.id == key } }
        return HStack(spacing: 0) {
            Text("Who's Getting It")
                .appFont(size: 15)
                .foregroundStyle(.secondary)
            Spacer()
            Menu {
                ForEach(people) { person in
                    Button { onAssign(person) } label: {
                        if current?.id == person.id {
                            Label(person.displayName, systemImage: "checkmark")
                        } else {
                            Text(person.displayName)
                        }
                    }
                }
                if current != nil {
                    Divider()
                    Button(role: .destructive) { onAssign(nil) } label: {
                        Label("Nobody", systemImage: "person.slash")
                    }
                }
            } label: {
                HStack(spacing: 6) {
                    if let current {
                        PersonAvatar(person: current, size: 22)
                        Text(current.displayName)
                            .foregroundStyle(.primary)
                    } else {
                        Text("Nobody yet")
                            .foregroundStyle(.secondary)
                    }
                    Image(systemName: "chevron.up.chevron.down")
                        .appFont(size: 11, weight: .semibold)
                        .foregroundStyle(.secondary)
                }
                .appFont(size: 15, weight: .medium)
                .frame(minHeight: 44)
            }
            .disabled(isReadOnly)
            .accessibilityIdentifier("item-assignee")
        }
    }

    private var quickDetailsSection: some View {
        VStack(spacing: 0) {
            sectionHeader("Details")

            VStack(spacing: 12) {
            // What the item holds comes first; an item with nothing extra has only Add Detail.
            if V2Flags.shell() {
                detailsBlock
                Divider()
            }
            VStack(spacing: 12) {
                if !people.isEmpty { assigneeRow }
                dueRow

                // Quantity stepper
                HStack(spacing: 0) {
                    Text("Quantity")
                        .appFont(size: 15)
                        .foregroundStyle(.secondary)

                    Spacer()

                    Button {
                        guard !isReadOnly else { return }
                        let newVal = max(0, item.quantity - quantityStep)
                        item.quantity = (newVal * 100).rounded() / 100
                    } label: {
                        Image(systemName: "minus.circle.fill")
                            .font(.app(size: 28))
                            .foregroundStyle(item.quantity <= 0 ? Color.systemGray4 : accentColor)
                            .frame(width: 44, height: 44)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .disabled(item.quantity <= 0)
                    .accessibilityLabel("Decrease Quantity")

                    Text(QuantityFormat.number(item.quantity))
                        .appFont(size: 20, weight: .bold, design: .rounded)
                        .monospacedDigit()
                        .contentTransition(.numericText())
                        .animation(.snappy, value: item.quantity)
                        .frame(minWidth: 44)

                    Button {
                        guard !isReadOnly else { return }
                        let newVal = item.quantity + quantityStep
                        item.quantity = (newVal * 100).rounded() / 100
                    } label: {
                        Image(systemName: "plus.circle.fill")
                            .font(.app(size: 28))
                            .foregroundStyle(accentColor)
                            .frame(width: 44, height: 44)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Increase Quantity")
                }

                Divider()

                // Unit picker
                HStack {
                    Text("Unit")
                        .appFont(size: 15)
                        .foregroundStyle(.secondary)
                    Spacer()
                    Picker("Unit", selection: editableBinding(\.unit)) {
                        ForEach(Self.unitOptions(current: item.unit), id: \.tag) { option in
                            Text(option.label).tag(option.tag)
                        }
                    }
                    .labelsHidden()
                }

                Divider()

                // Category picker
                HStack {
                    Text("Category")
                        .appFont(size: 15)
                        .foregroundStyle(.secondary)
                    Spacer()
                    Picker("Category", selection: editableBinding(\.category)) {
                        ForEach(AisleCategory.allCases) { cat in
                            Text("\(cat.emoji)  \(cat.displayName)").tag(cat)
                        }
                    }
                    .labelsHidden()
                }

                Divider()

                // Price
                HStack {
                    Text("Estimated Price")
                        .appFont(size: 15)
                        .foregroundStyle(.secondary)
                    Spacer()
                    HStack(spacing: 4) {
                        Text(CurrencyFormat.symbol)
                            .foregroundStyle(.secondary)
                        TextField("0.00", text: $priceString)
                            #if canImport(UIKit)
                            .keyboardType(.decimalPad)
                            #endif
                            .accessibilityLabel("Estimated Price")
                            .frame(minWidth: 70)
                            .fixedSize(horizontal: true, vertical: false)
                            .multilineTextAlignment(.trailing)
                            .onChange(of: priceString) {
                                guard !isReadOnly else { return }
                                if priceString.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                                    priced.estimatedPrice = nil
                                } else if let price = CurrencyFormat.parseInput(priceString), price >= 0 {
                                    priced.estimatedPrice = price
                                }
                            }
                    }
                }
            }
            .disabled(isReadOnly)
            }
            .padding(16)
            .background(Theme.current.field, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        }
    }

    private var detailsBlock: some View {
        VStack(alignment: .leading, spacing: 10) {
            ItemDetailsBlock(item: item, model: details, accent: accentColor, readOnly: isReadOnly) {
                linkTarget = LinkTarget(url: $0)
            }
            ItemWhenWhere(item: item, model: details, accent: accentColor, readOnly: isReadOnly)
        }
    }

    // MARK: - Price History

    private func purchaseIntelligenceSection(_ stats: ItemStats) -> some View {
        VStack(spacing: 0) {
            sectionHeader("Price History")

            VStack(spacing: 12) {
                statRow(label: "Average Price", value: stats.averagePrice.asCurrency)
                Divider()
                statRow(label: "Price Range", value: "\(stats.minPrice.asCurrency) – \(stats.maxPrice.asCurrency)")
                Divider()
                statRow(label: "Times Purchased", value: "\(stats.purchaseCount)")
                Divider()
                statRow(label: "Total Spend", value: stats.totalSpend.asCurrency)
                if let store = stats.cheapestStore {
                    Divider()
                    statRow(label: "Cheapest At", value: store)
                }
                if let interval = Self.purchaseIntervalText(stats.averageDaysBetween) {
                    Divider()
                    statRow(label: "Buy Every", value: interval)
                }
            }
            .padding(16)
            .background(Theme.current.field, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        }
    }

    private func statRow(label: String, value: String) -> some View {
        HStack {
            Text(label)
                .appFont(size: 14)
                .foregroundStyle(.secondary)
            Spacer()
            Text(value)
                .appFont(size: 14, weight: .semibold)
        }
    }

    // MARK: - Notes

    private var notesSection: some View {
        VStack(spacing: 0) {
            sectionHeader("Notes")

            TextField("Add a note…", text: Binding(
                get: { ListViewSafety.isAvailable(item, in: modelContext) ? item.notes ?? "" : "" },
                set: { if !isReadOnly { item.notes = $0.isEmpty ? nil : $0 } }
            ), selection: $notesSelection, axis: .vertical)
            .lineLimit(3...)
            .focused($notesFocused)
            .accessibilityIdentifier("item-notes")
            .appFont(size: 15)
            .padding(16)
            .background(Theme.current.field, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            // A marker over the field's last line; scrolling to it keeps the end of the text visible.
            .overlay(alignment: .bottom) {
                Color.clear.frame(height: 48).id(Self.notesScrollID).allowsHitTesting(false)
            }
        }
    }

    /// True when the notes caret sits at the end of the text, where the keyboard would cover it.
    private var notesCaretAtEnd: Bool {
        guard let selection = notesSelection,
              case .selection(let range) = selection.indices else { return false }
        let text = item.notes ?? ""
        return range.isEmpty && range.upperBound == text.endIndex
    }

    /// Scrolls the notes field just far enough to show its end, only while the caret is there.
    /// Edits elsewhere in the text are left to the system's own caret-follow.
    private func followNotesCaret(_ proxy: ScrollViewProxy) {
        guard notesFocused, notesCaretAtEnd else { return }
        scrollNotesIntoView(proxy)
    }

    private func scrollNotesIntoView(_ proxy: ScrollViewProxy) {
        if reduceMotion {
            proxy.scrollTo(Self.notesScrollID, anchor: nil)
        } else {
            withAnimation(.easeOut(duration: 0.15)) {
                proxy.scrollTo(Self.notesScrollID, anchor: nil)
            }
        }
    }

    // MARK: - Metadata

    private var metadataSection: some View {
        VStack(spacing: 0) {
            sectionHeader("Info")

            VStack(spacing: 8) {
                metadataRow(label: "Created", value: item.createdAt.formatted(date: .abbreviated, time: .shortened))
                if let checkedAt = item.checkedAt {
                    metadataRow(label: "Collected", value: checkedAt.formatted(date: .abbreviated, time: .shortened))
                }
                if let addedBy = item.addedBy {
                    metadataRow(label: "Added By", value: addedBy)
                }
            }
            .padding(16)
            .background(Theme.current.field, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        }
    }

    private func metadataRow(label: String, value: String) -> some View {
        HStack {
            // Secondary, not tertiary: tertiary at 13 pt is too faint to read.
            Text(label)
                .appFont(size: 13)
                .foregroundStyle(.secondary)
            Spacer()
            Text(value)
                .appFont(size: 13)
                .foregroundStyle(.secondary)
        }
    }

    // MARK: - Delete

    /// What the list's rules let this person remove (docs/groups/DESIGN.md D20); every item on a personal list.
    private var canRemoveByRules: Bool {
        guard let list = item.list else { return true }
        return SharedListSyncEngine.shared.canRemove(item, from: list)
    }

    @ViewBuilder
    private var deleteSection: some View {
        if canRemoveByRules { deleteButton } else {
            Text(ItemRules.deleteRefusal)   // OWNER REVIEW
                .appFont(size: 12)
                .foregroundStyle(.secondary)
                .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    private var deleteButton: some View {
        Button(role: .destructive) {
            if let onDelete {
                guard !isReadOnly else { return }
                onDelete(item)
                dismiss()
            } else {
                showDeleteConfirm = true
            }
        } label: {
            Label("Delete Item", systemImage: "trash")
                .appFont(size: 15, weight: .medium)
                .frame(maxWidth: .infinity)
                .padding(.vertical, 14)
        }
        .background(Theme.current.field, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
    }

    // MARK: - Helpers

    private func sectionHeader(_ title: String) -> some View {
        Text(title)
            .appFont(size: 13, weight: .semibold)
            .textCase(.uppercase)
            .foregroundStyle(.secondary)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.bottom, 6)
    }

    private var quantityStep: Double {
        switch ItemUnit(rawValue: item.unit) {
        case .kg, .lb, .L: return 0.5
        default:            return 1
        }
    }

    private var trimmedName: String {
        item.name.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    /// A cleared name is never saved: put the original back when the sheet closes.
    private func restoreEmptiedName() {
        guard !isReadOnly, trimmedName.isEmpty, let originalName else { return }
        item.name = originalName
    }

    /// Unit picker entries: every unit the app knows, plus the item's own unit
    /// when it is one the app doesn't list (synced from the web, or remembered
    /// from a receipt), so the picker always has a tag matching its selection.
    static func unitOptions(current: String) -> [(tag: String, label: String)] {
        var options = ItemUnit.allCases.map { (tag: $0.rawValue, label: $0.displayName) }
        if !options.contains(where: { $0.tag == current }) {
            options.insert((tag: current, label: current.isEmpty ? "None" : current), at: 0)
        }
        return options
    }

    /// "N days" for the average gap between purchases; nil unless the gap is a
    /// usable number of days (a stored NaN or huge value must not reach `Int()`).
    static func purchaseIntervalText(_ days: Double?) -> String? {
        guard let days, days.isFinite, days > 0 else { return nil }
        guard let whole = Int(exactly: days.rounded()), (1...36_500).contains(whole) else { return nil }
        return String(AttributedString(localized: "^[\(whole) day](inflect: true)").characters)
    }
}


// MARK: - Preview

#Preview("Item Detail Sheet") {
    let item = ListItem(
        name: "Cheddar Cheese",
        emoji: "🧀",
        quantity: 2,
        unit: "each",
        category: .dairy,
        notes: "Get the mature kind",
        estimatedPrice: 4.50
    )
    return ItemDetailSheet(item: item, accentColor: .green)
        .modelContainer(for: ListItem.self, inMemory: true)
}

