---
name: IOS-UI
description: Clearlist-derived SwiftUI design system for iOS apps. Use this skill when starting a new iOS/SwiftUI app, adding views or components to an existing app in the ecosystem, or when the user asks for "the house style", "Clearlist aesthetics", "the standard card / chip / button look", or anything related to visual consistency. Produces tokens, view modifiers, and ready-to-paste SwiftUI snippets.
---

# IOS-UI — Clearlist Design System

A portable SwiftUI design system distilled from the Clearlist iOS app. The
look is warm, tactile, and "native-plus": system materials and SF Symbols,
rounded continuous shapes, generous whitespace, a single accent per screen,
and playful micro-interactions (spring checkboxes, confetti, pulse glows,
bobbing empty-state emoji).

Drop this skill into any app in the ecosystem — it defines design tokens,
the canonical set of view modifiers (`cardStyle`, `chipStyle`,
`accentButton`), reusable components (`ProgressRing`, `CheckboxButton`,
`FloatingAddButton`, `EmptyStateView`), and the motion / haptic vocabulary.

## When to apply

- New SwiftUI view, sheet, row, card, button, chip, list header, or banner.
- Adding a new surface type to an existing screen.
- Auditing a screen for aesthetic consistency with the rest of the ecosystem.
- Bootstrapping a new app — copy `Theme.swift` + `Extensions.swift` first.

## Design principles

1. **One accent per surface.** Every list, sheet, or detail screen has a
   single accent color that tints buttons, rings, checked states, and chip
   highlights. Accents derive from a fixed 10-color palette.
2. **Continuous rounded rectangles, always.** Never use `.cornerRadius(n)`.
   Always `RoundedRectangle(cornerRadius: n, style: .continuous)`.
3. **System backgrounds, never hard-coded.** Use `Color.systemBackground`,
   `Color.secondarySystemBackground`, `Color.systemGroupedBackground`,
   `Color.systemFill`, `Color.systemGray3/4`. These are defined once in
   `UtilitiesExtensions.swift` with `#if canImport(UIKit)` bridging.
4. **Accent tints are faint.** Card fills tint at **3.5%** accent opacity;
   chip "selected" states at **12%**; emoji badge wells at **14%**. Never
   saturated — saturation is reserved for the single CTA button.
5. **SF Symbols + system fonts, size-tuned.** `.font(.system(size: X, weight: .Y))`
   with an explicit numeric size. Don't rely on `.title3`, `.headline`, etc.
6. **Motion earns the user's attention.** Checkboxes bounce, confetti bursts
   on check, collaborator-added rows pulse-glow for 1s, empty-state emoji
   bob, chips scale 1.06x when selected. Easing: springs for interaction,
   `.easeInOut(duration: 0.15–0.35)` for state changes.
7. **Haptics match weight.** `.medium` impact for primary tap, `.light` for
   undo / uncheck, `.success` notification for add / save.
8. **Cross-platform-safe.** Code may compile for macOS destinations. Never
   `import UIKit` in a view file. Guard iOS-only modifiers with
   `#if canImport(UIKit)`.

## Design tokens

### Palette (10 accents)

```swift
enum Palette {
    static let teal    = Color(hex: "#2DD4BF")
    static let coral   = Color(hex: "#FF6B6B")
    static let indigo  = Color(hex: "#5856D6")
    static let amber   = Color(hex: "#FFCC00")
    static let emerald = Color(hex: "#34C759")
    static let rose    = Color(hex: "#FF2D55")
    static let violet  = Color(hex: "#AF52DE")
    static let sky     = Color(hex: "#5AC8FA")
    static let orange  = Color(hex: "#FF9500")
    static let slate   = Color(hex: "#636366")
}
```

Picker order (for a swatch strip): Teal → Coral → Emerald → Blue (`#007AFF`)
→ Indigo → Amber → Rose → Violet → Orange → Slate.

### Semantic colors

| Token | Use |
|---|---|
| `Color.systemBackground` | Card / sheet surface |
| `Color.secondarySystemBackground` | Container background behind cards, chip default fill, section wells |
| `Color.systemGroupedBackground` | Grouped-list screens |
| `Color.systemFill` | Disabled button backgrounds |
| `Color.systemGray3/4` | Checkbox stroke (unchecked), subtle separators |
| `.primary` / `.secondary` / `.tertiary` | Text hierarchy — always use, never hard-coded grays |

