//
//  WatchMode.swift
//  ClearlistWatch
//
//  How the Watch gets its lists (docs/widgets/DESIGN.md W36, §8.6): through the paired iPhone (WatchConnectivity), or
//  on its own with the person's account, for a Family Setup Watch. Standalone mode is built but off: the compile-time
//  switch `CLEARLIST_WATCH_STANDALONE` is not set, because the owner hasn't decided on child accounts (§13). While it
//  is off the Watch is always `.paired`, and shows "Open ClearList on your iPhone to sync" when there is no phone.
//

import Foundation

/// The compile-time switch (DESIGN §13). Turned on by adding `CLEARLIST_WATCH_STANDALONE` to the Watch app's active
/// compilation conditions, in the same change that sets `WKRunsIndependentlyOfCompanionApp` to YES.
enum WatchStandalone {
    static var isEnabled: Bool {
        #if CLEARLIST_WATCH_STANDALONE
        true
        #else
        false
        #endif
    }
}

enum WatchMode: Equatable {
    case paired
    case standalone

    /// `.paired` when the phone's app is installed, or while the switch is off; otherwise `.standalone`.
    static func resolve(isCompanionAppInstalled: Bool, standaloneEnabled: Bool = WatchStandalone.isEnabled) -> WatchMode {
        guard standaloneEnabled else { return .paired }
        return isCompanionAppInstalled ? .paired : .standalone
    }
}
