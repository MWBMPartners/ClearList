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

    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var modelContext

    @State private var showEmojiPicker    = false
    @State private var showDeleteConfirm  = false
    @State private var showPhotoPicker    = false
    @State private var priceString        = ""
    @State private var itemStats: ItemStats?
    /// Name and emoji as they were when the sheet opened: an emptied name is
    /// restored on dismiss, and a changed emoji is remembered for the name.
    @State private var originalName: String?
    @State private var originalEmoji = ""

    private var isReadOnly: Bool {
        !ListViewSafety.isAvailable(item, in: modelContext) || item.list?.isSharedViewer == true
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

    // MARK: Body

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
            ScrollView {
                VStack(spacing: 24) {
                    headerSection
                        .disabled(isReadOnly)
                    photoSection
                        .disabled(isReadOnly)
                    quickDetailsSection
                        .disabled(isReadOnly)
                    if let stats = itemStats {
                        purchaseIntelligenceSection(stats)
                    }
                    notesSection
                        .disabled(isReadOnly)
                    recurringSection
                        .disabled(isReadOnly)
                    metadataSection
                    if !isReadOnly { deleteSection }
                }
                .padding(.horizontal, 16)
                .padding(.top, 8)
                .padding(.bottom, 32)
            }
            .navigationTitle("Item Details")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            .keyboardDoneButton()
            #endif
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                        .fontWeight(.semibold)
                        .foregroundStyle(accentColor)
                }
            }
            .sheet(isPresented: $showEmojiPicker, onDismiss: rememberEmojiChoice) {
                if ListViewSafety.isAvailable(item, in: modelContext) {
                    EmojiPickerSheet(selectedEmoji: editableBinding(\.emoji))
                }
            }
            #if canImport(UIKit)
            .sheet(isPresented: $showPhotoPicker) {
                ImagePicker { image in
                    guard !isReadOnly else { return }
                    item.photoData = image.compressedJPEG(maxBytes: 1_048_576, initialQuality: 0.6)
                }
            }
            #endif
            .confirmationDialog(
                "Delete \"\(item.name)\"?",
                isPresented: $showDeleteConfirm,
                titleVisibility: .visible
            ) {
                Button("Delete Item", role: .destructive) {
                    guard !isReadOnly else { return }
                    SharedListSyncEngine.shared.itemWillBeDeleted(item)   // before removeItem nils item.list
                    item.list?.removeItem(item)
                    modelContext.delete(item)
                    dismiss()
                }
            }
            .onAppear {
                guard originalName == nil, ListViewSafety.isAvailable(item, in: modelContext) else { return }
                originalName = item.name
                originalEmoji = item.emoji
                if let price = item.estimatedPrice, price > 0 {
                    priceString = String(format: "%.2f", price)
                }
            }
            .task {
                guard ListViewSafety.isAvailable(item, in: modelContext) else { return }
                let name = ReceiptScannerService.publicNormalizeName(item.name)
                itemStats = AnalyticsService.itemStats(normalizedName: name, in: modelContext)
            }
            .onDisappear(perform: restoreEmptiedName)
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
    }

    // MARK: - Header

    private var headerSection: some View {
        VStack(spacing: 12) {
            // Emoji
            Button { showEmojiPicker = true } label: {
                Text(item.emoji)
                    .font(.system(size: 64))
                    .frame(width: 88, height: 88)
                    .background(
                        accentColor.opacity(0.12),
                        in: RoundedRectangle(cornerRadius: 20, style: .continuous)
                    )
                    .overlay(alignment: .bottomTrailing) {
                        Image(systemName: "pencil.circle.fill")
                            .font(.system(size: 20))
                            .foregroundStyle(accentColor)
                            .background(Color.systemBackground, in: Circle())
                            .offset(x: 4, y: 4)
                    }
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Change Emoji")

            // Name
            TextField("Item name", text: editableBinding(\.name))
                .font(.system(size: 24, weight: .bold))
                .multilineTextAlignment(.center)
                .submitLabel(.done)
        }
        .padding(.top, 8)
    }

    // MARK: - Photo

    private var photoSection: some View {
        Group {
            if let photoData = item.photoData {
                #if canImport(UIKit)
                if let uiImage = UIImage(data: photoData) {
                    ZStack(alignment: .topTrailing) {
                        Image(uiImage: uiImage)
                            .resizable()
                            .scaledToFill()
                            .frame(maxWidth: .infinity)
                            .frame(height: 200)
                            .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))

                        Button {
                            guard !isReadOnly else { return }
                            item.photoData = nil
                        } label: {
                            Image(systemName: "xmark.circle.fill")
                                .font(.system(size: 24))
                                .foregroundStyle(.white)
                                .shadow(radius: 4)
                                .frame(width: 44, height: 44)
                                .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Remove Photo")
                        .padding(2)
                    }
                }
                #endif
            } else {
                #if canImport(UIKit)
                Button { showPhotoPicker = true } label: {
                    HStack(spacing: 8) {
                        Image(systemName: "camera.fill")
                            .font(.system(size: 15))
                        Text("Add Photo")
                            .font(.system(size: 15, weight: .medium))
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

    private var quickDetailsSection: some View {
        VStack(spacing: 0) {
            sectionHeader("Details")

            VStack(spacing: 12) {
                // Quantity stepper
                HStack(spacing: 0) {
                    Text("Quantity")
                        .font(.system(size: 15))
                        .foregroundStyle(.secondary)

                    Spacer()

                    Button {
                        guard !isReadOnly else { return }
                        let newVal = max(0, item.quantity - quantityStep)
                        item.quantity = (newVal * 100).rounded() / 100
                    } label: {
                        Image(systemName: "minus.circle.fill")
                            .font(.system(size: 28))
                            .foregroundStyle(item.quantity <= 0 ? Color.systemGray4 : accentColor)
                            .frame(width: 44, height: 44)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .disabled(item.quantity <= 0)
                    .accessibilityLabel("Decrease Quantity")

                    Text(quantityDisplayText)
                        .font(.system(size: 20, weight: .bold, design: .rounded))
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
                            .font(.system(size: 28))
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
                        .font(.system(size: 15))
                        .foregroundStyle(.secondary)
                    Spacer()
                    Picker("Unit", selection: editableBinding(\.unit)) {
                        ForEach(ItemUnit.allCases) { unit in
                            Text(unit.displayName).tag(unit.rawValue)
                        }
                    }
                    .labelsHidden()
                }

                Divider()

                // Category picker
                HStack {
                    Text("Category")
                        .font(.system(size: 15))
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
                        .font(.system(size: 15))
                        .foregroundStyle(.secondary)
                    Spacer()
                    HStack(spacing: 4) {
                        Text(currencySymbol)
                            .foregroundStyle(.secondary)
                        TextField("0.00", text: $priceString)
                            #if canImport(UIKit)
                            .keyboardType(.decimalPad)
                            #endif
                            .frame(width: 70)
                            .multilineTextAlignment(.trailing)
                            .onChange(of: priceString) {
                                guard !isReadOnly else { return }
                                if priceString.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                                    item.estimatedPrice = nil
                                } else if let price = CurrencyFormat.parseInput(priceString), price >= 0 {
                                    item.estimatedPrice = price
                                }
                            }
                    }
                }
            }
            .padding(16)
            .background(Color.secondarySystemBackground, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        }
    }

    // MARK: - Purchase Intelligence

    private func purchaseIntelligenceSection(_ stats: ItemStats) -> some View {
        VStack(spacing: 0) {
            sectionHeader("Purchase Intelligence")

            VStack(spacing: 12) {
                statRow(label: "Avg. Price", value: formatPrice(stats.averagePrice))
                Divider()
                statRow(label: "Price Range", value: "\(formatPrice(stats.minPrice)) – \(formatPrice(stats.maxPrice))")
                Divider()
                statRow(label: "Times Purchased", value: "\(stats.purchaseCount)")
                Divider()
                statRow(label: "Total Spend", value: formatPrice(stats.totalSpend))
                if let store = stats.cheapestStore {
                    Divider()
                    statRow(label: "Cheapest At", value: store)
                }
                if let days = stats.averageDaysBetween, days > 0 {
                    Divider()
                    statRow(label: "Buy Every", value: "\(Int(days.rounded())) days")
                }
            }
            .padding(16)
            .background(Color.secondarySystemBackground, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        }
    }

    private func statRow(label: String, value: String) -> some View {
        HStack {
            Text(label)
                .font(.system(size: 14))
                .foregroundStyle(.secondary)
            Spacer()
            Text(value)
                .font(.system(size: 14, weight: .semibold))
        }
    }

    // MARK: - Notes

    private var notesSection: some View {
        VStack(spacing: 0) {
            sectionHeader("Notes")

            TextField("Add a note…", text: Binding(
                get: { ListViewSafety.isAvailable(item, in: modelContext) ? item.notes ?? "" : "" },
                set: { if !isReadOnly { item.notes = $0.isEmpty ? nil : $0 } }
            ), axis: .vertical)
            .lineLimit(3...6)
            .font(.system(size: 15))
            .padding(16)
            .background(Color.secondarySystemBackground, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        }
    }

    // MARK: - Recurring

    private var recurringSection: some View {
        VStack(spacing: 0) {
            sectionHeader("Recurring")

            VStack(spacing: 12) {
                Toggle("Repeat this item", isOn: editableBinding(\.isRecurring))
                    .tint(accentColor)
                    .onChange(of: item.isRecurring) {
                        if !isReadOnly && item.isRecurring && item.recurringInterval == nil {
                            item.recurringInterval = .weekly
                        }
                    }

                if item.isRecurring {
                    Divider()
                    HStack {
                        Text("Interval")
                            .font(.system(size: 15))
                            .foregroundStyle(.secondary)
                        Spacer()
                        Picker("Interval", selection: recurringIntervalBinding) {
                            ForEach(RecurringInterval.allCases) { interval in
                                Text(interval.displayName).tag(interval)
                            }
                        }
                        .labelsHidden()
                    }
                }
            }
            .padding(16)
            .background(Color.secondarySystemBackground, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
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
                    metadataRow(label: "Added by", value: addedBy)
                }
            }
            .padding(16)
            .background(Color.secondarySystemBackground, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        }
    }

    private func metadataRow(label: String, value: String) -> some View {
        HStack {
            Text(label)
                .font(.system(size: 13))
                .foregroundStyle(.tertiary)
            Spacer()
            Text(value)
                .font(.system(size: 13))
                .foregroundStyle(.secondary)
        }
    }

    // MARK: - Delete

    private var deleteSection: some View {
        Button(role: .destructive) {
            showDeleteConfirm = true
        } label: {
            Label("Delete Item", systemImage: "trash")
                .font(.system(size: 15, weight: .medium))
                .frame(maxWidth: .infinity)
                .padding(.vertical, 14)
        }
        .background(Color.secondarySystemBackground, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
    }

    // MARK: - Helpers

    private func sectionHeader(_ title: String) -> some View {
        Text(title)
            .font(.system(size: 13, weight: .semibold))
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

    private var quantityDisplayText: String {
        item.quantity.formatted(.number.precision(.fractionLength(0...2)))
    }

    private var currencySymbol: String {
        CurrencyFormat.symbol
    }

    private func formatPrice(_ value: Double) -> String {
        value.asCurrency
    }

    private var trimmedName: String {
        item.name.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    /// A cleared name is never saved: put the original back when the sheet closes.
    private func restoreEmptiedName() {
        guard !isReadOnly, trimmedName.isEmpty, let originalName else { return }
        item.name = originalName
    }

    /// Saves a newly picked emoji as the user's choice for this item name, so
    /// future adds of the same item use it instead of the dictionary emoji.
    private func rememberEmojiChoice() {
        guard !isReadOnly, item.emoji != originalEmoji else { return }
        let name = trimmedName.isEmpty ? originalName ?? "" : trimmedName
        CustomEmojiService.saveMapping(itemName: name, emoji: item.emoji, in: modelContext)
        originalEmoji = item.emoji
    }

    private var recurringIntervalBinding: Binding<RecurringInterval> {
        Binding(
            get: { ListViewSafety.isAvailable(item, in: modelContext) ? item.recurringInterval ?? .weekly : .weekly },
            set: { if !isReadOnly { item.recurringInterval = $0 } }
        )
    }
}

// MARK: - Image Picker (UIKit)

#if canImport(UIKit)
private struct ImagePicker: UIViewControllerRepresentable {
    let onImagePicked: (UIImage) -> Void

    func makeUIViewController(context: Context) -> UIImagePickerController {
        let picker = UIImagePickerController()
        picker.sourceType = .photoLibrary
        picker.delegate = context.coordinator
        return picker
    }

    func updateUIViewController(_ uiViewController: UIImagePickerController, context: Context) {}

    func makeCoordinator() -> Coordinator {
        Coordinator(onImagePicked: onImagePicked)
    }

    final class Coordinator: NSObject, UIImagePickerControllerDelegate, UINavigationControllerDelegate {
        let onImagePicked: (UIImage) -> Void

        init(onImagePicked: @escaping (UIImage) -> Void) {
            self.onImagePicked = onImagePicked
        }

        func imagePickerController(_ picker: UIImagePickerController,
                                   didFinishPickingMediaWithInfo info: [UIImagePickerController.InfoKey: Any]) {
            if let image = info[.editedImage] as? UIImage ?? info[.originalImage] as? UIImage {
                onImagePicked(image)
            }
            picker.dismiss(animated: true)
        }

        func imagePickerControllerDidCancel(_ picker: UIImagePickerController) {
            picker.dismiss(animated: true)
        }
    }
}
#endif

// MARK: - Preview

#Preview("Item Detail Sheet") {
    let item = ListItem(
        name: "Cheddar Cheese",
        emoji: "🧀",
        quantity: 2,
        unit: "each",
        category: .dairy,
        notes: "Get the mature kind",
        estimatedPrice: 4.50,
        isRecurring: true,
        recurringInterval: .weekly
    )
    return ItemDetailSheet(item: item, accentColor: .green)
        .modelContainer(for: ListItem.self, inMemory: true)
}
