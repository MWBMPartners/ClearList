//
//  NotificationService.swift
//  ClearlistNotificationService
//
//  Opens an end-to-end sealed alert (docs/gdpr/PUSH_E2E.md) before it is shown. Apple's servers carried only
//  "ClearList" / "New activity" and an envelope; the key never left this phone. On any failure the generic
//  alert is delivered unchanged.
//

import UserNotifications

final class NotificationService: UNNotificationServiceExtension {
    private var contentHandler: ((UNNotificationContent) -> Void)?
    private var bestAttempt: UNNotificationContent?

    override func didReceive(_ request: UNNotificationRequest,
                             withContentHandler contentHandler: @escaping (UNNotificationContent) -> Void) {
        self.contentHandler = contentHandler
        let keychain = PushKeychain.live
        let opened = PushE2E.opened(request.content) { keychain.key(forKid: $0) }
        bestAttempt = opened ?? request.content
        contentHandler(bestAttempt ?? request.content)
    }

    override func serviceExtensionTimeWillExpire() {
        if let contentHandler, let bestAttempt { contentHandler(bestAttempt) }
    }
}
