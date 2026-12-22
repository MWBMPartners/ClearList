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
            List {
                if let errorText {
                    Section { Text(errorText).appFont(size: 13).foregroundStyle(Color.warningText) }.styledRow()
                }
                switch way {
                case .link: linkSection
                case .text: textSection
                case .photo: photoSection
                }
            }
            .styledList()
            .navigationTitle(way.title)
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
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

    private var linkSection: some View {
        Section {
            TextField("Recipe link", text: $link, prompt: Text("https://example.com/recipe"))
                #if canImport(UIKit)
                .keyboardType(.URL)
                .textInputAutocapitalization(.never)
                #endif
                .autocorrectionDisabled()
                .frame(minHeight: 44)
                .accessibilityIdentifier("recipe-import-link")
            continueButton("Read Recipe", disabled: link.trimmingCharacters(in: .whitespaces).isEmpty) { fetch() }
        } footer: {
            Text("ClearList reads the recipe from the page. You can check it before saving.").sectionNote()
        }
        .styledRow()
    }

    private var textSection: some View {
        Section {
            TextEditor(text: $text)
                .frame(minHeight: 220)
                .scrollContentBackground(.hidden)
                .accessibilityLabel("Recipe text")
                .accessibilityIdentifier("recipe-import-text")
            continueButton("Continue", disabled: text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty) {
                open(RecipeTextDraft.read(text))
            }
        } footer: {
            Text("Paste the whole recipe. It's read on this device; nothing is sent. You can check it before saving.").sectionNote()
        }
        .styledRow()
    }

    private var photoSection: some View {
        Section {
            PhotosPicker(selection: $photo, matching: .images) { Label("Choose a Photo", systemImage: "photo") }
                .frame(minHeight: 44)
                .disabled(working)
                .accessibilityIdentifier("recipe-import-photo")
            Button { showFiles = true } label: { Label("Choose a File", systemImage: "doc") }
                .frame(minHeight: 44)
                .disabled(working)
                .accessibilityIdentifier("recipe-import-file")
            if working { ProgressView().frame(maxWidth: .infinity).accessibilityLabel("Reading") }
        } footer: {
            Text("A PDF or a picture of a recipe. It's read on this device; nothing is sent. Check what was read before saving.").sectionNote()
        }
        .styledRow()
    }

    private func continueButton(_ title: String, disabled: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack {
                Text(title).appFont(size: 16, weight: .semibold)
                if working { Spacer(); ProgressView().accessibilityLabel("Reading") }
            }
        }
        .frame(minHeight: 44)
        .disabled(disabled || working)
        .accessibilityIdentifier("recipe-import-continue")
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