### Corner radii

| Size | Use |
|---|---|
| **16pt** | Cards (`cardStyle`), banner cards |
| **14pt** | Primary CTA buttons (`accentButton`) |
| **12pt** | Row backgrounds, small cards, type chips, banner containers |
| **13pt** | Emoji badge in list cards |
| **12pt** | Emoji badge in sheets (60x60 variant) |
| **10pt** | Text field / number field wells |
| **8pt** | Inline thumbnails (receipt previews) |
| **Capsule** | Chips, pills, "Archive" action buttons, FAB CTA in empty state |
| **Circle** | Checkboxes, color swatches, FAB, emoji badge prefix (e.g. `£`) |

All rounded rects use `style: .continuous`.

### Shadows

| Surface | Shadow |
|---|---|
| Card | `.shadow(color: .black.opacity(0.07), radius: 8, x: 0, y: 2)` |
| Banner (elevated) | `.shadow(color: .black.opacity(0.08), radius: 8, y: 2)` |
| FAB | `.shadow(color: <accent>.opacity(0.45), radius: 14, x: 0, y: 5)` |

Chips, rows, and text fields have no shadow.

### Typography

All sizes use `.system(size: X, weight: .Y)`.

| Role | Size / Weight |
|---|---|
| Navigation title | `.large` display mode, system default |
| Empty state title | 24 / bold |
| Row / card title | 16–17 / semibold |
| Sheet text field | 18 / medium |
| Banner title | 15 / semibold |
| Secondary body | 15 / regular |
| Row subtitle | 12–13 / regular, `.secondary` |
| Chip label | 13 / medium |
| Section label (uppercase) | 13 / semibold, `.secondary`, `textCase(.uppercase)`, `tracking(0.5)` |
| Metadata / timestamps | 10–12 / regular, `.tertiary` |
| Badge numbers | 8–10 / bold |
| Button (CTA) | 17 / semibold |
| Small pill button | 12–14 / semibold |

### Spacing

| Context | Value |
|---|---|
| Sheet horizontal padding | 20 |
| Sheet section spacing | 28 |
| Card internal horizontal | 14 |
| Card internal vertical | 13 (10 bottom if budget bar present) |
| Row horizontal | 14 |
| Row vertical | 12 |
| Row element gap (`HStack` spacing) | 12 |
| Chip gap | 8 |
| Chip padding | 12 horizontal, 7 vertical |
| Banner padding | 12 all sides, 16 horizontal outer margin |
| Between siblings in a column | 4–10 (tight) or 14–28 (loose) |

## View modifiers (core API)

Copy `Theme.swift` verbatim into any new app. These three modifiers cover
~80% of the styling surface.

```swift
// Card: system-background fill + faint accent tint + 16pt corners + soft shadow.
extension View {
    func cardStyle(accentColor: Color = .clear) -> some View {
        modifier(CardStyleModifier(accentColor: accentColor))
    }
}

struct CardStyleModifier: ViewModifier {
    var accentColor: Color = .clear
    func body(content: Content) -> some View {
        content
            .background {
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .fill(Color.systemBackground)
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .fill(accentColor.opacity(0.035))
            }
            .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
            .shadow(color: .black.opacity(0.07), radius: 8, x: 0, y: 2)
    }
}

// Chip: capsule pill. Default = secondarySystemBackground. Selected = 12% accent.
extension View {
    func chipStyle(color: Color, isSelected: Bool = false) -> some View {
        modifier(ChipStyleModifier(color: color, isSelected: isSelected))
    }
}

struct ChipStyleModifier: ViewModifier {
    let color: Color
    var isSelected: Bool = false
    func body(content: Content) -> some View {
        content
            .padding(.horizontal, 12)
            .padding(.vertical, 7)
            .background(
                isSelected ? color.opacity(0.12) : Color.secondarySystemBackground,
                in: Capsule()
            )
    }
}

// CTA: full-width saturated button. Pass Color.systemFill when disabled.
extension View {
    func accentButton(color: Color) -> some View {
        modifier(AccentButtonModifier(color: color))
    }
}

struct AccentButtonModifier: ViewModifier {
    let color: Color
    func body(content: Content) -> some View {
        content
            .font(.system(size: 17, weight: .semibold))
            .foregroundStyle(.white)
            .frame(maxWidth: .infinity)
            .padding(.vertical, 16)
            .background(color, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
    }
}
```

