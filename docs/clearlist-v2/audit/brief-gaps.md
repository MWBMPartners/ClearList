# ClearList V2: audit against BRIEF.md (read only, 22 Dec)

Audited: claude/clearlist-v2 plus v2/{inbox,ask,recipes}-{ios,android} and v2/trips-ios. Android trips and cooking were not audited. Nothing was built or run.
iOS paths are under ios/Clearlist. † = taken from PROGRESS, ARCHITECTURE, the earlier audits or a file name, not reopened for this row. Line numbers for unmerged files are from their branch.

Counts: done 190, partly 66, missing 41, blocked 15, different 8; total 320.

## §0 Mandate and binding constraints

| Brief | Judgement | iPhone | Android | Server | Note / size |
|---|---|---|---|---|---|
| "V2 ... preserving the stable V1 experience" | done | flag: UtilitiesShellTab.swift:71 | ShellTab.kt:7 | - | full regression on the merged branch still to run |
| "dedicated V2 development branch" | done | claude/clearlist-v2 | - | - |  |
| "Do not publish or deploy ... without approval" | done | BLOCKERS B2; nothing applied (OPERATIONS)† | - | - |  |
| "Reuse existing lists ... receipts ... sharing" | done | PLAN "Where the brief and the code differ"† | - | - |  |
| Flags for "shell, groups, inbox, assistant, automation, recipes, advanced trips and email" | partly | one local flag clearlist.v2.shell (UtilitiesShellTab.swift:66) | same† | only purpose:assistant and destinations | no separate groups/automation/recipes/trips flags; A1 does not record the single flag as a choice |
| "Server-enforced gates for ... privileged operations; fail closed" | partly | - | - | AI and destinations gated | no flag check in migrations 20261223/26/28 (projects, meals, cooking, trip hub): RLS only |
| "Existing customers retain their data" | done | additive schema (ARCHITECTURE A8)† | Room steps with tests† | additive migrations |  |
| "one application with ... Lists-first or Intelligent Home start" | done | UtilitiesShellTab.swift:53; ViewsSettingsView.swift:434 | ShellTab.kt:23 | - |  |
| "No forced AI onboarding; AI can be disabled" | done | Home never calls a model; Ask hidden unless server says available (ask-ios UtilitiesAskCards offersAsk) | ask-android† | - |  |
| "Do not silently change ... entitlements" | done | BLOCKERS; no tier change† | - | - |  |
| "No model output is trusted" | done | - | - | _shared/ai/proposals.ts:41; gateway.ts:113 |  |
| "Never share private records by inference" | done | ViewsProjectLinkSheet.swift footer; A5 links grant no access | - | project/meal functions† |  |
| "Keep email forwarding isolated" | done | not built; off | - | - |  |
| "Do not present a design prototype or fixture as finished" | partly | UI test seeds are DEBUG only† | - | - | recipe/meal cards in Ask cannot be saved; cooking entry is a comment (see 2.7) |
| "Verify current official ... documentation" | partly | - | - | - | the 28 provider domains were written from memory (PROGRESS, v2/inbox-destinations) |

## §1 Design direction

| Brief | Judgement | iPhone | Android | Server | Note / size |
|---|---|---|---|---|---|
| "Record missing references" | blocked | B10 | - | - |  |
| "Home, Lists, Groups only"; no Analytics tab | done | UtilitiesShellTab.swift:18 | ShellTab.kt | - |  |
| "use existing design tokens and components" | done | Theme/Style used throughout† | ClearlistTheme† | - |  |
| Dynamic Type, VoiceOver, 44pt, reduced motion | partly | Phase 1 styles checked; later screens not | Home not viewed at font 2.0; no TalkBack | - | Phase 8 (known); B5 |
| "localisation" | different | English only (PROGRESS, Phase 1 note) | string resources† | - |  |
| "adapt contents of Home rather than ... tab bar" | done | UtilitiesShellTab.swift:18 | same | - |  |

## §2.1 Navigation

| Brief | Judgement | iPhone | Android | Server | Note / size |
|---|---|---|---|---|---|
| Three persistent tabs, per-tab navigation | done | UtilitiesShellTab.swift:18; A2 | ShellTab.kt† | - |  |
| Settings and Smart Inbox toolbar on Home | done | ViewsDashboardView.swift:336,353 | DashboardScreen.kt:103† | - |  |
| "Preserve existing deep links, widgets, notifications, shortcuts, restoration" | done | UtilitiesShellTab.swift:94; V2ShellUITests† | emulator run† | - | state restoration not judged |
| "old Analytics link must still resolve" | done | UtilitiesShellTab.swift:94 opensInsights | ShellTab.kt† | - |  |
| "typed routes, stable IDs" | done | ShellRoute, ViewsDashboardView.swift | ShellRoutes.kt† | - |  |

## §2.2 Home

