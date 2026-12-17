//
//  ServicesInboxOriginal.swift
//  Clearlist
//
//  Shows an import's retained original inside the app (S1-L8). The signed link is a bearer URL valid for about a
//  minute, so it never goes to another app: it is checked against the project's own storage host, fetched here
//  (no redirects, no cookies, no cache), kept in a protected temporary file and shown with Quick Look. The file is
//  removed when the preview closes. Nothing here logs a URL.
//  Android: `core/network` (twin).
//

import Foundation
import QuickLook
import SwiftUI
import UniformTypeIdentifiers

nonisolated enum InboxOriginalError: Error, Equatable {
    case notAllowed, failed, tooLarge, unsupported
}

nonisolated struct InboxOriginalFetcher: Sendable {
    /// The host the signed links may point at: the project's own.
    var storageHost: String
    /// Largest original shown (the server keeps files under 10 MB).
    var maxBytes: Int64 = 12 * 1024 * 1024
    /// The seam: a request in, the downloaded file and its response out.
    var download: @Sendable (URLRequest) async throws -> (URL, URLResponse)
    var directory: URL = FileManager.default.temporaryDirectory.appendingPathComponent("inbox-original", isDirectory: true)

    @MainActor static var live: InboxOriginalFetcher {
        InboxOriginalFetcher(storageHost: URL(string: SupabaseManager.Config.supabaseURL)?.host ?? "", download: { request in
            let configuration = URLSessionConfiguration.ephemeral
            configuration.httpCookieStorage = nil
            configuration.urlCache = nil
            configuration.requestCachePolicy = .reloadIgnoringLocalCacheData
            configuration.timeoutIntervalForRequest = 30
            let session = URLSession(configuration: configuration, delegate: NoRedirects(), delegateQueue: nil)
            defer { session.finishTasksAndInvalidate() }
            return try await session.download(for: request)
        })
    }

    private final class NoRedirects: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
        func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                        newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
            completionHandler(nil)
        }
    }

    /// https, the storage host, the default port, no credentials.
    func isAllowed(_ url: URL) -> Bool {
        guard url.scheme?.lowercased() == "https", let host = url.host?.lowercased(), !storageHost.isEmpty,
              host == storageHost.lowercased(), url.user == nil, url.password == nil,
              url.port == nil || url.port == 443 else { return false }
        return true
    }

    /// The file extension Quick Look needs, for the types the inbox keeps; nil for anything else.
    static func fileExtension(forMime mime: String?) -> String? {
        switch mime?.split(separator: ";").first.map({ $0.trimmingCharacters(in: .whitespaces).lowercased() }) {
        case "application/pdf": return "pdf"
        case "image/jpeg": return "jpg"
        case "image/png": return "png"
        case "image/heic": return "heic"
        case "image/heif": return "heif"
        case "text/plain": return "txt"
        default: return nil
        }
    }

    /// Downloads `url` to a protected temporary file and returns it.
    func fetch(_ url: URL) async throws -> URL {
        guard isAllowed(url) else { throw InboxOriginalError.notAllowed }
        var request = URLRequest(url: url)
        request.cachePolicy = .reloadIgnoringLocalCacheData
        request.httpShouldHandleCookies = false
        let downloaded: URL, response: URLResponse
        do { (downloaded, response) = try await download(request) } catch { throw InboxOriginalError.failed }
        defer { try? FileManager.default.removeItem(at: downloaded) }
        guard let http = response as? HTTPURLResponse, http.statusCode == 200 else { throw InboxOriginalError.failed }
        guard let ext = Self.fileExtension(forMime: http.value(forHTTPHeaderField: "Content-Type")) else { throw InboxOriginalError.unsupported }
        let size = (try? FileManager.default.attributesOfItem(atPath: downloaded.path)[.size] as? Int64) ?? nil
        guard let size, size <= maxBytes else { throw InboxOriginalError.tooLarge }
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true,
                                                attributes: [.protectionKey: FileProtectionType.complete])
        let target = directory.appendingPathComponent("\(UUID().uuidString).\(ext)")
        do {
            try FileManager.default.moveItem(at: downloaded, to: target)
            try FileManager.default.setAttributes([.protectionKey: FileProtectionType.complete], ofItemAtPath: target.path)
            var values = URLResourceValues()
            values.isExcludedFromBackup = true
            var excluded = target
            try? excluded.setResourceValues(values)
        } catch { throw InboxOriginalError.failed }
        return target
    }

    /// Removes every file a preview left (launch, or after one closes).
    func removeAll() { try? FileManager.default.removeItem(at: directory) }
}

/// A file on its way to Quick Look; the sheet binds to it.
struct InboxOriginalFile: Identifiable, Equatable {
    let id = UUID()
    let url: URL
}

/// Quick Look in a sheet. The temporary file is deleted when the sheet goes away.
struct InboxOriginalPreview: UIViewControllerRepresentable {
    let file: URL

    func makeCoordinator() -> Coordinator { Coordinator(file: file) }

    func makeUIViewController(context: Context) -> UINavigationController {
        let controller = QLPreviewController()
        controller.dataSource = context.coordinator
        return UINavigationController(rootViewController: controller)
    }

    func updateUIViewController(_ controller: UINavigationController, context: Context) {}

    static func dismantleUIViewController(_ controller: UINavigationController, coordinator: Coordinator) {
        try? FileManager.default.removeItem(at: coordinator.file)
    }

    final class Coordinator: NSObject, QLPreviewControllerDataSource {
        let file: URL
        init(file: URL) { self.file = file }
        func numberOfPreviewItems(in controller: QLPreviewController) -> Int { 1 }
        func previewController(_ controller: QLPreviewController, previewItemAt index: Int) -> QLPreviewItem { file as NSURL }
    }
}
