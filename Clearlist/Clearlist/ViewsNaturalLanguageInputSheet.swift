//
//  ViewsNaturalLanguageInputSheet.swift
//  Clearlist
//
//  Natural language input sheet — type or paste free-form text like
//  "stuff for tacos for 4" and get a structured list of items.
//

import SwiftUI
import Combine
import SwiftData

// MARK: - Natural Language Input Sheet

struct NaturalLanguageInputSheet: View {
    let targetList: ClearList

    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var modelContext

    @State private var inputText = ""
    @State private var parsedItems: [ParsedNLItem] = []
    @State private var selectedItems: Set<UUID> = []
    @State private var isParsing = false
    @State private var hasResults = false
    @State private var addedCount = 0
    @State private var errorMessage: String?

    @FocusState private var inputFocused: Bool

    private let accentColor = Color(hex: "#2DD4BF")

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                // Input area
                inputArea

                if isParsing {
                    ProgressView("Understanding your request...")
                        .padding(24)
                        .frame(maxHeight: .infinity)
                } else if hasResults {
                    resultsView
                } else {
                    suggestionsView
                }
            }
            .background(Color.systemGroupedBackground)
            .navigationTitle("Smart Add")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                #if canImport(UIKit)
                ToolbarItem(placement: .topBarLeading) {
                    Button("Cancel") { dismiss() }
                }
                ToolbarItem(placement: .topBarTrailing) {
                    if hasResults && !selectedItems.isEmpty {
                        Button("Add \(selectedItems.count)") { addSelectedItems() }
                            .fontWeight(.semibold)
                    }
                }
                #else
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    if hasResults && !selectedItems.isEmpty {
                        Button("Add \(selectedItems.count)") { addSelectedItems() }
                            .fontWeight(.semibold)
                    }
                }
                #endif
            }
            .overlay(alignment: .bottom) {
                if addedCount > 0 {
                    addedToast
                }
            }
        }
    }

    // MARK: Input Area

    private var inputArea: some View {
        VStack(spacing: 8) {
            HStack(alignment: .top) {
                TextField("e.g. \"stuff for tacos for 4 people\"", text: $inputText, axis: .vertical)
                    .focused($inputFocused)
                    .lineLimit(1...5)
                    .padding(12)
                    .background(Color.secondarySystemBackground, in: RoundedRectangle(cornerRadius: 10))

                Button {
                    parseInput()
                } label: {
                    Image(systemName: "sparkles")
                        .font(.system(size: 18, weight: .semibold))
                        .foregroundStyle(.white)
                        .frame(width: 44, height: 44)
                        .background(
                            inputText.isEmpty ? Color.gray : accentColor,
                            in: RoundedRectangle(cornerRadius: 10)
                        )
                }
                .disabled(inputText.isEmpty || isParsing)
            }

            if let error = errorMessage {
                Text(error)
                    .font(.caption)
                    .foregroundStyle(.red)
            }

            if !NaturalLanguageInputService.isAvailable {
                HStack(spacing: 4) {
                    Image(systemName: "info.circle")
                    Text("Basic mode — sign in or add an API key for AI-powered parsing")
                }
                .font(.system(size: 11))
                .foregroundStyle(.secondary)
            }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 8)
    }

    // MARK: Suggestions

    private var suggestionsView: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                VStack(alignment: .leading, spacing: 8) {
                    Text("Try something like:")
                        .font(.system(size: 14, weight: .semibold))
                        .foregroundStyle(.secondary)

                    ForEach(samplePrompts, id: \.self) { prompt in
                        Button {
                            inputText = prompt
                            parseInput()
                        } label: {
                            HStack {
                                Image(systemName: "sparkles")
                                    .font(.system(size: 12))
                                    .foregroundStyle(accentColor)
                                Text(prompt)
                                    .font(.system(size: 14))
                                    .foregroundStyle(.primary)
                                    .multilineTextAlignment(.leading)
                                Spacer()
                            }
                            .padding(10)
                            .background(Color.secondarySystemBackground, in: RoundedRectangle(cornerRadius: 8))
                        }
                        .buttonStyle(.plain)
                    }
                }
            }
            .padding(.horizontal, 16)
            .padding(.top, 12)
        }
    }

    // MARK: Results

    private var resultsView: some View {
        VStack(spacing: 8) {
            HStack {
                Text("\(parsedItems.count) items found")
                    .font(.system(size: 13, weight: .medium))
                    .foregroundStyle(.secondary)
                Spacer()
                Button(selectedItems.count == parsedItems.count ? "Deselect All" : "Select All") {
                    if selectedItems.count == parsedItems.count {
                        selectedItems.removeAll()
                    } else {
                        selectedItems = Set(parsedItems.map(\.id))
                    }
                }
                .font(.system(size: 13, weight: .medium))
                .foregroundStyle(accentColor)
            }
            .padding(.horizontal, 16)
            .padding(.top, 8)

            ScrollView {
                LazyVStack(spacing: 6) {
                    ForEach(parsedItems) { item in
                        parsedItemRow(item)
                    }
                }
                .padding(.horizontal, 16)
                .padding(.bottom, 80)
            }
        }
    }

    private func parsedItemRow(_ item: ParsedNLItem) -> some View {
        let isSelected = selectedItems.contains(item.id)
        return Button {
            withAnimation(.spring(response: 0.2)) {
                if isSelected {
                    _ = selectedItems.remove(item.id)
                } else {
                    _ = selectedItems.insert(item.id)
                }
            }
        } label: {
            HStack(spacing: 10) {
                Text(item.emoji)
                    .font(.title3)

                VStack(alignment: .leading, spacing: 1) {
                    Text(item.name.capitalized)
                        .font(.system(size: 15, weight: .medium))
                        .foregroundStyle(.primary)
                    HStack(spacing: 6) {
                        if item.quantity != 1 || item.unit != "each" {
                            Text("\(formatQuantity(item.quantity)) \(item.unit)")
                                .font(.system(size: 12))
                                .foregroundStyle(.secondary)
                        }
                        Text(AisleCategory(rawValue: item.category)?.displayName ?? item.category)
                            .font(.system(size: 11))
                            .foregroundStyle(accentColor)
                    }
                }

                Spacer()

                Image(systemName: isSelected ? "checkmark.circle.fill" : "circle")
                    .font(.title3)
                    .foregroundStyle(isSelected ? accentColor : .secondary)
            }
            .padding(10)
            .background(
                isSelected ? accentColor.opacity(0.08) : Color.secondarySystemBackground,
                in: RoundedRectangle(cornerRadius: 10)
            )
        }
        .buttonStyle(.plain)
    }

    // MARK: Actions

    private func parseInput() {
        inputFocused = false
        isParsing = true
        errorMessage = nil

        Task {
            do {
                let result = try await NaturalLanguageInputService.parse(inputText)
                parsedItems = result.items
                selectedItems = Set(result.items.map(\.id))
                hasResults = true
            } catch {
                errorMessage = "Failed to parse: \(error.localizedDescription)"
            }
            isParsing = false
        }
    }

    private func addSelectedItems() {
        EngagementTracker.shared.record(.interacted, for: .nlInputHint)
        let itemsToAdd = parsedItems.filter { selectedItems.contains($0.id) }

        for parsed in itemsToAdd {
            let category = AisleCategory(rawValue: parsed.category) ?? .other
            let item = ListItem(
                name: parsed.name.capitalized,
                emoji: parsed.emoji.isEmpty ? CustomEmojiService.bestEmoji(for: parsed.name, in: modelContext) : parsed.emoji,
                quantity: parsed.quantity,
                unit: parsed.unit,
                category: category
            )
            item.list = targetList
            modelContext.insert(item)
        }
        targetList.markAsUpdated()
        addedCount = itemsToAdd.count

        DispatchQueue.main.asyncAfter(deadline: .now() + 1.5) {
            dismiss()
        }
    }

    private func formatQuantity(_ qty: Double) -> String {
        let formatter = NumberFormatter()
        formatter.minimumFractionDigits = 0
        formatter.maximumFractionDigits = 1
        return formatter.string(from: NSNumber(value: qty)) ?? "\(qty)"
    }

    private var addedToast: some View {
        Text("\(addedCount) item\(addedCount == 1 ? "" : "s") added")
            .font(.system(size: 14, weight: .semibold))
            .foregroundStyle(.white)
            .padding(.horizontal, 20)
            .padding(.vertical, 10)
            .background(accentColor, in: Capsule())
            .shadow(color: .black.opacity(0.15), radius: 8, y: 4)
            .padding(.bottom, 16)
            .transition(.move(edge: .bottom).combined(with: .opacity))
    }

    private var samplePrompts: [String] {
        [
            "Ingredients for spaghetti bolognese for 4",
            "Weekly breakfast: eggs, milk, bread, butter, jam, cereal, orange juice",
            "BBQ party for 8 people",
            "Healthy meal prep for the week",
            "Baking supplies for chocolate chip cookies"
        ]
    }
}
