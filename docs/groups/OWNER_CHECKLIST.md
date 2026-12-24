# List groups, item rules and List Rules: owner checklist

What only the owner can do or approve before this ships. The build is on `claude/list-groups`, and every check that can run on the build Mac passes:

| Check | Result |
| --- | --- |
| Backend | 1926/1926 |
| deno | 14/14 |
| Web | 63 tests plus the build |
| Android | `./gradlew check` |
| iOS | build-for-testing, Release and Watch builds |
| Port map | 2 gaps; both need a device's ML Kit |

## Production (each a separate yes, in this order)

1. **Migrations. DONE on 19 Dec 2026 at 03:25 UTC** (owner's yes; see `supabase/ROLLOUT.md`). Apply `20261219100000_list_groups.sql` and `20261219100100_item_rules_history.sql`. Before the push, the same compatibility check as on 18 Dec runs: the live code's suite on the migrated schema. Older apps keep working (DESIGN §2.7):
   - a refused delete, tick or add undoes itself at the next pull;
   - a shared group shows as one list.
2. **The `list-notify` function. DONE: v13 on 19 Dec 2026 at 03:27 UTC** (since replaced by v14 on 20 Dec, which keeps these kinds). Deploy it after the migrations. It adds the `pending` and `reviewed` alert kinds.
3. **App builds.** Ship them after steps 1 and 2.

## iCloud (iOS)

4. **CloudKit fields.** Deploy these fields to the CloudKit Production schema before an iOS build with them ships:
   - **On `CD_List`:** `CD_groupID`, `CD_ruleMembersAdd`, `CD_ruleMembersTick`, `CD_ruleTickApproval`, `CD_ruleMembersClear`, `CD_ruleMembersDeleteOwn`, `CD_rulesFollowGroup`, `CD_rulesRev`.
   - **On `CD_ListItem`:** `CD_addedByUserID`, `CD_checkedByUserID`, `CD_tickPendingBy`, `CD_tickPendingAt`, `CD_tickPendingName`, `CD_tickAsked`.

   Also add the iOS 3.12 Smart Inbox fields if they're still pending.

## Device checks (the simulator does not count)

5. **Groups.** Two people on two phones, one iPhone and one Android:
   - share a group, and see a new list appear live;
   - share one list only, and see that the other person doesn't see the group;
   - move a list out of the group, and see it disappear for group-only members.
6. **Chores preset.**
   - A child's tick waits for approval.
   - The parent approves or rejects it, and the child is told.
   - The child can't delete or clear the parent's items.
   - The history shows everything, with Restore.
7. **Older app.** On an older app version, deleting someone else's unticked item brings it back with no loop.

## Wording to approve

8. **New copy.** There are about 107 `OWNER REVIEW` markers in iOS, Android and web for this feature. They cover:
   - the List Rules labels and presets;
   - the refusal notices;
   - the pending and history wording;
   - the group menus and "Through/in {group}";
   - the web invite page ("You're invited to join a folder … (N lists)").

   Find them with `git diff main...claude/list-groups | grep -n "OWNER REVIEW"`.

## Decisions already taken (for the record)

- **Proposals.** P1–P6 are accepted and P7 rejected (DESIGN §8): admins on any shared list, 50 members per list or group, sharing stays by invite link.
- **Removals.** The ticked/unticked removal rule, with the 30-day history, Restore and the activity log.
- **Rules inside a group.** A group's rules are the default for its lists, and the owner can customise any one list.
