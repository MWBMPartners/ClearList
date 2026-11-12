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

/// Opens a directions link: Apple Maps' https link opens Apple Maps; Google Maps' opens its app when installed
/// (a universal link), else the browser. (`canOpenURL` for a `comgooglemaps:` scheme would need an Info.plist entry.)
enum TravelOpener {
    static func openAppleMaps(_ url: URL) {
        #if canImport(UIKit)
        UIApplication.shared.open(url)
        #endif
    }

    static func openGoogleMaps(_ url: URL) {
        #if canImport(UIKit)
        UIApplication.shared.open(url, options: [.universalLinksOnly: true]) { opened in
            if !opened { UIApplication.shared.open(url) }
        }
        #endif
    }
}