| Brief | Judgement | iPhone | Android | Server | Note / size |
|---|---|---|---|---|---|
| Header: inbox with unresolved indicator, settings | done | ViewsDashboardView.swift:353 | † | - |  |
| Input says "Add or ask anything…" | partly | on v2/ask-ios ViewsDashboardView quickAdd; merged says "Add an item…" | on v2/ask-android strings_ask.xml:5 | - | done once ask branches merge |
| "with quick add and microphone" | missing | no mic on Home (VoiceInputService only in ViewsListDetailView.swift:2988) | none on DashboardScreen | - | small |
| "typed list item ... easy to add, even without AI" | done | ViewsDashboardView.swift:164 | DashboardScreen.kt:320 | - |  |
| Needs attention: cancellation deadline | missing | UtilitiesHomeFeed.swift:145 has no cancel-by card | HomeFeed.kt same | - | medium |
| Needs attention: schedule clash | done | UtilitiesHomeFeed.swift:145 | HomeFeed.kt† | - |  |
| Needs attention: important review | done | inbox count card | † | - |  |
| Needs attention: unassigned critical task | missing | no card kind | same | - | small/medium; "critical" undefined |
| Today: confirmed events, due tasks | done | UtilitiesHomeFeed.swift:182 | † | - |  |
| Today: active timers | done | CookingBar above tabs, ContentView.swift:111 (not a Home card) | not audited | - |  |
| Today: planned meals | missing | no meal fact in HomeFeedFacts (UtilitiesHomeFeed.swift:38) | same | - | medium |
| Pinned lists, remaining count, shared status | done | UtilitiesHomeFeed.swift:212; HomeListRow | † | - |  |
| Active plans: trips, dinner parties, projects, meal plans | partly | trips and dated lists only (UtilitiesHomeFeed.swift:235) | same | - | undated projects and meal plans never show |
| "show next step and progress" | missing | cards show days and count left only | same | - | medium |
| Suggestions: low groceries | done | UtilitiesHomeFeed.swift:265,363 | HomeFeed.kt:595 | - |  |
| Suggestions: unfinished packing | done | UtilitiesHomeFeed.swift:265 | † | - |  |
| Suggestions: reusable recipe / timely shopping | missing | no card kind | same | - | medium |
| "one-tap act/dismiss; no repeated nags" | done | fingerprints, UtilitiesHomeFeed.swift:391 | † | - |  |
| Deterministic ranking; "learn from interactions without ... LLM" | done | UtilitiesHomeFeed.swift | HomeFeed.kt:149 | - |  |
| "Customize Home and reset, hide/mute cards" | done | ViewsDashboardView CustomiseHomeSheet | DashboardScreen.kt:611 | - |  |
| "Lists-first launch preference" | done | ViewsSettingsView.swift:434 | † | - |  |
| "Avoid layout jumping ... debounce" | done | ViewsDashboardView.swift:115 | † | - |  |
| "announce significant changes accessibly" | partly | only additions announced (:317) | not checked | - | small |
| "Cap visible suggestions, collapse, deep-link" | done | UtilitiesHomeFeed.swift:54 | † | - |  |
| Defaults with no history; empty state | done | ViewsDashboardView.swift:239 | † | - |  |
| "Do not generate a new AI summary" on open | done | no model call | same | - |  |

## §2.3 Lists and Insights

| Brief | Judgement | iPhone | Android | Server | Note / size |
|---|---|---|---|---|---|
| Retain quick-add, pinned, dots, search, menus | done | Lists tab is V1 HomeView (A2) | same† | - |  |
| "folder expansion", destination picker | different | PLAN table: no folders; picker added on Home only | same | - |  |
| "compact budget progress card (month spend vs budget)" | different | ViewsListDetailView.swift:752; PLAN: per-list budget | same† | - |  |
| ... "with View insights" on the card | partly | in the More menu only (:1306) | menu_view_insights (strings.xml:379) | - | small |
| Preserve categorisation, checkoff, aisles, barcode, price, paste, cooperative | done | V1 unchanged† | V1† | - |  |
| Stock suggestion in grocery detail ("Milk may be running low") | missing | StockEstimate used only by Home | same (HomeFeed.kt only) | - | small |
| "hide when milk is already listed" | done | UtilitiesHomeFeed.swift:265 (Home) | † | - |  |
| "Keep Start shopping prominent" | done | ViewsListDetailView.swift:1601 | † | - |  |
| Remove Analytics tab, keep functionality, exports, filters | done | ViewsAnalyticsView.swift:16; A4 | † | - |  |
| Insights in Settings | done | ViewsSettingsView.swift:635 | SettingsSections.kt:470 | - |  |
| ... "and global search" | missing | no Insights result in Lists search | not checked | - | small |
| Trip and project budgets lead to their own views | done | ViewsProjectPage budget; trip hub (trips-ios) | project†; trips not audited | - |  |
| Scoped Insights for a list; no personal analytics in group context | different | PLAN table: receipts carry no list id | same | - |  |

## §2.4 Groups and projects

