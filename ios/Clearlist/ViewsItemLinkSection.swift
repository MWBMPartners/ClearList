//
//  ViewsItemLinkSection.swift
//  Clearlist
//
//  The Link section of Item Details: add, paste, edit, open, copy and remove
//  an item's https link, with a preview card (picture, title and price) when the
//  link-preview function has one, and the price check (Check Price Now, the price when added). Loading is silent; a failed preview just
//  doesn't appear.
//

import SwiftUI

struct ItemLinkSection: View {
    @Binding var link: String?
    /// The price the link's page had when it was added (writes go through the sheet's editable binding).
    @Binding var baseline: LinkPriceBaseline?
    let accentColor: Color
    /// The list's colour as text (`ListColors.ink`): its base shade is 2.4–4.4:1 on white for light colours.
    let ink: Color
    let isReadOnly: Bool
    let onOpen: (URL) -> Void

    @State private var isEditing = false
    @State private var draft = ""
    @State private var showsError = false
    /// The link this section committed: only such a link may get a baseline from its loaded preview (§2.4 rule 2).
    @State private var committedLink: String?
    /// The record whose check saved the starting price in this presentation (reopened later, it reads as "same").
    @State private var savedStartingPriceAt: Date?
    /// Moves on when a cooldown ends, so the button re-enables.
    @State private var clock = Date()
    @FocusState private var fieldFocused: Bool

