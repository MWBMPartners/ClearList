# ClearList V2: acceptance

A line is "Passed" only with a command or screenshot recorded in [PROGRESS.md](PROGRESS.md).

| Definition of done (BRIEF §13) | Status |
| --- | --- |
| V1 build and features preserved; full regression run | Baseline recorded (PROGRESS, Phase 0). Full regression on the merged branch still to run: `scripts/release-check.sh` |
| Home, Lists, Groups; Insights; start preference; works with AI off | In progress |
| Empty, loading, offline, permission and failed states; accessibility; screenshots | Tabs on iOS: done in five styles, dark, largest text, right to left and iPhone Duo. The rest in progress |
| Group and project permissions, revocation, concurrent edits, migration | Server tests pass (`projects-*`, `groups-rls`, `v2-rollback`). Apps in progress |
| AI boundary: routing, schemas, minimisation, approval; requests intercepted in tests | Server tests pass (`ai-*`, `assistant*`), with mock providers only |
| Quotas, reservations, limits, breaker, measured cost | Server tests pass (`ai-ledger`). Cost is calculated, not measured ([MODEL_EVALUATION.md](MODEL_EVALUATION.md)); measuring is blocked by B1 |
| Capture, matching, review, undo, rules, digest; device check | Partly in V1; device check blocked by B5 |
| Assistant | Server built, tested and off. Screens finished on both phones on their own branches, merging |
| Recipes, meal plan, scaled shopping, cooking | Rules, storage and server pass. Cooking merged on iPhone, in progress on Android. Recipes and meal plans finished on both, merging |
| Itinerary and where to stay | Rules and storage pass. Screens in progress on both phones |
| Model holdout and automation validation | Not started; blocked by B1 |
| Privacy, threat model, adversarial tests, independent review | Threat model kept in SECURITY_PRIVACY. Projects and the AI boundary were reviewed on 22 December and their findings fixed. The later servers and both apps still need that review |
| Owner's review and explicit production approval | Not started; owner only |
| No advertised feature that doesn't work | Checked at each phase |

## Journeys (BRIEF §11)
None has been run from start to end yet: the screens they need are still merging. Each will be run on the iPhone simulator and the Android emulator with made-up data. What is missing is numbered as in [PROGRESS.md](PROGRESS.md).

| Journey | Works today | Still missing | Can't be shown without the owner |
| --- | --- | --- | --- |
| A. Lists first | Start on Lists, shared groceries, folders and sharing unchanged, no AI call. V1's data kept in an upgrade on the Android emulator | A full V1 regression on the merged branch; the same upgrade on iPhone | A real device |
| B. Travel through capture | Matching a booking to a trip, amended bookings, choosing a place to save, comparing bases | A cancel-by date and changed bookings (G1), Home's cards (G2) | Reading real files with a model (B1); live prices (B7) |
| C. Dinner party | Scaled recipes, cooking together, project roles | One request to a full plan (G5), stock and price hints (G3) | Allergies kept for each person (B17) |
| D. Learning | Learned places suggest, with a reason; Forget works | The list of learned places and the weekly card (G8) | - |
| E. Ask and Siri | "Add milk" without a model; approval and Undo | Moving a booking into a trip (G4) | Siri on a device (B5); a live answer (B1) |
| F. Abuse | Injected text, removed members, repeated requests and account deletion refuse as they should in server tests | Queued changes on a phone after removal (G12) | - |
