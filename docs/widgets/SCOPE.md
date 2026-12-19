# Widgets, Live Activities, Watch and Wear: agreed scope

This lists everything the owner approved on 19 Dec 2026, plus the lead's addition about watch icons. `DESIGN.md` must cover every line, and its last section maps each line to a design section. A line that has no design section counts as forgotten.

The brief numbers four parts but asks for three phases. Phase 1 is part A. Phase 2 is part B. Phase 3 is parts C and D, because the Watch and Wear work ships alongside the Live Activities (`DESIGN.md` §0).

## A. Widget styles (phase 1)
1. Widgets, Live Activities and the Watch read the chosen app style (Native, Ledger, Tint, Soft or Compact) and draw a matching version of it.
2. Each widget's edit menu offers "Match App", which is the default, or a fixed style.
3. **Native:** the system material, with the list colour as a dot.
4. **Ledger:** paper-white or ink-black, monospaced counts, hairline rules and square corners.
5. **Tint:** the widget is washed in its list's colour, with white text and a bold count.
6. **Soft:** warm off-white, extra-round corners, a pastel progress ring and rounded type.
7. **Compact:** denser rows. A large widget fits about 12 items.
8. All five styles adapt to dark mode.
9. All five adapt to the Lock Screen.
10. All five adapt to StandBy.
11. All five adapt to iOS's tinted and clear Home Screen rendering (`widgetRenderingMode`, accented).
12. Android uses the app style or Material You, as the person chooses.

## B. Widgets on iOS and Android (phase 2)
13. **List** (improved): unticked items first.
14. **List:** a progress ring ("5 left").
15. **List:** adder and assignee chips.
16. **List:** the pending-approval clock.
17. **List:** a "+" button that deep-links to Quick Add.
18. **List:** interactive ticking, which exists today.
19. **Today:** across lists, what's due or assigned today.
20. **Today:** the next trip stop.
21. **Today:** shopping lists that have items.
22. **Today:** Smart Stack relevance.
23. **Group:** a list group's lists with their counts. Tapping one opens that list.
24. **Chores, for parents:** "N ticks to approve", with Approve buttons in the widget.
25. **Chores, for children:** their chores, with progress and ticking.
26. **Smart Inbox:** "N items need you", with Review. It shows no content.
27. **Lock Screen circular:** a list ring.
28. **Lock Screen rectangular:** the next 3 items, or the next trip stop.
29. **Lock Screen inline:** "Groceries · 5 left".
30. **Controls** (iOS 18: Control Center, the Lock Screen and the Action Button): Add to List.
31. **Controls:** Start Shopping.
32. **Controls:** Scan Receipt.
33. **Android Quick Settings tiles:** Add item and Start shopping.
34. **Privacy:** a per-widget "Hide on Lock Screen" option. When the device is locked, names are redacted through `privacySensitive`.
35. **Privacy:** list-only members never see a group's name.

## C. Live Activities and the Dynamic Island (phase 3)
36. **Shopping, compact:** the list emoji and a "5 left" ring.
37. **Shopping, expanded:** the next 3 items with tick buttons, and the basket total if the items have prices.
38. **Shopping, minimal:** the ring.
39. **Trip day:** "Next: X 2:30 pm · leave in 15 min", with the travel time and a tap for directions.
40. **Event countdown:** restyled.
41. Every Live Activity follows the style.
42. **Remote updates:** when another member ticks, the update carries counts only, never item names. Live Activity pushes reach Apple in clear, so this keeps the GDPR design consistent with the sealed push (`docs/gdpr/PUSH_E2E.md`).
43. **Server:** Live Activity push tokens and push-to-update.
44. **Server:** which function sends the update (likely `list-notify`).
45. **Server:** where the tokens are stored.
46. **Server:** tokens are deleted with the device or the account.

## D. Watch and Wear OS (phase 3)
47. **Complications through WidgetKit:** a list ring.
48. **Complications:** the next 3 items.
49. **Complications:** the next trip stop.
50. **Complications:** a corner count.
51. **Complications:** a Smart Stack card with relevance.
52. **On the wrist:** double-tap ticks the top item.
53. **On the wrist:** dictate to add.
54. **On the wrist:** Shopping mode with haptics.
55. **On the wrist:** parents approve or reject pending ticks.
56. **On the wrist:** a child's chores view, which works on a Watch set up through Family Setup.
57. **On the wrist:** an offline tick queue.
58. The Watch matches the chosen style.
59. Wear OS does the same through tiles and complications.
60. **watchOS app icon** (lead addition): watchOS can't follow the phone's style because it has no alternate app icons. The Watch keeps the Native icon. This is confirmed against the SDK; if an API existed, the design would use it.
61. **Wear OS launcher icon** (lead addition): it follows the style chosen on the phone. Activity-aliases carry the same five icon sets as `android/app`, the choice syncs over the data layer, and a test covers it.

## E. What the design must decide
62. A shared widget style module per platform, so the widget, watch and Live Activity targets get the style without the whole app. The options are sharing `UtilitiesStyle` through target membership, or a slim `WidgetStyle` with the same tokens. On Android, a Glance theme mapping from `ClearlistStyle`.
63. **The snapshot contract:** what the app writes to the App Group or DataStore for each widget kind.
64. **The snapshot contract:** the refresh triggers, timelines and budget.
65. **The snapshot contract:** what the Today, Group and Chores widgets need.
66. **Approvals from a widget:** how the extension gets an auth session safely (the keychain access group, and how the share extension does it).
67. **Approvals from a widget:** what the person sees when an approval fails.
68. **Rules:** the List Rules apply, so a widget never offers what the person can't do.
69. **Rules:** pending ticks.
70. **Rules:** group privacy.
71. **Server:** a migration, if one is needed.
72. **Server:** the function change.
73. **Server:** the contract text.
74. **Server:** the counts-only payloads.
75. **Watch:** data sync (WatchConnectivity today) and the offline queue.
76. **Watch:** complications through WidgetKit on watchOS.
77. **Watch:** double-tap with `handGestureShortcut`.
78. **Watch:** the approval RPC, made from the watch or through the phone.
79. **Wear OS:** the tiles, complications and data layer, in parity with the Watch.
80. **Android tests:** Roborazzi goldens for every widget, tile and complication state, in all five styles, light and dark.
81. **Android tests:** Glance rendering tests.
82. **iOS tests:** widget previews and a gallery that compile.
83. **iOS tests:** snapshot tests where they run without a simulator, or a statement that none can.
84. **iOS tests:** unit tests for the timeline, snapshot and rule logic.

## F. What the design must contain
85. A list of decisions, each with its reason.
86. A per-phase work breakdown, split into per-platform build tasks small enough for one agent each, naming the files to touch.
87. The contract changes.
88. The server migration plan, if there is one.
89. The test plan.
90. A per-style visual spec (colours, type, radii and spacing per family), expressed in the existing style tokens, with new tokens only where they're needed.
91. This file, and a "Scope line → design section" table at the end of `DESIGN.md` with no gaps.
92. Open questions, only where there's no safe default.
