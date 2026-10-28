//
//  UtilitiesOutgoingShare.swift
//  Clearlist
//
//  Sharing a clearl1st.mwbm.io link from inside the app used to crash.
//  SwiftUI's ShareLink presents that URL as a universal link, and iOS hands
//  it straight back to ClearList while the share sheet is still on screen.
//  This presenter shares the link as text and ignores that echo until the
//  sheet has closed.
//

import Foundation
import SwiftUI

enum OutgoingShare {
    private static var suppressedTokens = Set<String>()

    static func isSuppressed(_ token: String) -> Bool {
        suppressedTokens.contains(token)
    }

    /// Join token from `url` when it is a real incoming invite.
    /// Returns nil for links this device is in the middle of sending.
    static func incomingToken(from url: URL) -> String? {
        guard let token = ClearlistApp.joinToken(from: url), !isSuppressed(token) else { return nil }
        return token
    }

    static func suppress(_ token: String) {
        suppressedTokens.insert(token)
    }

    static func release(_ token: String) {
        suppressedTokens.remove(token)
    }

    @MainActor
    static func present(urlString: String, message: String) {
        let token = URL(string: urlString).flatMap(ClearlistApp.joinToken(from:))
        if let token { suppress(token) }
        let text = "\(message)\n\(urlString)"
        ActivityPresenter.present(items: [text]) {
            guard let token else { return }
            Task { @MainActor in
                try? await Task.sleep(for: .seconds(2))
                release(token)
            }
        }
    }

    @MainActor
    static func copy(_ urlString: String) {
        ActivityPresenter.copy(urlString)
    }
}

#if canImport(UIKit)
import UIKit

private enum ActivityPresenter {
    @MainActor
    static func present(items: [Any], onDismiss: @escaping () -> Void) {
        guard let presenter = topViewController() else {
            onDismiss()
            return
        }
        if presenter.presentedViewController is UIActivityViewController {
            return
        }

        let controller = UIActivityViewController(activityItems: items, applicationActivities: nil)
        controller.completionWithItemsHandler = { _, _, _, _ in
            onDismiss()
        }
        if let popover = controller.popoverPresentationController {
            popover.sourceView = presenter.view
            let bounds = presenter.view.bounds
            popover.sourceRect = CGRect(x: bounds.midX, y: max(bounds.maxY - 1, 0), width: 1, height: 1)
            popover.permittedArrowDirections = []
        }
        presenter.present(controller, animated: true)
    }

    @MainActor
    static func copy(_ string: String) {
        UIPasteboard.general.string = string
    }

    @MainActor
    private static func topViewController() -> UIViewController? {
        let scene = UIApplication.shared.connectedScenes
            .compactMap { $0 as? UIWindowScene }
            .first { $0.activationState == .foregroundActive }
            ?? UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first
        let root = scene?.windows.first(where: \.isKeyWindow)?.rootViewController
            ?? scene?.windows.first?.rootViewController
        return deepest(from: root)
    }

    private static func deepest(from controller: UIViewController?) -> UIViewController? {
        if let navigation = controller as? UINavigationController {
            return deepest(from: navigation.visibleViewController)
        }
        if let tabs = controller as? UITabBarController {
            return deepest(from: tabs.selectedViewController)
        }
        if let presented = controller?.presentedViewController {
            return deepest(from: presented)
        }
        return controller
    }
}
#else
private enum ActivityPresenter {
    static func present(items: [Any], onDismiss: @escaping () -> Void) {
        onDismiss()
    }

    static func copy(_ string: String) {}
}
#endif
