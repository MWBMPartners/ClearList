//
//  ShareViewController.swift
//  ClearlistShare
//
//  UIViewController entry point for the Share Extension.
//  Wraps ShareView (SwiftUI) using a hosting controller.
//

#if canImport(UIKit) && !os(watchOS)
import UIKit
import SwiftUI
import UniformTypeIdentifiers

final class ShareViewController: UIViewController {

    override func viewDidLoad() {
        super.viewDidLoad()

        // Extract the shared URL / text from the extension context.
        extractSharedContent { [weak self] title, url in
            guard let self else { return }
            DispatchQueue.main.async {
                self.presentShareView(pageTitle: title, pageURL: url)
            }
        }
    }

    // MARK: - Content Extraction

    private func extractSharedContent(completion: @escaping (_ title: String?, _ url: URL?) -> Void) {
        guard let item = extensionContext?.inputItems.first as? NSExtensionItem else {
            completion(nil, nil); return
        }

        let urlType  = UTType.url.identifier
        let textType = UTType.plainText.identifier
        var pageTitle: String? = item.attributedTitle?.string ?? item.attributedContentText?.string

        // Try to get a URL provider first.
        for provider in item.attachments ?? [] {
            if provider.hasItemConformingToTypeIdentifier(urlType) {
                provider.loadItem(forTypeIdentifier: urlType) { value, _ in
                    let url = value as? URL
                    completion(pageTitle, url)
                }
                return
            }
        }

        // Fallback: plain text might contain a URL.
        for provider in item.attachments ?? [] {
            if provider.hasItemConformingToTypeIdentifier(textType) {
                provider.loadItem(forTypeIdentifier: textType) { value, _ in
                    let text = value as? String ?? ""
                    let url  = URL(string: text)
                    if pageTitle == nil { pageTitle = text }
                    completion(pageTitle, url)
                }
                return
            }
        }

        completion(nil, nil)
    }

    // MARK: - SwiftUI Presentation

    private func presentShareView(pageTitle: String?, pageURL: URL?) {
        let shareView = ShareView(
            pageTitle:  pageTitle ?? "",
            pageURL:    pageURL,
            onComplete: { [weak self] in
                self?.extensionContext?.completeRequest(returningItems: nil)
            },
            onCancel: { [weak self] in
                self?.extensionContext?.cancelRequest(withError: ShareError.cancelled)
            }
        )

        let host = UIHostingController(rootView: shareView)
        host.view.translatesAutoresizingMaskIntoConstraints = false

        addChild(host)
        view.addSubview(host.view)
        NSLayoutConstraint.activate([
            host.view.topAnchor.constraint(equalTo: view.topAnchor),
            host.view.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            host.view.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            host.view.bottomAnchor.constraint(equalTo: view.bottomAnchor),
        ])
        host.didMove(toParent: self)
    }
}

private enum ShareError: Error {
    case cancelled
}
#endif
