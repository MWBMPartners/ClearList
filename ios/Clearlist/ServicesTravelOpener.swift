//
//  ServicesTravelOpener.swift
//  Clearlist
//
//  Opens a directions link (holiday plan M6). The one place that needs UIKit for it.
//

import Foundation
#if canImport(UIKit)
import UIKit
#endif

/// What opens a URL, so tests can watch it (no real app opens).
protocol URLLaunching {
    func open(_ url: URL)
    func open(_ url: URL, universalLinksOnly: Bool, completion: @escaping (Bool) -> Void)
}

struct SystemURLLauncher: URLLaunching {
    func open(_ url: URL) {
        #if canImport(UIKit)
        UIApplication.shared.open(url)
        #endif
    }

    func open(_ url: URL, universalLinksOnly: Bool, completion: @escaping (Bool) -> Void) {
        #if canImport(UIKit)
        UIApplication.shared.open(url, options: [.universalLinksOnly: universalLinksOnly], completionHandler: completion)
        #endif
    }
}

/// Opens a directions link: Apple Maps' https link opens Apple Maps; Google Maps' opens its app when installed
/// (a universal link), else the browser. (`canOpenURL` for a `comgooglemaps:` scheme would need an Info.plist entry.)
enum TravelOpener {
    /// Tests swap this for a fake.
    static var launcher: any URLLaunching = SystemURLLauncher()

    static func openAppleMaps(_ url: URL) {
        launcher.open(url)
    }

    static func openGoogleMaps(_ url: URL) {
        let launcher = launcher
        launcher.open(url, universalLinksOnly: true) { opened in
            if !opened { launcher.open(url) }
        }
    }
}
