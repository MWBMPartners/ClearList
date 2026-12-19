# List groups, item rules and List Rules: agreed scope

This is everything the owner asked for or accepted on 18 Dec 2026, in one list. `DESIGN.md` must cover every line. A line with no design section counts as forgotten.

## A. Groups
1. A group holds several lists, for example for an event or a family. Lists of any type can go in; trips can't for now, because trip trees already use three levels.
2. A list is in at most one group.
3. Groups and their lists show on the home screen as a section or card that expands and collapses. A person can create a group, add a list, move a list in or out, rename it, archive it and delete it. The design must say what archiving or deleting a group does to its lists.
4. Personal (unshared) groups sync like personal lists: CloudKit on iOS, and Room plus the Supabase backup on Android.

## B. Sharing
5. Sharing the group gives access to all its lists, present and future, by invite link, as sharing works today.
6. A single list inside a group can be shared on its own, by invite link, as sharing works today.
7. A person's role on a list is the higher of their group role and their list role.
8. Someone who has only one list doesn't see the group's name or its other lists. To them it looks like a normal list.
9. Owners and admins add lists to a shared group and remove them from it. The design says what happens to access and to the list's own shares when a list moves in or out.
10. The membership rules already live apply at group level, the same as for lists:
    - any admin manages non-admins;
    - only the senior admin, the owner, manages admins and transfers ownership;
    - anyone can leave;
    - succession goes to the oldest admin, otherwise the longest-standing member.

## C. Item rules (every shared list, grouped or not)
11. Ticking off and unticking stay open to editors on any item, and the app records who ticked. This is not deleting.
12. Deleting means removing an item in any way: press and hold then Delete, swipe, multi-select, or moving it out of the list.
13. An item that isn't ticked can be deleted only by the person who added it, or by an admin or the owner.
14. Any editor can clear ticked items, one at a time or in bulk.
15. Nothing removed vanishes. Every removal goes to the list's "Done / removed" history, which shows who added the item, who ticked it, who removed it, and when. The person who added it and the admins can see the history and restore an item with one tap. Entries are purged after 30 days, and admins can empty the history earlier.
16. The activity feed logs each removal, for example "Sam cleared 6 ticked items". The apps offer the short undo they already use.
17. When someone leaves, the items they added stay. Their unticked items can be deleted only by admins; their ticked items can be cleared by anyone.

## D. List Rules (the owner's toggles)
18. A "List Rules" section sits in the list's settings. Only the owner (the creator, or whoever ownership was transferred to) can change it. Admins can always do everything, and removals always go to the history.
19. The toggles apply to members who can edit; viewers stay read-only.

    | Toggle | Default |
    | --- | --- |
    | Members can add items | on |
    | Members can tick items off | on |
    | Ticks need an admin's approval | off |
    | Members can clear ticked items | on |
    | Members can delete items they added | on |
20. Presets: Everyday, which is the defaults, and Chores, which turns approval on and clearing and deleting off. The panel shows "Custom" when the toggles match neither preset.
21. With approval on, a member's tick waits as "pending" until an admin confirms or rejects it, and admins are notified. Only confirmed ticked items can be cleared by members.
22. In a group, the owner sets the group's rules once, and every list in the group follows them by default. The owner can still change the rules of a single list inside the group; that override stands until it's reset to "follow the group". The design must say:
    - who may set an override;
    - what moving a list into a group does: it starts by following the group;
    - what moving a list out does: it keeps its effective rules as its own.
23. Changes to the rules are logged in the activity feed.

## E. Enforcement and compatibility
24. The server enforces every rule and toggle through RLS and triggers, race-safe, so older apps can't get round them.
25. With older apps:
    - a refused add, tick, clear or delete undoes itself cleanly, with no sync loop;
    - a pending tick shows as unticked;
    - a shared group shows as one list, as trips do;
    - a list shared on its own shows as a normal list.
26. Limits on lists per group, members, and history size follow the existing caps.

## F. Other features
27. Notifications: the `list-notify` audience covers groups and single-list members, plus alerts for pending approvals.
28. The Smart Inbox can file into lists inside groups.
29. Account deletion and succession work for group roots. The DB-01 name clearing applies to history rows.
30. The account export (`clearlist_account_export`) and Download My Data include groups, rules and history. Backup prune covers grouped lists.
31. Widgets, Lock Screen, Watch, Siri and App Intents, Shortcuts and search keep working for lists inside groups. The design must say what they show.
32. Bills, settlements and trip AI are unchanged; they stay per list or per trip.

## G. Apps and quality
33. Both apps need these screens:
    - creating a group;
    - adding or moving lists;
    - the share sheet ("Share group" or "Share this list only");
    - group member management;
    - List Rules with presets;
    - the pending-tick state, with approve and reject;
    - the history, with restore;
    - the undo toast.
34. Every new screen follows all five app styles (Native, Ledger, Tint, Soft, Compact), with Android per-style goldens and iOS gallery entries (`docs/STYLE_COVERAGE.md`).
35. All copy follows the no-promises privacy rule and is marked OWNER REVIEW where it is new.
36. Tests:
    - an RLS matrix for group, list and both roles;
    - matrices for the delete rule and for the List Rules;
    - old-app compatibility;
    - moving lists in and out;
    - account deletion with groups;
    - the history purge.

    Android ports mirror iOS, and the port map stays clean.
37. `android/docs/API_CONTRACT.md` and `supabase/ROLLOUT.md` are updated. The new migrations stay unapplied until the owner says so.

## H. Already in hand
38. Download My Data moves to Settings ▸ Account on both apps (DMD).
39. GDPR DB-02 is decided: a leaver's items stay and admins delete them. It is recorded in `docs/gdpr/FINDINGS.md`.

## Out of scope (not asked for)
- Trips inside groups.
- Group templates.
- Nested groups.