| Brief | Judgement | iPhone | Android | Server | Note / size |
|---|---|---|---|---|---|
| Named groups with many lists and projects, inherited sharing | done | ViewsGroupPage.swift | GroupsHomeScreen.kt:58† | list_groups + projects migrations |  |
| Show group colour/icon | partly | Groups tab row has icon, no colour (ViewsGroupsHomeView.swift:133) | same, GroupCardRow :177 | - | small |
| member count, preview of lists, outstanding items | done | ViewsGroupsHomeView.swift:133 | † | - |  |
| "invitations requiring attention" | missing | none on Groups tab | none | - | small/medium; link invites have no recipient to list |
| create, invite, join | done | New Group; ViewsShareListSheet | † | V1 |  |
| rename, archive/leave, member management | partly | rename/archive/delete only on Lists tab (ViewsHomeView.swift:1347); leave in share sheet | not checked | V1 | small: not on Groups tab/page |
| scoped notification preferences | done | mute, ViewsListDetailView.swift:1404† | † | V1 |  |
| Project is links over existing objects, "not a duplicated list database" | done | ModelsProject.swift; A5 | † | project_links |  |
| General, trip, dinner party, meal plan projects | done | ModelsProject.swift ProjectType | † | 20261223100000 |  |
| Title/date, members, next action, budget | partly | ViewsProjectPage.swift:181,360; members shown only if they hold a task (:335) | ProjectScreen.kt† | - | small |
| Typed rows Menu, Shopping, Preparation, Responsibilities, Expenses | done | link roles, ViewsProjectPage.swift:407 | ProjectScreen.kt:618 | - |  |
| Deep-link into original records | done | ViewsProjectPage.swift:407 | † | - |  |
| Assign tasks with permissions; progress | done | ViewsProjectPage.swift:252,335 | ProjectScreen.kt:407† | - |  |
| No automatic publication of private material; no chat | done | ViewsProjectLinkSheet footer | † | A5 |  |
| Private notes, receipts, analytics never inherit access | done | - | - | RLS† |  |
| owner/admin/editor/viewer roles | done | existing roles (audit domains/intelligence)† | † | clearlist_tree_role† |  |
| Server checks on every operation incl. realtime | done | - | - | projects-*/groups-rls tests† |  |
| Expiring/revocable invites, safe preview, confirmation | done | V1† | V1† | V1† |  |
| Removal/revocation invalidates queued writes and cached access | partly | server refuses; cooking tested | not judged | RLS† | no device offline-queue replay test seen for projects |
| Per-list sharing remains; migration never broadens scope | done | - | - | additive† |  |
| Guests need no paid AI; AI attributed to initiator | done | - | - | ledger per user† |  |

## §2.5 Ask ClearList (branches v2/ask-ios, v2/ask-android)

| Brief | Judgement | iPhone | Android | Server | Note / size |
|---|---|---|---|---|---|
| Accessible from Home input | done | ViewsHomeAsk.swift | AskSheet.kt† | assistant function |  |
| ... "contextual menus ... relevant list/project screens" | missing | AskSheet is presented only by ViewsDashboardView | same (feature/home only) | - | medium |
| ... "user-initiated native shortcuts" | missing | no Ask intent | none seen | - | small |
| History only if opted in | different | none kept (SECURITY_PRIVACY "What is stored") | same | same |  |
| Typed input | done | ViewsHomeAsk.swift | † | - |  |
| "microphone/dictation where supported" | missing | none | none seen | - | small |
| "suggestions tied to the active screen" | missing | none | none seen | - | small/medium |
| Scope header, switch context | partly | asks which record and shows what is sent (ViewsAskSheet.swift:112,130); no header/switch | same† | - | small |
| Cards: answer, clarification, approval, completed/Undo | done | ViewsAskSheet.swift answered/proposal | † | assistant.ts:6 |  |
| Cards: draft checklist, reminder, budget insight | partly | list.create/item.add/reminder yes; budget is plain answer text | † | proposals.ts:41 |  |
| Cards: recipe/meal plan | missing | "can't be saved here yet" UtilitiesAskCards.swift:278,283 | same† | kinds exist | small-medium now recipes exist |
| Cards: trip proposal | partly | trip.change only; no new trip | same† | proposals.ts |  |
| Cards: project proposal with menu, shopping, schedule, responsibilities, "Review project" | missing | project.create = title + note | same | proposals.ts:41 | large |
| Typed validated data, not model HTML | done | AskReply | † | gateway.ts:113 |  |
| Preview edits and destination before applying | done | AskEditSheet; approve | † | approval token |  |
| Existing rows/budgets fetched deterministically | done | - | - | assistant/records.ts† |  |
| Off-topic redirected, "preferably without a paid call" | partly | no local off-topic check (AskRouting.wantsAsk) | same | model may abstain | small |
| No browsing, payments, arbitrary tasks | done | - | - | no tools; allowlist |  |
| Thread continuation with short summaries | missing | clarification says "Ask again from Home with that added" | same† | no turn support seen | medium |
| Cancel, retry, timeout, network error, quota, AI-disabled | done | ViewsAskSheet stage .sending/.failed | † | handler.ts:51 |  |
| "partial draft" | missing | no partial result state | same | - | small |
| Says Draft ready/Saved/Queued/Could not apply accurately | done | AskStep UtilitiesAskCards | † | - |  |
| Native confirmation for sensitive operations | done | Approve button; no sensitive kinds | † | - |  |

## §2.6 Smart Inbox (incl. v2/inbox-*)

