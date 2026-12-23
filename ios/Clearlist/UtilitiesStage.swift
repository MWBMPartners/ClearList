//
//  UtilitiesStage.swift
//  Clearlist
//
//  Keeps a long screen inside a phone's stack.
//

import SwiftUI

extension View {
    /// One piece of a long chain of modifiers: `.stage { $0.sheet(…).alert(…) }`.
    ///
    /// A phone's main thread has 1 MB of stack; the simulator's has 8 MB, so nothing there warns of this. In a Debug build
    /// each modifier in a chain keeps its own copy of everything below it, and a screen with fifty of them needed more than
    /// a phone has: it crashed as it opened. A stage starts from a box the size of a pointer, and its copies are gone before
    /// the next stage starts. Use one for every seven or so modifiers on a big screen; `ios/scripts/phone-stack.sh` makes a
    /// simulator build as strict as a phone.
    ///
    /// For whole screens, not rows: a boxed row costs `List` and `ForEach` their fast path.
    func stage<Staged: View>(_ modifiers: (AnyView) -> Staged) -> AnyView {
        AnyView(modifiers(AnyView(self)))
    }
}
