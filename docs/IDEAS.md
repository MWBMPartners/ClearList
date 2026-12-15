# High-value ideas (not built: each adds behaviour)

| # | Idea | Why it helps | Size | Found in |
|---|---|---|---|---|
| 1 | Undo for Delete Stop (the trip's undo toast) instead of the confirmation dialog | One tap fewer, and safer: a mistake is one tap to undo | Medium: restores the stop and its plans, shared-trip sync | Pass 1, trips |
| 2 | "Directions" for the whole day from the Day map (the plans as waypoints in Apple/Google Maps) | One tap for the day's route instead of one per plan | Small to medium | Pass 1, trips |
| 3 | Undo after deleting a plan (today a plan is deleted at once, with no question and no undo) | A mis-tap can't lose a plan; matches the undo bar everywhere else | Small to medium | Pass 2, trips |
| 4 | Search finds archived lists too, in their own section on Home | Old lists found without opening Archive | Small to medium | Pass 2, home |
| 5 | Android tablet layout: the wide two-pane Home that iOS has on iPad ("Choose a List") | Parity on large screens | Medium | Pass 2, home |
| 6 | Archive at once with the undo toast (pick a reason afterwards, or never) instead of the reason dialog | Archive is reversible, so the dialog costs a tap every time (2 → 1) | Small to medium | Pass 4, taps |
| 7 | "Restored “X” · Open" toast after Restore in the Archive list | One tap to the list just brought back (4 → 3) | Small | Pass 4, taps |
| 8 | Search in Settings | 40-odd rows in 14 sections: find an option without scrolling | Small to medium | Pass 4, taps |
| 9 | The Day screen's time button on the stop agenda's add bar too | Both plan add bars work the same | Small | Pass 4, taps |
| 10 | "Import Booking" on an empty trip's first card, beside Add Dates and Place | For many trips the booking is the first thing added (2 → 1) | Small | Pass 4, taps |
| 11 | A new multi-place trip opens on its first stop with the add bar focused, as a one-place trip does | The first plan in 1 tap instead of 3 | Small | Pass 4, taps |
| 12 | "Save Store Location?" pre-filled with the list's store-layout name, as a suggestion | No typing when the list already has a store | Small | Pass 4, taps |
| 13 | New List suggests Trip (a dashed chip, not chosen) when the name is a known place ("Lisbon") | Fewer itineraries made as plain lists | Medium (place lookup) | Pass 4, taps |
| 14 | A Privacy Policy row in iOS Settings ▸ About (Android has one) | Parity, and easy to find | Tiny | Pass 4, parity |
| 15 | Half-folded (foldable) layouts on Android: Shopping Mode's focus panel, the scanner's list, the recipe split pane | Parity on foldables | Medium | Pass 4, parity |

## Under the hood (no visible change, makes consistency easier to keep)

- A readable green text colour (`Color.successText` and an Android twin) so "Connected"/"Saved" can be green words, not only a green symbol.
- One Android `EmptyState` composable for every port of `ContentUnavailableView`.
- Android `MenuEntry` with a `role` (so "destructive last, in its own section" can't be got wrong).
- `StyleSectionTitle` returning sizes rather than a `Font`, so section titles can scale with Dynamic Type too.
