# Widgets, Live Activities, Watch and Wear: owner checklist

This lists what only the owner can do or approve before the widgets work ships. The build is on `claude/widgets`. The results of the checks that run on the build Mac are in the PR.

Nothing on this branch has been looked at on a real phone or watch. The simulator, the goldens and the unit tests are all that has run.

## Production (each a separate yes, in this order)

1. **Migrations. DONE on 20 Dec 2026 at 03:22 UTC** (owner's yes), right after the day's backup; see `supabase/ROLLOUT.md`. Apply `20261220100000_live_activities.sql` and `20261220100100_join_codes.sql`.
   - Both are additive and safe to re-run, and today's apps never call anything in them.
   - They go after the list-groups migrations, which are already live.
   - Before the push, the same compatibility check as on 18 and 19 Dec runs: the live code's test suite on the migrated schema. The push uses the day's 03:22 UTC backup as its fallback.
   - Details: `supabase/ROLLOUT.md`, "Live Activities and join codes".
2. **The `list-notify` function. DONE: v14 deployed on 20 Dec 2026 at 03:22 UTC.** Deploy it straight after the migrations.
   - It adds the kind `progress`: other members' ticks update a shopping Live Activity (iPhone) or the ongoing shopping notice (Android) with counts only, never item names.
   - It needs no new secret. The existing APNs `.p8` key also serves the Live Activity topic.
   - `inbox-worker` bundles the same changed push code, but its behaviour doesn't change. It can wait for its next deploy.
3. **App builds.** Ship them after steps 1 and 2.

## Decisions

4. **Child accounts on standalone watches (the one open question, DESIGN §13).**
   - A child who signs in on a Family Setup Apple Watch or a standalone Wear watch becomes a ClearList account holder. Under UK GDPR Article 8 and the Children's Code, that needs a lawful basis and possibly parental consent, and the privacy text doesn't cover it today.
   - Everything for it is built and switched off, in three places:
     - the server: `clearlist_watch_settings.standalone = false`;
     - iOS: `CLEARLIST_WATCH_STANDALONE`;
     - Android: `-Pclearlist.watchStandalone`.
   - While off, "Code for a Watch" is hidden on both phones, and a watch with no phone says to open ClearList on the phone.
   - To switch it on later, these come first:
     - the privacy wording;
     - the Watch's Sign in with Apple entitlement;
     - device tests of sign-in, join with a code, and a child's tick waiting for approval.
5. **The minimum watchOS is now 26.2** (it was 9.6), as the design set out for complications, double-tap and the new layouts. Watches that can't run watchOS 26.2 stop getting Watch app updates. **Accepted by the owner on 20 Dec 2026** ("I'm okay with only supporting the current watchOS").
6. **The Watch app icon stays the same in every style.** watchOS has no way to change an app's icon (checked in the watchOS 27.3 SDK). The Wear launcher icon does follow the phone's style.

## Privacy text

7. **The privacy policy should mention Live Activity push tokens.** **Done in the repo on 20 Dec 2026, at the owner's request:** `web/src/pages/Legal.tsx`, the published paragraph `#live-updates` under Notifications. It reaches the live site only when the website is published, which needs the "Deploy website" workflow; that is blocked while GitHub Actions can't start because of billing.
   - While a shopping Live Activity or notice runs on a shared list, ClearList keeps the device's push token, the activity's token (iPhone) and the list ids for at most 12 hours.
   - Apple and Google carry counts only.
   - The account export lists the registrations, never the tokens.
   - Join codes only need wording when item 4 is switched on.

## Device checks (the simulator does not count)

8. **Approve from a widget.** Tap Approve in the Chores widget, locked and unlocked. The app wakes, approves, and the widget updates. Do it on an iPhone and an Android phone.
9. **Live counts.**
   - Two phones share one list, and one of them runs a shopping Live Activity or notice. Ticks on the other phone update the counts within seconds.
   - With Proxyman, check that the APNs body holds only the two counts.
   - On iPhone, a solo trip keeps its item rows after a remote update. A combined trip shows counts only.
10. **Styles.** Look at every widget, the Lock Screen widgets, the Live Activity and the Dynamic Island in each of the five styles. Also check a tinted and a clear Home Screen, and StandBy.
11. **Apple Watch.**
    - Each screen and complication.
    - Double-tap on a Series 9, Ultra 2 or later.
    - Dictation when adding.
    - Approve and reject.
    - An item ticked while offline syncs when the phone is back.
12. **Wear OS.**
    - Change the phone's style, leave the watch app, and the launcher icon changes.
    - Check the tiles and complications on a real watch face.

## Wording to approve

13. **New copy.** This branch adds 88 `OWNER REVIEW` markers across iOS, Android and the Watch apps. They cover:
    - the widget names and descriptions;
    - the widgets' Style and Hide on Lock Screen options;
    - the Today, Group, Chores and Smart Inbox widget lines;
    - the approval notices;
    - the shopping and trip notices ("Next: …", "Directions");
    - the Watch and Wear screens ("Tick Next", "Add Item", "There was nothing to add.", "N left", "Done");
    - "Code for a Watch", hidden for now.

    Find them with `git diff origin/main...claude/widgets | grep -n "OWNER REVIEW"`. None of them promises anything.

## Known differences (for the record)

- **"Approve All"** appears only when every waiting tick is on one list. That's because an iOS widget button can name only one list; Android now does the same.
- **Trip day and Event countdown Live Activities** take a new style at their next update, not at once. Shopping activities redraw straight away.
- **A standalone Wear watch** (switched off) refreshes every 15 minutes while the app is open.
- **Android Ledger tiles** have no outline on their chips.

## Not needed this time

- **No CloudKit fields.** The widgets read the app's own snapshot.
