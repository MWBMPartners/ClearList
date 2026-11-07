//
//  ViewsItemLinkSection.swift
//  Clearlist
//
//  The Link section of Item Details: add, paste, edit, open, copy and remove
//  an item's https link, with a preview card (picture, title, price) when the
//  link-preview function has one. Loading is silent; a failed preview just
//  doesn't appear.
//

import SwiftUI

struct ItemLinkSection: View {
    @Binding var link: String?
    let accentColor: Color
    let isReadOnly: Bool
    let onOpen: (URL) -> Void

    @State private var isEditing = false
    @State private var draft = ""
    @State private var showsError = false
    @FocusState private var fieldFocused: Bool

    var body: some View {
        if link != nil || !isReadOnly {
            VStack(spacing: 0) {
                Text("Link")
                    .font(.app(size: 13, weight: .semibold))
                    .textCase(.uppercase)
                    .foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.bottom, 6)
                    .accessibilityAddTraits(.isHeader)
                content
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(16)
                    .background(Theme.current.field, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            }
            .task(id: link) {
                if let link { _ = await LinkPreviews.shared.load(link).value }
            }
        }
    }

    @ViewBuilder
    private var content: some View {
        if isEditing && !isReadOnly {
            editor
        } else if let link {
            linkRow(link)
        } else {
            Button(action: beginEditing) {
                Label("Add Link", systemImage: "link")
                    .font(.app(size: 15, weight: .medium))
                    .foregroundStyle(accentColor)
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 14)
                    .background(
                        accentColor.opacity(0.08),
                        in: RoundedRectangle(cornerRadius: 12, style: .continuous)
                    )
            }
            .buttonStyle(.plain)
            .accessibilityIdentifier("item-link-add")
        }
    }

    // MARK: Editing

    private var editor: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 8) {
                TextField("Paste or type a link", text: $draft)
                    .font(.app(size: 16))
                    .textContentType(.URL)
                    #if canImport(UIKit)
                    .keyboardType(.URL)
                    .textInputAutocapitalization(.never)
                    #endif
                    .autocorrectionDisabled()
                    .submitLabel(.done)
                    .focused($fieldFocused)
                    .onSubmit(commit)
                    .accessibilityIdentifier("item-link-field")
                PasteButton(payloadType: String.self) { strings in
                    guard let pasted = strings.first else { return }
                    Task { @MainActor in
                        draft = pasted
                        commit()
                    }
                }
                .labelStyle(.iconOnly)
                .accessibilityIdentifier("item-link-paste")
            }
            if showsError {
                Text("Enter a link starting with https://")
                    .font(.app(size: 13))
                    .foregroundStyle(.red)
                    .accessibilityIdentifier("item-link-error")
            }
        }
        .onAppear { fieldFocused = true }
        .onChange(of: fieldFocused) { _, focused in
            // Done on the keyboard, or tapping away, commits what was typed;
            // an emptied field removes the link (a new, empty one just waits,
            // so Paste still lands).
            if !focused, isEditing, !draft.isEmpty || link != nil { commit() }
        }
    }

    private func beginEditing() {
        draft = ""
        showsError = false
        isEditing = true
    }

    private func commit() {
        switch LinkURL.edit(draft) {
        case .clear:
            link = nil
            isEditing = false
            showsError = false
        case .set(let normalized):
            link = normalized
            isEditing = false
            showsError = false
        case .invalid:
            showsError = true
        }
    }

    // MARK: Has a link

    @ViewBuilder
    private func linkRow(_ link: String) -> some View {
        let host = LinkURL.displayHost(link) ?? link
        let url = LinkURL.openURL(link)
        VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: 10) {
                icon(for: link)
                VStack(alignment: .leading, spacing: 2) {
                    Text(host)
                        .font(.app(size: 15, weight: .semibold))
                        .lineLimit(1)
                    Text(link)
                        .font(.app(size: 13))
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                        .truncationMode(.middle)
                }
                Spacer(minLength: 0)
                if let url {
                    Button { onOpen(url) } label: {
                        Image(systemName: "arrow.up.right.square")
                            .font(.app(size: 18))
                            .foregroundStyle(accentColor)
                            .frame(width: 44, height: 44)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Open Link")
                    .accessibilityIdentifier("item-link-open")
                }
                Menu {
                    if !isReadOnly {
                        Button {
                            draft = link
                            showsError = false
                            isEditing = true
                        } label: { Label("Edit Link", systemImage: "pencil") }
                    }
                    Button { OutgoingShare.copy(link) } label: {
                        Label("Copy Link", systemImage: "doc.on.doc")
                    }
                    if !isReadOnly {
                        Button(role: .destructive) {
                            self.link = nil
                            isEditing = false
                        } label: { Label("Remove Link", systemImage: "trash") }
                    }
                } label: {
                    Image(systemName: "ellipsis.circle")
                        .font(.app(size: 18))
                        .foregroundStyle(.secondary)
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .accessibilityLabel("Link Options")
                .accessibilityIdentifier("item-link-menu")
            }
            if let url, let preview = LinkPreviews.shared.previews[link] {
                LinkPreviewCard(preview: preview, accentColor: accentColor) { onOpen(url) }
            }
        }
    }

    @ViewBuilder
    private func icon(for link: String) -> some View {
        #if canImport(UIKit)
        if let image = LinkPreviews.shared.iconImage(for: link) {
            Image(uiImage: image)
                .resizable()
                .frame(width: 20, height: 20)
                .clipShape(RoundedRectangle(cornerRadius: 4, style: .continuous))
                .accessibilityHidden(true)
        } else {
            Image(systemName: "link").font(.app(size: 16)).foregroundStyle(.secondary)
                .frame(width: 20).accessibilityHidden(true)
        }
        #else
        Image(systemName: "link").font(.app(size: 16)).foregroundStyle(.secondary)
            .frame(width: 20).accessibilityHidden(true)
        #endif
    }
}

/// The page's picture, title and price; tapping it opens the link.
struct LinkPreviewCard: View {
    let preview: LinkPreview
    let accentColor: Color
    let onOpen: () -> Void

    /// The picture, fetched only from a public https link and downsampled;
    /// absent (no placeholder) when there is none or it fails. Loaded by a task
    /// on the card itself, which always exists (a task on a view that is empty
    /// until the picture arrives would never start).
    @State private var picture: CGImage?

    var body: some View {
        Button(action: onOpen) {
            VStack(alignment: .leading, spacing: 8) {
                if let picture {
                    Image(decorative: picture, scale: 1)
                        .resizable()
                        .scaledToFill()
                        .frame(maxWidth: .infinity)
                        .frame(height: 160)
                        .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                        .accessibilityHidden(true)
                }
                Text(preview.title)
                    .font(.app(size: 15, weight: .semibold))
                    .foregroundStyle(Theme.current.text)
                    .lineLimit(3)
                    .multilineTextAlignment(.leading)
                if let price = preview.price {
                    Text(MinorUnits.text(price.amountMinor, code: price.currency))
                        .font(.app(size: 15, weight: .semibold))
                        .foregroundStyle(accentColor)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isLink)
        .accessibilityHint("Opens the page")
        .accessibilityIdentifier("item-link-preview")
        .task(id: preview.imageURL) {
            picture = nil
            guard let imageURL = preview.imageURL else { return }
            picture = await LinkImageLoader.image(for: imageURL)
        }
    }
}