    var body: some View {
        if link != nil || !isReadOnly {
            VStack(spacing: 0) {
                Text("Link")
                    .appFont(size: 13, weight: .semibold)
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
                guard let link else { return }
                let preview = await LinkPreviews.shared.load(link).value
                saveCommittedLinkPrice(preview, link: link)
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
                    .appFont(size: 15, weight: .medium)
                    .foregroundStyle(ink)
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
                    .appFont(size: 16)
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
                    .appFont(size: 13)
                    .foregroundStyle(Color.warningText)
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
            baseline = LinkPriceRules.baselineAfterLinkChange(from: link, to: nil, existing: baseline)
            link = nil
            committedLink = nil
            isEditing = false
            showsError = false
        case .set(let normalized):
            baseline = LinkPriceRules.baselineAfterLinkChange(from: link, to: normalized, existing: baseline)
            link = normalized
            committedLink = normalized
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
                        .appFont(size: 15, weight: .semibold)
                        .lineLimit(1)
                    Text(link)
                        .appFont(size: 13)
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
                        // The destructive one, last and on its own.
                        Divider()
                        Button(role: .destructive) {
                            baseline = nil
                            self.link = nil
                            committedLink = nil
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
                LinkPreviewCard(preview: preview, ink: ink) { onOpen(url) }
            }
            if !isEditing { priceBlock(link) }
        }
    }

    // MARK: Price check (M9e §5.2 to §5.7)

    private func saveCommittedLinkPrice(_ preview: LinkPreview?, link: String) {
        guard let baseline = LinkPriceRules.toSaveAfterCommit(
            committedLink: committedLink, price: preview?.price, link: link, fetchedAt: LinkPreviews.shared.fetchedAt(link),
            now: Date(), existing: baseline, itemLink: self.link, isEditable: !isReadOnly
        ) else { return }
        self.baseline = baseline
    }

    @ViewBuilder
    private func priceBlock(_ link: String) -> some View {
        let previews = LinkPreviews.shared
        let applying = baseline.flatMap { $0.applies(to: link) ? $0 : nil }
        let record = previews.lastCheck(link)
        if applying != nil || previews.canFetch {
            VStack(alignment: .leading, spacing: 8) {
                if let record {
                    resultView(record, link: link)
                } else if let applying {
                    Text(LinkPriceText.baselineLine(applying))
                        .appFont(size: 13)
                        .foregroundStyle(.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityIdentifier("item-link-price-baseline")
                }
                if previews.canFetch { checkButton(link, record: record, checking: previews.isChecking(link)) }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .task(id: record?.at) { await waitOutCooldown(of: record) }
        }
    }

    @ViewBuilder
    private func resultView(_ record: LinkPriceCheckRecord, link: String) -> some View {
        if case .preview(let preview, _) = record.fetch {
            let comparison = LinkPriceCheck.compare(baseline: baseline, link: link, current: preview.price)
            let lines = LinkPriceText.lines(comparison, current: preview.price, isEditable: !isReadOnly,
                                            startingPriceSaved: savedStartingPriceAt == record.at)
            VStack(alignment: .leading, spacing: 4) {
                Text(lines.first)
                    .appFont(size: 15, weight: .semibold)
                if let second = lines.second {
                    HStack(alignment: .firstTextBaseline, spacing: 4) {
                        if let mark = lines.mark {
                            // A drop's arrow in the accent, a rise's in the warning colour with its words (§5.3).
                            Image(systemName: mark == .down ? "arrow.down" : "arrow.up")
                                .foregroundStyle(mark == .down ? accentColor : Color.warningText)
                                .accessibilityHidden(true)
                        }
                        Text(second)
                    }
                    .appFont(size: 13)
                    .foregroundStyle(lines.mark == .up ? Color.warningText
                                     : lines.mark == .down ? Theme.current.text : Theme.current.textSecondary)
                }
                Text(LinkPriceText.checkedAt(record.at))
                    .appFont(size: 13)
                    .foregroundStyle(.secondary)
            }
            .fixedSize(horizontal: false, vertical: true)
            .frame(maxWidth: .infinity, alignment: .leading)
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("item-link-price-result")
        } else if let message = LinkPriceText.failure(record.fetch, now: record.at) {
            Text(message)
                .appFont(size: 13)
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityIdentifier("item-link-price-result")
        }
    }

    @ViewBuilder
    private func checkButton(_ link: String, record: LinkPriceCheckRecord?, checking: Bool) -> some View {
        if checking {
            HStack(spacing: 8) {
                ProgressView()
                Text("Checking price…")
            }
            .appFont(size: 15, weight: .medium)
            .foregroundStyle(ink)
            .frame(maxWidth: .infinity)
            .padding(.vertical, 14)
            .background(accentColor.opacity(0.08), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("item-link-price-checking")
        } else {
            let coolingDown = record?.isCoolingDown(at: clock) ?? false
            Button { checkPrice(link) } label: {
                Label("Check Price Now", systemImage: "arrow.triangle.2.circlepath")
                    .appFont(size: 15, weight: .medium)
                    .foregroundStyle(ink)
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 14)
                    .background(accentColor.opacity(0.08), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
            }
            .buttonStyle(.plain)
            .disabled(coolingDown)
            .opacity(coolingDown ? 0.5 : 1)
            .accessibilityIdentifier("item-link-check-price")
        }
    }

    /// Re-enables the button when the record's cooldown ends.
    private func waitOutCooldown(of record: LinkPriceCheckRecord?) async {
        clock = Date()
        guard let ends = record?.cooldownEnds else { return }
        while clock < ends, !Task.isCancelled {
            try? await Task.sleep(for: .seconds(max(0.05, ends.timeIntervalSince(clock))))
            clock = Date()
        }
    }

    /// One tap, one request (`LinkPreviews.check`); the only thing it may write is the starting price, and only when
    /// the item had none that applies and this person can edit it. Never the name.
    private func checkPrice(_ link: String) {
        Task { @MainActor in
            let answer = await LinkPreviews.shared.check(link)
            switch answer {
            case .preview(let preview, let fetchedAt):
                let comparison = LinkPriceCheck.compare(baseline: baseline, link: link, current: preview.price)
                if comparison == .firstPrice,
                   let saved = LinkPriceRules.toSave(price: preview.price, link: link, fetchedAt: fetchedAt, now: Date(),
                                                     existing: baseline, itemLink: self.link, isEditable: !isReadOnly) {
                    baseline = saved
                    savedStartingPriceAt = LinkPreviews.shared.lastCheck(link)?.at
                }
                let lines = LinkPriceText.lines(
                    LinkPriceCheck.compare(baseline: baseline, link: link, current: preview.price), current: preview.price,
                    isEditable: !isReadOnly,
                    startingPriceSaved: savedStartingPriceAt != nil && savedStartingPriceAt == LinkPreviews.shared.lastCheck(link)?.at
                )
                AccessibilityNotification.Announcement(LinkPriceText.announcement(lines, checkedAt: fetchedAt)).post()
            case .coolingDown, .signedOut:
                break
            default:
                if let message = LinkPriceText.failure(answer, now: LinkPreviews.shared.lastCheck(link)?.at ?? Date()) {
                    AccessibilityNotification.Announcement(message).post()
                }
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
    /// The list's colour as text, for the price.
    let ink: Color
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
                    .appFont(size: 15, weight: .semibold)
                    .foregroundStyle(Theme.current.text)
                    .lineLimit(3)
                    .multilineTextAlignment(.leading)
                if let price = preview.price {
                    Text(MinorUnits.text(price.amountMinor, code: price.currency))
                        .appFont(size: 15, weight: .semibold)
                        .foregroundStyle(ink)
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