| Brief | Judgement | iPhone | Android | Server | Note / size |
|---|---|---|---|---|---|
| Opened from toolbar; no extra tab | done | ViewsDashboardView.swift:353 | † | - |  |
| "Two views: Activity and Needs review" | partly | one sheet with Questions/Needs You/On Its Way/Organised (UtilitiesInboxSheetModel) | same† | - | small-medium; difference not recorded |
| Count unresolved only | done | InboxStore.unresolvedCount | † | - |  |
| Cards: source/type, extracted data, destination, Confirm, Change, dismiss, undo | done | ViewsInboxRow.swift; ViewsInboxDestination.swift | inbox-android† | inbox-destinations migration |  |
| ... "and evidence" | missing | no quote/evidence shown in ViewsInboxRow or inbox models | not checked | quotes exist server side | small-medium |
| Original when retained | done | ViewsInboxRow.swift:126 | † | - |  |
| Recent organised items with destination and status | done | Organised section† | † | - |  |
| "small Added to … · Undo indicator" | partly | Undo inside the sheet (ViewsInboxRow.swift:482); none found on Home/Lists | not checked | - | small |
| Optional digest, not repetitive notifications | done | ViewsInboxSettingsSection.swift:64 | V1† | checks.ts |  |
| Capture: share sheet, scanner/photo/files, Intents | done | V1 (audit intelligence §6)† | V1† | - |  |
| Return after durable enqueue; offline says not received | done | UtilitiesInboxSheetModel:143 | † | - |  |
| No screen capture/clipboard/mail surveillance | done | † | † | - |  |

## §2.7 Recipes, meals, cooking (v2/recipes-*; cooking iOS merged)

| Brief | Judgement | iPhone | Android | Server | Note / size |
|---|---|---|---|---|---|
| Import from link, text, images, files, manual | done | ViewsRecipeImport.swift, ViewsRecipeEditor.swift | RecipeImport*.kt† | - |  |
| Source attribution, servings, units, steps, times | done | ViewsRecipePage / RecipeEditor | † | 20261226100000 |  |
| "optional photo" | partly | only the imported page image URL; cannot add own | not checked | - | small |
| Tags, favourites, search by ingredient/cuisine | done | ViewsRecipeLibrary.swift (searchable title, ingredient, tag) | RecipeLibraryScreen.kt:160 | - |  |
| AI normalises only sourced facts | done | on-device reading; editor before save | † | inbox recipe adapter |  |
| No paywall bypass / public publishing | done | no publishing built | - | - |  |
| Private sharing and groups | partly | only by putting a recipe on a shared plan | same† | meals functions | A6 records plan sharing |
| Week navigation, by day, servings, repeat, add/remove/replace | done | ViewsMealPlanPage/MealSheets | MealPlanScreen.kt† | meals |  |
| Shopping list generation; preview shared changes | done | ViewsShoppingSheet.swift | ShoppingSheet.kt† | - |  |
| Ingredient reuse suggestions | missing | known (PROGRESS "when recipes merge") | known | - | medium |
| Exact scaling; compatible conversion; keep original; ambiguous noted | done | UtilitiesRecipeMath.swift; RecipePage "As written" | RecipeMath.kt† | - |  |
| Combine without collapsing allergens/forms | done | UtilitiesRecipeMath.swift:323,456 | † | - |  |
| Stock with provenance/uncertainty; pantry entries | missing | known; no pantry anywhere | known | - | medium |
| Preserve user-edited quantities | done | MealShopping keepEdited | † | - |  |
| Unknown nutrition/allergen shown; never "safe" | done | ViewsRecipePage; ViewsShoppingSheet notes | † | recipes-meals tests |  |
| No medical dietary inference | done | none | - | - |  |
| Existing price data/user input; estimates and missing labelled | missing | known | known | - | medium |
| "Start cooking" from a recipe or plan | missing | recipes-ios ViewsRecipePage.swift:166 and ViewsMealPlanPage.swift:100 are placeholder comments; only Shortcuts/CookingBar open cooking | not audited | - | small; noted in PROGRESS |
| Current task, next, timers, pause/resume, complete, serving time, teammate progress | done | ViewsCookingScreen.swift:219,281,303,425,522 | not audited | cooking_sessions |  |
| Dependency graph, equipment contention, validated | done | UtilitiesCookPlan.swift:30,130 | engine vectors† | - |  |
| ... set dependencies/parallel steps by hand | partly | editor has minutes/hands/equipment but no "after": steps are sequential unless imported otherwise (UtilitiesRecipeDocument.swift:124) | not checked | - | small-medium |
| Assigned only after authorised confirmation | done | suggestions, claim on start (A6) | not audited | cooking.test† |  |
| Live progress via sync; conflicts/disconnects reconcile | done | UtilitiesCookSession.swift† | not audited | event log |  |
| Timers from deadlines; notification permission | done | ServicesCookingEngine.swift† | not audited | - |  |
| Siri/Shortcuts for next step/timer | partly | Next Step reads only; no timer control (A6) | not audited | - | small |
| Never claim cooked by time; manual override | done | ViewsCookingScreen actions | not audited | - |  |

## §2.8 Travel (v2/trips-ios; Android screens not audited)

