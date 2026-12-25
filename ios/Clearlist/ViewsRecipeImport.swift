//
//  ViewsRecipeImport.swift
//  Clearlist
//
//  Adding a recipe to the library from a link, pasted text, or pictures of its pages (ClearList V2 Phase 6). A link uses V1's
//  import and text is read on this device; the pages are read by the AI once the person has agreed, or on this device
//  (`RecipePages`). Each opens the editor filled in, and nothing is saved until Save. Words are OWNER REVIEW.
//
//  Identifiers: `recipe-import-link`, `recipe-import-text`, `recipe-import-continue`, `recipe-import-scan`, `recipe-import-photo`,
//  `recipe-import-file`, `recipe-import-remove-<n>`, `recipe-import-page-note`, `recipe-import-cancel`.
//

import PhotosUI
import SwiftUI
import UniformTypeIdentifiers
import VisionKit

struct RecipeImportFlow: View {
    enum Way: String, Identifiable {
        case link, text, photo
        var id: String { rawValue }
        var title: String {
            switch self {
            case .link: "From a Link"
            case .text: "From Pasted Text"
            case .photo: "From Photos or a File"
            }
        }
    }

    let way: Way
    var onSave: (Recipe) -> Void = { _ in }

    @Environment(\.dismiss) private var dismiss
    @State private var link = ""
    @State private var text = ""
    /// What is going on, said beside the spinner.
    @State private var working: String?
    @State private var task: Task<Void, Never>?
    @State private var errorText: String?
    @State private var draft: Draft?
    @State var pages = RecipePages()
    @State private var mover = RowMover()
    @State private var showFiles = false
    @State private var showScanner = false
    @State private var showNotice = false
    @State private var photos: [PhotosPickerItem] = []

    private struct Draft: Identifiable {
        let id = UUID()
        var base: RecipeDocument
        var form: RecipeForm
        var note: String?
    }

