//
//  ViewsRecipeImport.swift
//  Clearlist
//
//  Adding a recipe to the library from a link, pasted text, a photo or a file (ClearList V2 Phase 6). A link uses V1's
//  import; text, photos and files are read on this device and nothing is sent. Each opens the editor filled in, and
//  nothing is saved until Save. The AI way in stays the Smart Inbox, with its own consent. Words are OWNER REVIEW.
//
//  Identifiers: `recipe-import-link`, `recipe-import-text`, `recipe-import-continue`, `recipe-import-file`,
//  `recipe-import-photo`, `recipe-import-cancel`.
//

import PhotosUI
import SwiftUI
import UniformTypeIdentifiers

struct RecipeImportFlow: View {
    enum Way: String, Identifiable {
        case link, text, photo
        var id: String { rawValue }
        var title: String {
            switch self {
            case .link: "From a Link"
            case .text: "From Pasted Text"
            case .photo: "From a Photo or File"
            }
        }
    }

    let way: Way
    var onSave: (Recipe) -> Void = { _ in }

    @Environment(\.dismiss) private var dismiss
    @State private var link = ""
    @State private var text = ""
    @State private var working = false
    @State private var errorText: String?
    @State private var draft: Draft?
    @State private var showFiles = false
    @State private var photo: PhotosPickerItem?

    private struct Draft: Identifiable {
        let id = UUID()
        var base: RecipeDocument
        var form: RecipeForm
    }

    var body: some View {
        let theme = Theme.current
        NavigationStack {
            PageScroll {
                if let errorText { PageNote(errorText, isWarning: true) }
                PageSection(way == .link ? "Recipe link" : way == .text ? "Recipe text" : "Photo or file", note: note) {
                    switch way {
                    case .link: linkField
                    case .text: textField
                    case .photo: photoRows
                    }
                }
                if working { ProgressView().frame(maxWidth: .infinity).accessibilityLabel("Reading") }
            }
            .pageFoot(isShown: way != .photo) {
                let isEmpty = (way == .link ? link : text).trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                PageButton(title: way == .link ? "Read Recipe" : "Continue", isPrimary: true) {
                    if way == .link { fetch() } else { open(RecipeTextDraft.read(text)) }
                }
                .disabled(isEmpty || working)
                .accessibilityIdentifier("recipe-import-continue")
            }
            .navigationTitle(way.title)
            .inlineTitle()
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    BarButton("Cancel", systemImage: "xmark") { dismiss() }.accessibilityIdentifier("recipe-import-cancel")
                }
            }
        }
        .tint(theme.accent)
        .appStyled()
        .sheet(item: $draft) { draft in
            RecipeEditorSheet(base: draft.base, form: draft.form) { recipe in
                dismiss()
                onSave(recipe)
            }
        }
        .fileImporter(isPresented: $showFiles, allowedContentTypes: [.pdf, .image]) { result in
            guard case .success(let url) = result else { return }
            read { await Self.text(ofFile: url) }
        }
        .onChange(of: photo) {
            guard let photo else { return }
            self.photo = nil
            read { await Self.text(ofPhoto: photo) }
        }
    }

    private var note: String {
        switch way {
        case .link: "ClearList reads the recipe from the page. You can check it before saving."
        case .text: "Paste the whole recipe. It's read on this device; nothing is sent. You can check it before saving."
        case .photo: "A PDF or a picture of a recipe. It's read on this device; nothing is sent. Check what was read before saving."
        }
    }

    private var linkField: some View {
        TextField("Recipe link", text: $link, prompt: Text("https://example.com/recipe"))
            .urlKeyboard()
            .autocorrectionDisabled()
            .appFont(size: Theme.current.bodySize)
            .frame(minHeight: Theme.current.rowHeight)
            .accessibilityIdentifier("recipe-import-link")
    }

    private var textField: some View {
        TextEditor(text: $text)
            .appFont(size: Theme.current.bodySize)
            .frame(minHeight: 260)
            .scrollContentBackground(.hidden)
            .padding(.horizontal, -5)   // the editor's own inset
            .padding(.vertical, 8)
            .overlay(alignment: .topLeading) {
                if text.isEmpty {
                    Text("Tomato Pasta, 200 g spaghetti…").appFont(size: Theme.current.bodySize).foregroundStyle(Theme.current.textTertiary)
                        .padding(.vertical, 16).allowsHitTesting(false).accessibilityHidden(true)
                }
            }
            .accessibilityLabel("Recipe text")
            .accessibilityIdentifier("recipe-import-text")
    }

    @ViewBuilder private var photoRows: some View {
        PhotosPicker(selection: $photo, matching: .images) { PageActionLabel(title: "Choose a Photo", symbol: "photo") }
            .buttonStyle(.plain)
            .disabled(working)
            .accessibilityIdentifier("recipe-import-photo")
        PageAction("Choose a File", symbol: "doc") { showFiles = true }
            .disabled(working)
            .accessibilityIdentifier("recipe-import-file")
    }

    private func fetch() {
        let trimmed = link.trimmingCharacters(in: .whitespaces)
        let url = trimmed.hasPrefix("http") ? trimmed : "https://\(trimmed)"
        working = true
        errorText = nil
        Task {
            defer { working = false }
            do {
                let document = try await RecipeImportService.importDocument(from: url)
                draft = Draft(base: document, form: RecipeForm(document))
            } catch { errorText = ErrorText.message(for: error) }
        }
    }

    private func open(_ read: RecipeTextDraft) {
        var base = RecipeDocument()
        // The words came from somewhere else, so it isn't marked as the person's own.
        base.source.typed = false
        draft = Draft(base: base, form: RecipeForm(read))
    }

    private func read(_ source: @escaping () async -> String?) {
        working = true
        errorText = nil
        Task {
            defer { working = false }
            guard let found = await source(), !found.isEmpty else {
                errorText = "No text could be read from that. Try a clearer picture, or paste the text."
                return
            }
            open(RecipeTextDraft.read(found))
        }
    }

    private static func text(ofFile url: URL) async -> String? {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        let mime = UTType(filenameExtension: url.pathExtension)?.preferredMIMEType ?? ""
        guard !InboxCaptureTemp.isTooLarge(url) else { return nil }
        return await InboxOCR.read(url, mime: mime).text
    }

    private static func text(ofPhoto item: PhotosPickerItem) async -> String? {
        guard let photo = try? await item.loadTransferable(type: InboxPickedPhoto.self) else { return nil }
        defer { try? FileManager.default.removeItem(at: photo.url) }
        return await InboxOCR.read(photo.url, mime: photo.type.preferredMIMEType ?? "image/jpeg").text
    }
}