| Brief | Judgement | iPhone | Android | Server | Note / size |
|---|---|---|---|---|---|
| Hub: title/date/travellers, next step, itinerary, bookings, packing, expenses/budget | done | ViewsTripHubSection.swift (trips-ios) | not audited | 20261228100000 |  |
| Hub: "saved places" | partly | no saved-places section in hub; V1 Ideas only | not audited | - | small |
| Itinerary from saved activities, ask only missing constraints, approve | done | V1 trip AI† | V1† | trip-ai† |  |
| Deterministic durations/distances; ETA vs unknown vs rough | partly | engine distinguishes; stay sheet only ever uses straight-line estimates (ViewsStaySheet.swift estimates) | not audited | - | medium: no route ETA, no typing a time |
| Timezone, DST, overnight, fixed bookings | done | BookingShape/StayPlanner vectors† | engines† | - |  |
| Opening hours | partly | "not checked" wording; none stored | same | - | medium |
| No fabricated prices/hours/routes | done | ViewsStaySheet unchecked notice | not audited | - |  |
| One, two or three stays if none booked | done | ViewsStaySheet optionSections | not audited | - |  |
| Cluster; minimise travel/backtracking/transfers; price | done | UtilitiesStayPlanner.swift:202 | engine† | - |  |
| ... review preferences, check-in/out, min stays, mobility, opening times, transport mode | missing | not inputs to StayPlanner | same engine | - | medium-large; reviews need provider (B7) |
| Explicit objective and weights; bounded search | done | UtilitiesStayPlanner.swift:13-21,71 | StayPlanner.kt† | - |  |
| "Show map or geographic grouping" | missing | text list only in ViewsStaySheet | not audited | - | medium (B8 for Android) |
| Bases/nights, travel and cost tradeoffs, alternatives, unknowns | done | ViewsStaySheet optionRows | not audited | - |  |
| Booked hotel is a fixed anchor | done | StayDraft.booked | engine† | - |  |
| AI "can" explain a base | different | deterministic reasons (StayText.why) | same | - |  |
| Manual candidates / user-initiated search; no auto booking | done | PlaceSearchView; "Nothing is booked" | not audited | - |  |
| Live data only via approved providers | blocked | B7 | - | - |  |
| Show freshness, verify externally | done | StayText.unchecked | not audited | - |  |
| Confirmed saved separately from drafts | done | Save Draft vs Review and Add | not audited | stay_draft |  |
| Amendments/cancellations reconcile from trusted evidence | partly | V1 inbox reconcile; V2 field-by-field sheet has no caller (see §5 row) | not audited | reconcile.ts | medium |
| Cancel-by date captured and kept | missing | no writer: cancelByText set only by accepting a change in BookingChangeSheet (ServicesTripHub.swift:215), whose only opener needs bookingSaid, itself written only there (:176). No manual field. inbox-ios shows cancel_by on the card but never writes it to the plan | not audited | details.ts:40-57 extracts it | medium |
| Clone completed itineraries privately | done | ViewsTripCopySheet.swift | engine† | - |  |
| Public publishing needs separate gate | done | not built | - | - |  |

## §3 Data and sync

| Brief | Judgement | iPhone | Android | Server | Note / size |
|---|---|---|---|---|---|
| Document source of truth, sync, conflicts, offline per entity | done | ARCHITECTURE A5-A11 | - | - |  |
| Stable ids, owner, revision; server identity from session | done | - | - | migrations† |  |
| Idempotency, revision checks, outbox | done | InboxOutbox, cook event ids† | † | proposals.ts |  |
| Tombstones, deletion, retention across cache/queues/cloud | partly | - | - | account deletion tests† | no retention/deletion lifecycle written for V2 device caches |
| Additive, backward-compatible migrations | done | A8 | Room 11-14† | new files only |  |
| Test upgrade, old clients, rollback, offline, conflicts | partly | released-store open test† | V1 db 5->13 on emulator | v2-rollback.test.mjs | no interrupted-upgrade or restore test seen |
| Test import/export with V2 data | partly | ServicesExportService has no recipe/project/meal fields | not checked | account export covers tables† | small-medium; not fully judged |

## §4 Intelligence gateway

| Brief | Judgement | iPhone | Android | Server | Note / size |
|---|---|---|---|---|---|
| One backend gateway coordinates AI requests | partly | - | - | _shared/ai; inbox+assistant only | receipts and trip-ai outside (A7); owner decision not in BLOCKERS |
| No provider secret or direct calls in clients | blocked | B4 (V1 own-key) | B4 | - |  |
| Auth, consent, quota, minimisation, validation outside model | done | - | - | gateway.ts; tests† |  |
| Native actions first ("add milk", lookup, maths, clashes, dates) | done | UtilitiesNativeCommand.swift; wired via ask-ios | ask-android† | - |  |
| On-device OCR/parse first | done | V1† | V1† | - |  |
| Known sender is a hint, not proof | done | "Says it is from…" UtilitiesInboxDestination.swift:187 | † | providers.ts |  |
| Cheap model then recheck then escalate | done | - | - | inbox pipeline† |  |
| Server-configured versioned model allowlist | done | - | - | purposes.ts |  |
| Haiku/Luna/Sonnet/Terra comparison | blocked | B1, B3 | - | - |  |
| No implicit cross-provider fallback; OpenAI behind approval | done | - | - | openai.ts refuses |  |
| Typed versioned contracts | done | - | - | contract.ts |  |
| Strict schema, reject unknown, bounds, scoped ids | done | - | - | proposals.ts:115+, gateway.ts:110 |  |
| Evidence spans proven present | done | - | - | gateway.ts:138 |  |
| Action allowlist incl. recipe, assignment, filing | partly | recipe/meal not applicable in app | same | proposals.ts:41 |  |
| Target, revision, risk, idempotency key, bound token; recheck | done | AskActions revision check | † | proposals.ts:180+ |  |
| Confirm for shared, calendar, ambiguous, irreversible; Undo never clobbers | done | Ask undo "partly"/"changed" | † | - |  |
| No browsing/SQL/email/payments/bulk delete by model | done | - | - | allowlist |  |