    var body: some View {
        let theme = Theme.current
        NavigationStack {
            PageScroll {
                if let errorText { PageNote(errorText, isWarning: true) }
                switch way {
                case .link:
                    PageSection("Recipe link", note: "ClearList reads the recipe from the page. You can check it before saving.") { linkField }
                case .text:
                    PageSection("Recipe text", note: "Paste the whole recipe. It's read on this device; nothing is sent. "
                        + "You can check it before saving.") { textField }
                case .photo: pageRows
                }
                if let working {
                    HStack(spacing: 10) { ProgressView(); Text(working).appFont(size: theme.noteSize).foregroundStyle(theme.textSecondary) }
                        .frame(maxWidth: .infinity)
                        .accessibilityElement(children: .combine)
                }
            }
            .pageFoot {
                PageButton(title: way == .text ? "Continue" : "Read Recipe", isPrimary: true) {
                    switch way {
                    case .link: fetch()
                    case .text: open(RecipeForm(RecipeTextDraft.read(text)))
                    case .photo: readPages()
                    }
                }
                .disabled(isEmpty || working != nil)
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
            RecipeEditorSheet(base: draft.base, form: draft.form, note: draft.note) { recipe in
                dismiss()
                onSave(recipe)
            }
        }
        .fileImporter(isPresented: $showFiles, allowedContentTypes: [.pdf, .image]) { result in
            guard case .success(let url) = result else { return }
            open { await RecipePages.pages(ofFile: url) }
        }
        .fullScreenCover(isPresented: $showScanner) {
            InboxDocumentScanner { scans in
                showScanner = false
                guard !scans.isEmpty else { return }
                open {
                    let found = await Task.detached { scans.compactMap(RecipePages.page) }.value
                    return (found, found.count)
                }
            }
            .ignoresSafeArea()
        }
        .onChange(of: photos) {
            guard !photos.isEmpty else { return }
            let picked = photos
            photos = []
            open { await Self.pages(from: picked) }
        }
        .alert(AIScanNotice.title, isPresented: $showNotice) {
            Button(AIScanNotice.continueButton) {
                pages.acceptNotice()
                readPages()
            }
            Button(AIScanNotice.onDeviceButton) { readPages(onDevice: true) }
            Button(AIScanNotice.cancelButton, role: .cancel) {}
        } message: {
            Text(AIScanNotice.recipeMessage)
        }
        .task { if way == .photo { await pages.refresh() } }
        .onDisappear { task?.cancel() }
    }

    private var isEmpty: Bool {
        way == .photo ? pages.pages.isEmpty : (way == .link ? link : text).trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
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

    @ViewBuilder private var pageRows: some View {
        let theme = Theme.current
        PageSection("Pages", note: pages.usesAI ? RecipePagesText.withAI : RecipePagesText.onDevice) {
            ForEach(Array(pages.pages.enumerated()), id: \.element.id) { index, page in
                HStack(spacing: 10) {
                    RowRemove(label: "page \(index + 1)") { withAnimation { pages.remove(page.id) } }
                        .accessibilityIdentifier("recipe-import-remove-\(index + 1)")
                    let shape = RoundedRectangle(cornerRadius: 6, style: .continuous)
                    Image(uiImage: page.image).resizable().scaledToFill()
                        .frame(width: 44, height: 56).clipShape(shape)
                        .overlay { shape.strokeBorder(theme.separator, lineWidth: 1) }
                        .accessibilityHidden(true)
                    Text("Page \(index + 1)").appFont(size: theme.bodySize, weight: theme.rowWeight).foregroundStyle(theme.text)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    RowGrip(label: "page \(index + 1)", id: page.id, mover: mover, ids: { pages.pages.map(\.id) }) {
                        pages.swap($0, $1)
                        return true
                    }
                }
                .padding(.vertical, 6)
                .movable(page.id, by: mover)
            }
            if pages.room > 0 {
                if VNDocumentCameraViewController.isSupported {
                    PageAction("Scan Pages", symbol: "doc.viewfinder") { showScanner = true }.accessibilityIdentifier("recipe-import-scan")
                }
                PhotosPicker(selection: $photos, maxSelectionCount: pages.room, selectionBehavior: .ordered, matching: .images) {
                    PageActionLabel(title: "Choose Photos", symbol: "photo.on.rectangle")
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("recipe-import-photo")
                PageAction("Choose a File", symbol: "doc") { showFiles = true }.accessibilityIdentifier("recipe-import-file")
            }
        }
        .disabled(working != nil)
        if pages.wasCut || pages.room == 0 {
            PageNote(pages.wasCut ? RecipePagesText.cut : RecipePagesText.full).accessibilityIdentifier("recipe-import-page-note")
        }
    }

    private func fetch() {
        let trimmed = link.trimmingCharacters(in: .whitespaces)
        let url = trimmed.hasPrefix("http") ? trimmed : "https://\(trimmed)"
        run("Reading the page…") {
            do {
                let document = try await RecipeImportService.importDocument(from: url)
                draft = Draft(base: document, form: RecipeForm(document))
            } catch { errorText = ErrorText.message(for: error) }
        }
    }

    private func readPages(onDevice: Bool = false) {
        run("Reading the pages…") {
            if !onDevice {
                if pages.status == nil { await pages.refresh() }
                if pages.needsNotice { showNotice = true; return }
            }
            let read = await pages.read(onDevice: onDevice)
            guard !Task.isCancelled else { return }
            if let read { open(read.form, note: read.note) } else { errorText = RecipePagesText.nothingRead }
        }
    }

    private func open(_ form: RecipeForm, note: String? = nil) {
        var base = RecipeDocument()
        // The words came from somewhere else, so it isn't marked as the person's own.
        base.source.typed = false
        draft = Draft(base: base, form: form, note: note)
    }

    private func open(_ found: @escaping () async -> (pages: [RecipePages.Page], total: Int)) {
        run("Adding…") {
            let (new, total) = await found()
            if new.isEmpty { errorText = RecipePagesText.notOpened } else { withAnimation { pages.add(new, of: total) } }
        }
    }

    private func run(_ what: String, _ work: @escaping () async -> Void) {
        working = what
        errorText = nil
        task = Task {
            await work()
            working = nil
        }
    }

    private static func pages(from picked: [PhotosPickerItem]) async -> (pages: [RecipePages.Page], total: Int) {
        var found: [RecipePages.Page] = []
        for item in picked {
            guard let photo = try? await item.loadTransferable(type: InboxPickedPhoto.self) else { continue }
            found += await RecipePages.pages(ofFile: photo.url).pages
            try? FileManager.default.removeItem(at: photo.url)
        }
        return (found, found.count)
    }
}
