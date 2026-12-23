# Clearlist — Claude Code Project Rules

## Semantic System Colours (Xcode 26 SDK)

**Problem**: `Color(.systemBackground)` shorthand fails — the Xcode 26 SDK type
checker can't resolve UIColor members without explicit context. Worse, Xcode may
compile source files for a macOS destination ("My Mac (Designed for iPad)") where
UIKit doesn't exist at all, causing "unable to find module dependency: UIKit".

**Rule**: Use the `Color` static extensions in `UtilitiesExtensions.swift`.
- **Never** `import UIKit` in a view file.
- **Never** use `Color(.systemXxx)` shorthand.
- All platform bridging (`#if canImport(UIKit)` / `#elseif canImport(AppKit)`) lives
  exclusively in `UtilitiesExtensions.swift` so the code compiles on every platform.

```swift
// Use these everywhere:
Color.systemBackground
Color.secondarySystemBackground
Color.systemGroupedBackground
Color.systemFill
Color.systemGray3
Color.systemGray4
```

---

## Long modifier chains crash on a phone, not in the simulator

A phone's main thread has 1 MB of stack; the simulator's has 8 MB. In a Debug build every modifier in a chain keeps its own
copy of everything below it, so a screen with fifty of them opens in the simulator and crashes on every phone (the list
screen, December 2026).

**Rule**: on a screen with more than about ten modifiers, group them seven or so at a time with `stage`
(`UtilitiesStage.swift`). Test simulator builds with `ios/scripts/phone-stack.sh`; `check.sh` does.

```swift
VStack { … }
    .stage { $0
        .navigationTitle("Foo")
        .sheet(isPresented: $showBar) { … }
    }
    .stage { $0
        .alert("Baz", isPresented: $showBaz) { … }
    }
```

---

## iOS-Only SwiftUI Modifiers (macOS unavailable)

Some SwiftUI modifiers exist on iOS/Catalyst but **not** on pure macOS. Xcode may
compile files for a macOS destination even when the app doesn't target it. Wrap
these with `#if canImport(UIKit)` inline in the modifier chain:

```swift
.navigationTitle("Foo")
#if canImport(UIKit)
.navigationBarTitleDisplayMode(.inline)   // iOS/Catalyst only
#endif

TextField("0.00", text: $text)
#if canImport(UIKit)
.keyboardType(.decimalPad)                // iOS/Catalyst only
#endif
```

Toolbar placements — use `#if canImport(UIKit)` with `.automatic` fallback:
```swift
#if canImport(UIKit)
ToolbarItem(placement: .topBarTrailing) { ... }
#else
ToolbarItem(placement: .automatic) { ... }
#endif
```
- `.topBarTrailing` / `.topBarLeading` — iOS/Catalyst only, NOT macOS → guard required
- `.navigationBarTrailing` / `.navigationBarLeading` — iOS only, deprecated → never use

Picker styles — `.navigationLink` is iOS-only:
```swift
#if canImport(UIKit)
.pickerStyle(.navigationLink)
#else
.pickerStyle(.menu)
#endif
```

Confirmed safe on all platforms (no guard needed):
- `.automatic`, `.primaryAction`, `.cancellationAction`, `.confirmationAction`
- `.presentationDetents`, `.presentationDragIndicator`
- `.safeAreaInset`, `.swipeActions`, `.scrollIndicators`
- `.pickerStyle(.menu)`, `.pickerStyle(.inline)`, `.pickerStyle(.segmented)`

---

## @Query + Bool SortDescriptor (SwiftData / Swift 5.9+)

**Problem**: `Bool` does not conform to `Comparable` in Swift, so
`SortDescriptor(\ClearList.isPinned, order: .reverse)` causes a
type-checker timeout and cascading errors.

**Rule**: Never sort a `@Query` by a `Bool` property with `SortDescriptor`.
Instead, split into **two `@Query` properties** filtered by each Bool state,
then combine in a computed property:

```swift
@Query(filter: #Predicate<ClearList> { $0.isArchived == false && $0.isPinned == true },
       sort: \ClearList.updatedAt, order: .reverse) private var pinnedLists: [ClearList]

@Query(filter: #Predicate<ClearList> { $0.isArchived == false && $0.isPinned == false },
       sort: \ClearList.updatedAt, order: .reverse) private var regularLists: [ClearList]

private var lists: [ClearList] { pinnedLists + regularLists }
```

---

## Set.remove() Return Type in Closures

**Problem**: `Set.remove(_:)` returns `Element?` (not `Void`).  Inside a
`DispatchQueue.main.asyncAfter` (or any closure with an inferred `Void`
return), calling `withAnimation { set.remove(x) }` propagates the `Element?`
return type and causes "conflicting arguments to generic parameter 'Result'".

**Rule**: Always discard the return value explicitly:
```swift
withAnimation { _ = mySet.remove(element) }
withAnimation { _ = mySet.insert(element) }
```

---

## SwiftData imports in Previews

**Problem**: `#Preview` blocks that call `.modelContainer(.preview)` require
`import SwiftData` even if the view itself doesn't directly use SwiftData APIs.

**Rule**: Any file with a `#Preview` that uses `.modelContainer(...)` must
have `import SwiftData` at the top.