## §5 Inbox and autonomy

| Brief | Judgement | iPhone | Android | Server | Note / size |
|---|---|---|---|---|---|
| One pipeline: outbox, dedupe, quota, job, redact, validate, policy, audit | done | V1† | V1† | pipeline.ts† |  |
| Statuses local/received/processing/review/organised/failed/held | done | UtilitiesInboxSheetModel:129-143 | † | - |  |
| File validation, sandbox, SSRF limits | done | - | - | V1† |  |
| Prefer providers and structured data; validate | done | - | - | adapters; providers.ts |  |
| Match trips/events; amendments without silent overwrite | done | V1 + destinations | † | reconcile.ts† |  |
| Item types and destinations list/group/project/trip/calendar | done | ViewsInboxDestination.swift | inbox-android† | 20261225100000 |  |
| Event vs trip (owner rule) | done | UtilitiesBookingShape.swift | † | shape.ts |  |
| Preview for new and uncertain | done | † | † | policy† |  |
| Three levels: Silent / Do and tell / Ask | different | Always ask / Suggest / File by itself (A10 "Levels") | same | same |  |
| Silent only with calibrated precision | blocked | B1 | - | - |  |
| Learn from corrections; offer rule after 2-3 | done | DestinationLearning (3) | † | rules 3/5 (A10) |  |
| Explicit > learned > ranking; conflict/expiry; reset | done | A10 order; Forget What You've Learned | † | rules.ts† |  |
| "Show rationale, editable destination, one-tap undo/veto" for rules | partly | rationale on card; learned-place list missing (known) | same | - | medium |
| Weekly "What I learned" card | missing | known | known | - | small-medium |
| Calendar opt-in read for duplicate/conflict warnings | blocked | B13 | B13 | - |  |
| Add events: preview/one tap; show source/zone/calendar | done | ViewsComponentsCalendarEventEditor.swift | insert intent† | - |  |
| Narrow silent calendar writes; undo | blocked | B13 | - | - |  |
| Email Part 2 disabled | done | not built | - | - |  |

## §6 Proactive engine

| Brief | Judgement | iPhone | Android | Server | Note / size |
|---|---|---|---|---|---|
| Local deterministic event engine, debounce, no duplicates | done | HomeFeed | HomeFeed.kt | - |  |
| Arrival/check-in mismatch, missing travel leg | missing | UtilitiesTripHub.swift step() has overlap and incomplete booking only | engine same | - | medium |
| Overlap | done | UtilitiesTripHub / HomeFeed clash | † | - |  |
| Approaching cancellation deadline (outside trip page) | missing | trip hub only; no Home card, no notification | same | - | medium |
| Upcoming group project; incomplete task assignment | missing | no card for either | same | - | medium |
| Incomplete packing/shopping | done | packing card; due items | † | - |  |
| Reminders on actual booking or verified deadline | missing | no reminder from booking/cancel-by | same | - | medium |
| Budget progress, duplicate receipt, discrepancy | done | overBudget card; inbox Heads Up (V1) | † | checks.ts |  |
| Recurring groceries with uncertainty | done | StockEstimate | † | - |  |
| Recipe reuse and upcoming meal prep | missing | none | none | - | medium |
| Why / act / dismiss / snooze / stop | done | ViewsDashboardView.swift:455 menu | DashboardScreen.kt:426 | - |  |
| No background location/calendar/contact without permission; safe lock screen | done | no new ones; cooking alert generic (A6) | † | - |  |
| Facts generated by code, not AI | done | HomeFeed | same | - |  |

## §7 Spend, quotas, abuse

| Brief | Judgement | iPhone | Android | Server | Note / size |
|---|---|---|---|---|---|
| Keep current accounting; verify entitlements | done | audit intelligence §3† | - | tiers unchanged |  |
| Simulation of V2 policy at £1.99 | missing | - | - | none in docs/eval | small-medium; no approval needed |
| Plain-language fair-use terms, deferred/manual alternatives | partly | failure messages offer "Add as Item" | † | - | no fair-use text (small) |
| Per-purpose limits (bytes, tokens, calls, deadline, retries) | done | - | - | purposes.ts:57-86 |  |
| ... thread turns, OCR duration | partly | - | - | no turns (no threads) |  |
| Atomic reservation, monthly, burst, concurrency, breaker | done | - | - | 20261224100000† | limits ship 0 |
| Provider-specific caps; receipts/trips covered by money and breaker | partly | - | - | counts only for receipts/trip-ai (A7, SECURITY) | owner decision |
| Settle/release, idempotent, recheck on start and escalation | done | - | - | ledger.ts, gateway.ts:195-240 |  |
| Scoped cache of validated results; dedupe before AI | done | - | - | inbox content hash† |  |
| Batch for deferrable; warn for deadlines | done | - | - | inbox batch† |  |
| Deny stuffing/spam/off-topic; bounded loops | done | - | - | oversized gateway.ts:83 |  |
| Telemetry operational only; no raw content | done | - | - | ledger† |  |
| Monitor p50/p95, false filing, completion, cost per success | partly | - | - | cost rows and eval scorer only | no latency/success/correction metrics for live traffic (medium) |
| Cost distribution at 40..1,000 tasks, paid/free, abuse; propose caps | missing | - | - | none | small-medium |

