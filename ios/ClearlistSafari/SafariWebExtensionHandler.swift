//
//  SafariWebExtensionHandler.swift
//  ClearlistSafari
//
//  Native side of the "Save to ClearList" Safari extension (S2-08). Receives the page URL, title and
//  selection from the popup, saves them to the App Group outbox (ios_safari channel), starts the background
//  upload when this device has a capture key, and answers "Saved on device". Unknown messages are ignored.
//

import SafariServices

final class SafariWebExtensionHandler: NSObject, NSExtensionRequestHandling {

    func beginRequest(with context: NSExtensionContext) {
        let item = context.inputItems.first as? NSExtensionItem
        let message = item?.userInfo?[SFExtensionMessageKey]

        let scope = try? AppGroupService.activeAccountScope()
        let capture = InboxSafariCapture(outbox: InboxOutbox.appGroup(), scope: { scope })
        let result = capture.handle(message: message)

        let response = NSExtensionItem()
        response.userInfo = [SFExtensionMessageKey: result?.reply ?? ["status": "ignored"]]

        guard result?.outcome == .saved, let scope, let outbox = InboxOutbox.appGroup() else {
            context.completeRequest(returningItems: [response], completionHandler: nil)
            return
        }
        // Persisted already; start the upload now, then answer. The reply never claims a server receipt.
        Task {
            await InboxUploader.background(identifier: InboxUploader.extensionIdentifier(), outbox: outbox)?.drain(scope: scope)
            context.completeRequest(returningItems: [response], completionHandler: nil)
        }
    }
}
