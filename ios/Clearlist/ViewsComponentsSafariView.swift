//
//  ViewsComponentsSafariView.swift
//  Clearlist
//
//  The in-app browser for an item's link: a full-screen Safari view with a
//  close button. Where there is none (macOS) the link opens in the system
//  browser instead.
//

import SwiftUI
#if canImport(SafariServices) && canImport(UIKit)
import SafariServices

struct SafariView: UIViewControllerRepresentable {
    let url: URL
    let onDone: () -> Void

    func makeUIViewController(context: Context) -> SFSafariViewController {
        let configuration = SFSafariViewController.Configuration()
        configuration.entersReaderIfAvailable = false
        configuration.barCollapsingEnabled = true
        let controller = SFSafariViewController(url: url, configuration: configuration)
        controller.dismissButtonStyle = .close
        controller.delegate = context.coordinator
        return controller
    }

    func updateUIViewController(_ uiViewController: SFSafariViewController, context: Context) {}
    func makeCoordinator() -> Coordinator { Coordinator(onDone: onDone) }

    final class Coordinator: NSObject, SFSafariViewControllerDelegate {
        let onDone: () -> Void
        init(onDone: @escaping () -> Void) { self.onDone = onDone }

        func safariViewControllerDidFinish(_ controller: SFSafariViewController) { onDone() }
    }
}
#endif

/// A link waiting to be shown.
struct LinkTarget: Identifiable, Equatable {
    let url: URL
    var id: String { url.absoluteString }
}

extension View {
    /// Shows `target` in the in-app browser, and clears it when it closes.
    func linkPresenter(_ target: Binding<LinkTarget?>) -> some View {
        modifier(LinkPresenter(target: target))
    }
}

private struct LinkPresenter: ViewModifier {
    @Binding var target: LinkTarget?
    #if !(canImport(SafariServices) && canImport(UIKit))
    @Environment(\.openURL) private var openURL
    #endif

    /// SFSafariViewController crashes on anything but http(s); only https is allowed.
    private var httpsOnly: Binding<LinkTarget?> {
        Binding(
            get: { target.flatMap { $0.url.scheme?.lowercased() == "https" ? $0 : nil } },
            set: { target = $0 }
        )
    }

    func body(content: Content) -> some View {
        #if canImport(SafariServices) && canImport(UIKit)
        content.fullScreenCover(item: httpsOnly) { link in
            SafariView(url: link.url) { target = nil }
                .ignoresSafeArea()
        }
        #else
        content.onChange(of: target) { _, new in
            guard let new else { return }
            defer { target = nil }
            guard new.url.scheme?.lowercased() == "https" else { return }
            openURL(new.url)
        }
        #endif
    }
}