## §8 Privacy and security

| Brief | Judgement | iPhone | Android | Server | Note / size |
|---|---|---|---|---|---|
| Owner legal review | blocked | B9 | - | - |  |
| Independent consent: AI, calendar, notifications, history, automation, email | partly | AI consents and notification settings; learned automation has only "Forget", no off | same | ai_consents | small |
| Withdraw halts queued work and purges | done | AskSettingsSection | † | gateway recheck† |  |
| Detect/minimise identifiers; EXIF; abstain | done | V1† | V1† | egress.ts, pii/ | known gaps listed; B14 |
| Egress at the only boundary incl. retries; intercepted tests | partly | - | - | ai-egress.test (inbox+assistant) | receipts/trip-ai/BYO outside (A7) |
| RLS, private storage, no client service secrets | done | † | † | tests† |  |
| Prompt injection controls; never claim proof | done | - | - | assistant.ts:9+; eval cases |  |
| Threat model: malicious client, invite abuse, replay, supply chain, backup, deletion | partly | - | - | SECURITY_PRIVACY table | no rows for supply chain, backup/restore, account deletion, invite abuse |
| Document retention/export/deletion lifecycle | partly | - | - | per-feature notes | no lifecycle section (small) |
| Incident triage, kill switches, rollback, support | partly | - | - | flags and rollback in OPERATIONS | no incident/support process (small) |
| Release gates on every deployment | blocked | B11; scripts/release-check.sh | - | - |  |
| Independent review by Anthropic, OpenAI, xAI | partly | Phase 8 (known) | - | projects/AI boundary reviewed | B3 for OpenAI; later servers and apps unreviewed |

## §9 Native integration and accessibility

| Brief | Judgement | iPhone | Android | Server | Note / size |
|---|---|---|---|---|---|
| Intents: Add item, Save, Start shopping, Start cooking, Next step | done | AppIntents*.swift | shortcuts.xml StartShopping†; cooking not audited | - |  |
| Intent: "Open list" | partly | ReadList speaks; no open-named-list intent | not judged | - | small |
| Intent: "Show today" | missing | no intent | none seen | - | small |
| Siri/Action Button/lock-screen entry | done | ControlIntents (V1)† | V1† | - |  |
| Share extension outbox, offline, expiry | done | V1† | V1† | - |  |
| Watch/widget: shopping checklist, itinerary next step | done | V1† | V1† | - |  |
| Watch/widget: current cooking step and timer | missing | none in ClearlistWidget or Watch | not audited | - | medium; A6 records only "no Live Activity" |
| No private lock-screen content by default | done | cooking alert generic | † | - |  |
| Android scope: audit and report before expanding | different | PLAN: port each phase | same | - |  |
| Test dark/light, sizes, Dynamic Type, VoiceOver, keyboard, offline, relaunch | partly | Phase 1 only so far | partial emulator run | - | Phase 8; B5 |
| Screenshot set; compare references | partly | known (Phase 8) | known | - | B10 for references |

## §10 Evaluation suite

| Brief | Judgement | iPhone | Android | Server | Note / size |
|---|---|---|---|---|---|
| Provider-neutral harness; synthetic truth | done | - | - | supabase/eval/ |  |
| Dev/holdout split, regressions, versioning | done | - | - | holdout.lock.json, regressions.json |  |
| 1,200+ cases meeting each category minimum | done | - | - | 1,357 (MODEL_EVALUATION table) | text only; unchecked by a person |
| Benchmark models, efforts, repeats | blocked | B1, B3 | - | - |  |
| Exact-field, intent, filing precision, coverage, CI bounds | done | - | - | eval/score.mjs, lib/stats.mjs† |  |
| Taps, acceptance, undo, multi-step metrics | partly | - | - | listed as not covered | medium |
| Actual tokens/cost/latency; promotion decision | blocked | B1 | - | - |  |
| Demonstrate zero-cost add, offline retry, ambiguous review, undo, injection | partly | unit tests† | † | tests† | not recorded as a demonstration |
| Demonstrate "complete multi-step dinner project" | missing | no flow | no flow | - | large |
| Outage, timeout, malformed, quota, revoked, resumed batch | done | - | - | ai-gateway/inbox tests† |  |
| Smoke set on normal CI (mock) | done | - | - | eval tests in release-check.sh |  |

## §11 Journeys