## Reusable components

### Progress ring

```swift
struct ProgressRing: View {
    let progress: Double            // 0.0 … 1.0
    let color: Color
    var lineWidth: CGFloat = 3.5

    var body: some View {
        ZStack {
            Circle().stroke(color.opacity(0.18), lineWidth: lineWidth)
            Circle()
                .trim(from: 0, to: max(0, min(1, progress)))
                .stroke(color, style: StrokeStyle(lineWidth: lineWidth, lineCap: .round))
                .rotationEffect(.degrees(-90))
                .animation(.easeInOut(duration: 0.35), value: progress)
        }
    }
}
```

Typical frame: 40×40 with a centered count overlay in 10pt semibold accent.

### Checkbox button (with bounce + confetti)

- 26pt circle, 2pt stroke.
- Unchecked stroke: `Color.systemGray4`. Checked stroke + fill: accent.
- White checkmark, 12pt bold.
- On tap: haptic (`.medium` check / `.light` uncheck), spring scale to 1.25x
  for 140 ms, 5-particle confetti radial burst over 380 ms when checking.
- 44×44 hit target (`.frame(width: 44, height: 44).contentShape(Rectangle())`).

### Emoji badge

```swift
ZStack {
    RoundedRectangle(cornerRadius: 13, style: .continuous)
        .fill(accentColor.opacity(0.14))
        .frame(width: 54, height: 54)
    Text(emoji).font(.system(size: 30))
}
```

Variants: 60×60 with 12pt corners and 34pt emoji in sheets; 44pt width
container for item rows (no background).

### Floating add button (FAB)

```swift
Button(action: action) {
    Image(systemName: "plus")
        .font(.system(size: 22, weight: .semibold))
        .foregroundStyle(.white)
        .frame(width: 58, height: 58)
        .background(Color.accentColor)
        .clipShape(Circle())
        .shadow(color: Color.accentColor.opacity(0.45), radius: 14, x: 0, y: 5)
}
```

Positioned bottom-trailing with `.padding(.trailing, 20)` and
`.padding(.bottom, 28)` inside a `ZStack(alignment: .bottomTrailing)`.

### Empty state

- Centered vertically with a double `Spacer` at the bottom.
- 110×110 circle with `secondarySystemBackground` fill containing a 56pt
  emoji that bobs `±6pt` on a 1.0s auto-reverse repeating easeInOut.
- 24pt bold title, 15pt secondary body, then a capsule CTA:
  `Label("Create a list", systemImage: "plus")` in 16pt semibold, 28/15
  padding, `Color.accentColor` fill, white text.

### Banner card (home-screen nudges)

A horizontal row — leading emoji (24pt), two-line title+subtitle, trailing
primary action (capsule in accent, 12pt semibold white, 10/5 padding) and a
dismiss "X" button (12pt semibold, tertiary, 24×24 hit area, `.plain`
style). Container: 12pt padding, `secondarySystemBackground`, 12pt
continuous corners, 16pt outer horizontal, 4–8pt outer vertical. Enter and
leave with `.move(edge: .top).combined(with: .opacity)`.

### Row card (list card pattern)

```swift
HStack(alignment: .center, spacing: 12) {
    emojiBadge
    VStack(alignment: .leading, spacing: 4) {
        title                 // 16 semibold + optional 10pt accent pin icon
        subtitle              // 13 secondary
        metaRow               // 12 tertiary + right-aligned indicators
    }
    ProgressRing(...)         // 40×40 with centered count
        .frame(width: 40, height: 40)
}
.padding(.horizontal, 14)
.padding(.vertical, 13)
.cardStyle(accentColor: accentColor)
```

### Item row (checklist row)

