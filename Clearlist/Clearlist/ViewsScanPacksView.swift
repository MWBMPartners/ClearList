//
//  ViewsScanPacksView.swift
//  Clearlist
//
//  The out-of-scans sheet and Settings → Receipt scans: the account's AI scan
//  allowance, scan packs to buy, and the free on-device alternative.
//

import SwiftUI
import StoreKit

struct ScanPacksView: View {
    /// Opened because the server refused a scan, rather than from Settings.
    var outOfScans = false
    /// Continues the paused scan with AI once the account has scans again.
    var onScanWithAI: (() -> Void)? = nil
    /// Continues the paused scan with on-device text recognition.
    var onScanOnDevice: (() -> Void)? = nil

    @ObservedObject private var store = ScanStore.shared
    @ObservedObject private var supabase = SupabaseManager.shared
    @State private var showAuthSheet = false

    var body: some View {
        ScrollView {
            VStack(spacing: 20) {
                header
                if supabase.isAuthenticated {
                    packs
                    if let notice = store.notice { noticeRow(notice) }
                    refreshButton
                } else {
                    signInCard
                }
                continueButtons
                Text("Scan packs belong to your Clearlist account, follow you to new devices and never expire. Free scans are used first and reset on the 1st of each month. Scanning on this device is always free.")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            .padding(16)
        }
        .background(Color.systemGroupedBackground)
        .navigationTitle("AI Receipt Scans")
        #if canImport(UIKit)
        .navigationBarTitleDisplayMode(.inline)
        #endif
        .task {
            guard supabase.isAuthenticated else { return }
            store.notice = nil
            await store.loadProducts()
            await store.refresh()
        }
        .sheet(isPresented: $showAuthSheet) { AuthView() }
    }

    // MARK: Header

    private var header: some View {
        let text = ScanBalanceText.headline(store.currentBalance, outOfScans: outOfScans,
                                            signedIn: supabase.isAuthenticated)
        return VStack(alignment: .leading, spacing: 8) {
            Image(systemName: "sparkles")
                .font(.title2.weight(.semibold))
                .foregroundStyle(.white.opacity(0.9))
                .accessibilityHidden(true)
            Text(text.title)
                .font(.title2.weight(.bold))
                .foregroundStyle(.white)
                .fixedSize(horizontal: false, vertical: true)
            if let detail = text.detail {
                Text(detail)
                    .font(.subheadline.weight(.medium))
                    .foregroundStyle(.white.opacity(0.9))
                    .fixedSize(horizontal: false, vertical: true)
            }
            if let balance = store.currentBalance {
                Text(ScanBalanceText.resets(balance))
                    .font(.footnote.weight(.medium))
                    .foregroundStyle(.white.opacity(0.8))
            }
        }
        .padding(20)
        .frame(maxWidth: .infinity, alignment: .leading)
        .heroGradient()
        .accessibilityElement(children: .combine)
    }

    // MARK: Packs

    private var packs: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Scan packs")
                .font(.headline)
                .accessibilityAddTraits(.isHeader)
            switch store.productsState {
            case .idle, .loading:
                ProgressView("Loading packs…")
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 20)
            case .unavailable(let message):
                VStack(alignment: .leading, spacing: 10) {
                    Text(message)
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                    Button("Try Again") { Task { await store.loadProducts() } }
                        .font(.subheadline.weight(.semibold))
                }
                .padding(16)
                .frame(maxWidth: .infinity, alignment: .leading)
                .cardStyle()
            case .loaded:
                ForEach(store.products, id: \.id) { packRow($0) }
            }
        }
    }

    private func packRow(_ product: Product) -> some View {
        let credits = ScanPurchase.credits[product.id] ?? 0
        let isBuying = store.purchasingProductID == product.id
        return HStack(spacing: 14) {
            Image(systemName: "doc.text.viewfinder")
                .font(.title2)
                .foregroundStyle(AppTheme.brand)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                Text("\(credits) AI scans")
                    .font(.headline)
                Text("Never expire")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
            }
            Spacer(minLength: 8)
            Button {
                Task { await store.purchase(product) }
            } label: {
                ZStack {
                    Text(product.displayPrice).opacity(isBuying ? 0 : 1)
                    if isBuying { ProgressView().tint(.white) }
                }
                .font(.headline)
                .frame(minWidth: 64, minHeight: 32)
            }
            .buttonStyle(.borderedProminent)
            .disabled(store.purchasingProductID != nil || store.isRefreshing)
            .accessibilityLabel(isBuying ? "Buying \(credits) AI scans" : "Buy \(credits) AI scans for \(product.displayPrice)")
            .accessibilityIdentifier("buy-\(product.id)")
        }
        .padding(16)
        .cardStyle()
    }

    private func noticeRow(_ notice: ScanStoreNotice) -> some View {
        let (icon, color): (String, Color) = switch notice.kind {
        case .success: ("checkmark.circle.fill", .green)
        case .info:    ("clock.fill", AppTheme.brand)
        case .error:   ("exclamationmark.triangle.fill", .orange)
        }
        return Label {
            Text(notice.message)
                .font(.subheadline)
                .fixedSize(horizontal: false, vertical: true)
        } icon: {
            Image(systemName: icon).foregroundStyle(color)
        }
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(color.opacity(0.1), in: RoundedRectangle(cornerRadius: AppTheme.Radius.control, style: .continuous))
        .accessibilityElement(children: .combine)
    }

    private var refreshButton: some View {
        Button {
            Task { await store.restore() }
        } label: {
            HStack(spacing: 8) {
                if store.isRefreshing { ProgressView() }
                Text("Already bought? Refresh")
            }
            .font(.subheadline.weight(.semibold))
            .frame(maxWidth: .infinity, minHeight: 44)
        }
        .disabled(store.isRefreshing || store.purchasingProductID != nil)
        .accessibilityHint("Adds scan packs you've paid for that haven't reached your account yet.")
    }

    // MARK: Signed out

    private var signInCard: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Scan packs need a Clearlist account")
                .font(.headline)
            Text("Free AI scans and scan packs belong to your account, so they follow you to new devices. Scanning on this device works without one.")
                .font(.subheadline)
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)
            Button {
                showAuthSheet = true
            } label: {
                Label("Sign In with Apple", systemImage: "apple.logo")
                    .accentButton(color: AppTheme.brand)
            }
            .buttonStyle(.tactile)
        }
        .padding(16)
        .cardStyle()
    }

    // MARK: Continue the paused scan

    @ViewBuilder
    private var continueButtons: some View {
        if let onScanWithAI, (store.currentBalance?.scansLeft ?? 0) > 0 {
            Button(action: onScanWithAI) {
                Label("Scan with AI", systemImage: "sparkles")
                    .accentButton(color: AppTheme.brand)
            }
            .buttonStyle(.tactile)
            .accessibilityIdentifier("scan-with-ai")
        }
        if let onScanOnDevice {
            Button(action: onScanOnDevice) {
                Text("Scan on this device instead (free)")
                    .font(.headline)
                    .frame(maxWidth: .infinity, minHeight: 44)
            }
            .buttonStyle(.bordered)
            .accessibilityIdentifier("scan-on-device")
        }
    }
}

#Preview("Scan packs") {
    NavigationStack { ScanPacksView(outOfScans: true, onScanOnDevice: {}) }
}