| Brief | Judgement | iPhone | Android | Server | Note / size |
|---|---|---|---|---|---|
| A: V1 lists-first upgrade, no AI, works in outage | done | flags off; no V2 AI calls | upgrade on emulator | - | final full regression pending |
| B: capture flight, hotel, restaurant; match/draft; ranked review | done | inbox destinations | † | pipeline |  |
| B: amended hotel links, edits preserved | partly | V1 reconcile; V2 sheet unreachable | not audited | - |  |
| B: Home shows cancellation deadline or travel gap | missing | neither | neither | - | medium |
| B: compare 1/2/3 bases; never books; limits explained | done | ViewsStaySheet | not audited | - |  |
| C: one request -> draft card, missing inputs, menu | missing | no dinner flow; project.create title only | same | no kind for it | large |
| C: use recorded allergies/diets conservatively | missing | no per-person dietary record (ModelsHouseholdMember); only recipe notes | same | - | medium-large |
| C: scaled needs, stock uncertainty, estimates, missing cost | partly | scaling yes; stock/price known missing | same | - |  |
| C: Review project (menu, shopping, prep graph, budget, assignments) and atomic create | missing | pieces exist separately | same | - | large |
| C: three cooks, own steps, timers, offline | done | Cooking together | not audited | cooking_sessions | fakes only |
| D: rule learned, explained, veto/reset; weekly card | partly | suggestion+forget; list and card missing (known) | same | rules |  |
| E: "Add milk to groceries" natively | done | AddToGroceryList intent; NativeCommand | † | - |  |
| E: "What's left before our trip?" scoped summary | done | Ask with chosen records† | † | summary.read | not exercised with a live model (B1) |
| E: "Move my theatre booking into the London trip" | missing | no move action or command | same | no kind | medium |
| E: voice denied/outage/approval/Undo truthful | done | † | † | - |  |
| F: injection, revoked member, concurrent limits, account deletion | done | † | † | tests† | per server tests; no scenario run |

## §12 Sequence, artifacts, workflow

| Brief | Judgement | iPhone | Android | Server | Note / size |
|---|---|---|---|---|---|
| Phase exit conditions met | partly | - | - | - | Phases 2-7 screens merging; Phase 8 open |
| Phase 9 email off | done | off (known) | - | - |  |
| PLAN.md with mapping, phases, decisions | done | docs/clearlist-v2/PLAN.md | - | - | mapping is per phase, not per brief sentence; no flag per requirement |
| PROGRESS.md: ID, status, commit, evidence, next, dependency | partly | per-branch prose; per-ID only Phase 0-1 | - | - | small |
| ARCHITECTURE.md | done | present | - | - |  |
| SECURITY_PRIVACY.md incl. processor register, retention, findings, owner review | partly | threats and flows | - | - | no retention section, findings list or owner-review list (small) |
| ACCEPTANCE.md exact criteria with evidence links | partly | §13 summary only, stale ("Android not started") | - | - | no journeys A-F, no links (small) |
| MODEL_EVALUATION.md | done | present; scores B1 | - | - |  |
| OPERATIONS.md: staging, observability, recovery, limits, incident, release | partly | flags, limits, rollback, checks | - | - | no staging provisioning, observability, backup/recovery or incident response |
| BLOCKERS.md | done | B1-B16 | - | - |  |
| No secrets/PII in artifacts | done | synthetic† | - | - |  |
| Full regressions at phase boundaries; record results | partly | partial runs recorded | partial | full backend passed | final pending |
| Final summary with costs, screenshots, owner actions | partly | Phase 8 (known) | - | - |  |

## §13 Definition of done

| Brief | Judgement | iPhone | Android | Server | Note / size |
|---|---|---|---|---|---|
| V1 preserved, full regression | partly | pending on merged branch | pending | - |  |
| Three tabs, contextual Analytics, AI-disabled usability | done | see §2.1 | † | - |  |
| Empty/loading/offline/permission/failed states tested; screenshots | partly | Phase 8 | Phase 8 | - |  |
| Group/project permissions, revocation, concurrency, migration verified | partly | device-side revocation untested | - | server tests |  |
| Gateway boundary tested with intercepted requests | done | - | - | ai-inbox-wire, ai-egress† |  |
| Quotas, reservations, breaker, measured costs, benchmark | blocked | B1 | - | - |  |
| Share capture, undo, rules, digest, physical device | blocked | B5 | - | - |  |
| Assistant: commands, drafts, scope, permissions, undo, errors | partly | see §2.5 | see §2.5 | - |  |
| Recipes/meals/cooking end to end | partly | start-cooking entry missing | cooking in progress | - |  |
| Accommodation comparison with sources and uncertainty | partly | see §2.8 | in progress | - |  |
| Holdout and automation validation | blocked | B1 | - | - |  |
| Privacy/threat/RLS/adversarial/deletion/reviewers | partly | Phase 8 (known) | - | - |  |
| Owner approval for release | blocked | B2, B9 | - | - |  |
| No placeholder or dead-end features advertised | partly | Ask recipe/meal cards dead-end; BookingChangeSheet unreachable | same Ask text† | - |  |

## §15 Recorded product decisions

| Brief | Judgement | iPhone | Android | Server | Note / size |
|---|---|---|---|---|---|
| Three tabs, Analytics contextual, start screen | done | see §2.1 | † | - |  |
| Anthropic initial provider | done | - | - | purposes.ts |  |
| Preview/review first; no silent sharing/purchases | done | † | † | policy |  |
| £1.99 stays a proposal; billing unchanged | done | unchanged | - | - |  |