- Leading 32pt emoji (44pt wide frame), 0.45 opacity when checked.
- Title: 17 semibold, strike-through + `.secondary` when checked.
- Subtitle: 13 tertiary (category name, assignee dot, "Added by X ·
  time-ago", or recipe source with `fork.knife` icon).
- Trailing quantity badge (12 medium, 8/4 padding, capsule with
  `secondarySystemBackground` fill) followed by `CheckboxButton`.
- Row background: `systemBackground` + category color 5% overlay (2% when
  checked) + optional 22% accent glow overlay that fades to 0 over 1s when
  `isNewFromCollaborator` is true.
- Corner radius 12, no shadow (rows live inside a card or list).

### Type / category chip (selectable)

```swift
VStack(spacing: 5) {
    Text(emoji).font(.system(size: 24))
    Text(name)
        .font(.system(size: 11, weight: .medium))
        .foregroundStyle(isSelected ? .white : .secondary)
}
.padding(.horizontal, 12).padding(.vertical, 10)
.background(
    RoundedRectangle(cornerRadius: 12, style: .continuous)
        .fill(isSelected ? accentColor : Color.secondarySystemBackground)
)
```

### Quick-add chip (additive)

Capsule pill (`chipStyle`). Leading 15pt emoji (or 11pt bold accent
checkmark when tapped), 13pt medium label. Scales to 1.06x and adopts the
"selected" accent wash on tap, with a 6pt orange "seasonal" dot at the top-
right of the emoji when applicable. Enter / exit with horizontal
`.move(edge:)` + opacity.

### Color swatch picker

34pt circle filled with the hex. When selected: primary-colored 2.5pt
stroked border inset by 3pt + a white 11pt bold checkmark centered on top.

### Swipe-to-confirm row (shopping mode)

- Drag threshold: **±80pt**.
- Right-swipe reveals an accent (or emerald) background with
  `checkmark.circle.fill` (28pt bold white) and "Done" (17 bold white) once
  the threshold is crossed.
- Left-swipe on a checked row reveals an "Undo" treatment.
- Spring back on release below threshold:
  `.spring(response: 0.3, dampingFraction: 0.7)`.
- Used instead of tap when accidental taps are costly.

## Motion vocabulary

| Use | Animation |
|---|---|
| Checkbox bounce | `.spring(response: 0.28, dampingFraction: 0.45)`, scale 1.25 for 140 ms |
| Checkbox fill swap | `.spring(response: 0.3, dampingFraction: 0.6)` |
| Chip scale on select | `.spring(response: 0.3, dampingFraction: 0.55)`, 1.06x |
| Chip list reordering | `.spring(response: 0.35, dampingFraction: 0.75)` |
| Budget bar / progress ring | `.easeInOut(duration: 0.35)` |
| State toggle (accent, enabled) | `.easeInOut(duration: 0.15–0.2)` |
| Confetti burst | `.easeOut(duration: 0.38)`, 5 particles on 72° radial spread, 22pt travel |
| Collaborator row glow | `.easeOut(duration: 1.0).delay(0.15)`, opacity 0.22 → 0 |
| Empty-state emoji bob | `.easeInOut(duration: 1.0).repeatForever(autoreverses: true)`, ±6pt |
| Sheet / banner in/out | `.move(edge: .top).combined(with: .opacity)` |

## Haptics

iOS-only (`#if canImport(UIKit) && !os(watchOS)`):

```swift
enum HapticFeedback {
    static func impact(_ style: UIImpactFeedbackGenerator.FeedbackStyle = .medium) {
        UIImpactFeedbackGenerator(style: style).impactOccurred()
    }
    static func notification(_ type: UINotificationFeedbackGenerator.FeedbackType) {
        UINotificationFeedbackGenerator().notificationOccurred(type)
    }
}
```

- `.impact(.medium)` — primary destructive-or-committal taps (check item).
- `.impact(.light)` — reversals (uncheck), subtle selections.
- `.notification(.success)` — after an add, save, or quick-add completes.
- `.notification(.warning)` / `.error` — budget exceeded, save failed.

## Sheets

- Detents: `.presentationDetents([.fraction(0.68), .large])` for form
  sheets; `.large` alone for full-screen modals.
- `.presentationDragIndicator(.visible)` on form sheets.
- Form sheet layout: `NavigationStack` → `ScrollView` with vertical
  `VStack(spacing: 28)` sections, 20pt horizontal padding, 28pt top /
  20pt bottom padding, then a `Divider()` and a pinned full-width
  `accentButton` CTA with 14pt top / 32pt bottom padding.
- Section header pattern: 13 semibold secondary uppercase with 0.5 tracking,
  12pt bottom spacing before controls.
- `Cancel` button: `.cancellationAction`, `.secondary` foreground, no
  decoration. `Done` / `Save`: `.confirmationAction`, accent-colored,
  semibold.

## Lists

- Use `.insetGrouped` style on iOS (`#if canImport(UIKit)`).
- `.searchable(text: $q, prompt: "Search …")` on the content view, not the
  navigation stack.
- Row `.swipeActions` use tinted SF Symbols; destructive swipe uses
  `.role(.destructive)`.

## Assets

- **Icons.** SF Symbols exclusively. Common: `plus`, `xmark`, `checkmark`,
  `pin.fill`, `clock`, `gear`, `archivebox`, `square.and.pencil`,
  `person.2.fill`, `sparkles`, `leaf.fill`, `fork.knife`,
  `checkmark.circle.fill`, `exclamationmark.triangle.fill`,
  `magnifyingglass`, `ellipsis`, `camera.fill`, `pencil.circle.fill`.
- **Emoji.** First-class — every list and item has an emoji. Size scales
  with container: 56 (empty state), 32–34 (cards, sheet badges), 24
  (selectable chips / banner), 15–16 (quick-add chips).

## Cross-platform guards (required)

The project may compile for macOS destinations. In every view file:

- **Never** `import UIKit` directly.
- **Never** use `Color(.systemBackground)` — use the `Color.system*`
  extensions defined in `Extensions.swift`.
- Guard these modifiers inline with `#if canImport(UIKit)`:
  - `.navigationBarTitleDisplayMode(.inline)`
  - `.keyboardType(.decimalPad)` etc.
  - `.listStyle(.insetGrouped)`
  - `.pickerStyle(.navigationLink)` (fall back to `.menu`)
  - Toolbar `.topBarTrailing` / `.topBarLeading` (fall back to `.automatic`)

Safe everywhere: `.automatic`, `.primaryAction`, `.cancellationAction`,
`.confirmationAction`, `.presentationDetents`,
`.presentationDragIndicator`, `.safeAreaInset`, `.swipeActions`,
`.scrollIndicators`, `.pickerStyle(.menu/.inline/.segmented)`.

## File layout (recommended)

Copy these two files first — they unlock the entire system:

```
App/
  UtilitiesExtensions.swift    // Color(hex:), Color.system*, HapticFeedback, Shimmer, Date.relativeFormatted
  UtilitiesTheme.swift         // AppTheme, CardStyle, ChipStyle, AccentButton
ViewsComponents/
  ListCard.swift               // ProgressRing + card row
  ItemRow.swift                // ItemRow + CheckboxButton + Confetti
  QuickAddChips.swift          // QuickAddChipsRow + "More" sheet
  SwipeableRow.swift           // swipe-to-confirm wrapper
  EmojiPicker.swift            // picker sheet
```

## Quick checklist for every new view

Before shipping a view, verify:

- [ ] Uses `.cardStyle`, `.chipStyle`, or `.accentButton` where applicable.
- [ ] All rounded rects are `style: .continuous`.
- [ ] All backgrounds use `Color.system*` tokens, not hard-coded grays.
- [ ] One accent color threads through all interactive states on the screen.
- [ ] Text hierarchy uses `.primary`, `.secondary`, `.tertiary` — no
      hand-picked grays.
- [ ] SF Symbol weights match (`.semibold` for actionable, regular for
      decorative).
- [ ] Taps that commit have `HapticFeedback.impact(.medium)` and a spring.
- [ ] Empty state has an emoji, 24/bold title, 15/secondary body, capsule
      CTA.
- [ ] iOS-only modifiers are wrapped in `#if canImport(UIKit)`.
- [ ] Sheet sections use the uppercase 13/semibold/secondary/tracking-0.5
      label pattern.
- [ ] `Preview` block exercises at least 2 contrasting states (empty vs.
      populated, unchecked vs. checked, default vs. selected accent).
