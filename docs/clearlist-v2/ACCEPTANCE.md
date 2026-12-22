# ClearList V2: acceptance

A line is "Passed" only with a command or screenshot recorded in [PROGRESS.md](PROGRESS.md).

| Definition of done (BRIEF §13) | Status |
| --- | --- |
| V1 build and features preserved; full regression run | Baseline recorded (PROGRESS, Phase 0). Full regression on the merged branch still to run: `scripts/release-check.sh` |
| Home, Lists, Groups; Insights; start preference; works with AI off | In progress |
| Empty, loading, offline, permission and failed states; accessibility; screenshots | Tabs on iOS: done in five styles, dark, largest text, right to left and iPhone Duo. The rest in progress |
| Group and project permissions, revocation, concurrent edits, migration | Server tests pass (`projects-*`, `groups-rls`, `v2-rollback`). Apps in progress |
| AI boundary: routing, schemas, minimisation, approval; requests intercepted in tests | Server tests pass (`ai-*`, `assistant*`), with mock providers only |
| Quotas, reservations, limits, breaker, measured cost | Server tests pass (`ai-ledger`). Cost not measured: blocked by B1 |
| Capture, matching, review, undo, rules, digest; device check | Partly in V1; device check blocked by B5 |
| Assistant | Server built, tested and off. iPhone screens in progress; Android not started |
| Recipes, meal plan, scaled shopping, cooking | Rules, storage and server pass. iPhone screens in progress; Android screens not started |
| Itinerary and where to stay | Rules pass. Storage in progress; screens not started |
| Model holdout and automation validation | Not started; blocked by B1 |
| Privacy, threat model, adversarial tests, independent review | Threat model kept in SECURITY_PRIVACY. Projects and the AI boundary were reviewed on 22 December and their findings fixed. The later servers and both apps still need that review |
| Owner's review and explicit production approval | Not started; owner only |
| No advertised feature that doesn't work | Checked at each phase |
