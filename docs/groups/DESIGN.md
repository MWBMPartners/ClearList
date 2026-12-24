# List groups, item history and List Rules: design

GR-D, 18 December 2026. Branch `local/groups-design`, cut from `origin/main` at `213aac59`. Design only: nothing here is built or applied.

The scope is `docs/groups/SCOPE.md`: 39 numbered lines, the owner's requirements and later decisions. §9 maps every line to a section of this document.

**Inputs read.** Migrations:
- `20261107150000_trips`
- `20261107160000_bills` and `20261107160100_trip_bill_seams`
- `20261216150000_trip_ai`
- `20261217120000_membership_succession`
- `20261218150000_gdpr_account_erasure`, `…150200_gdpr_account_export` and `…150300_gdpr_personal_backup_prune`
- `20261019120000_collaboration_extras`
- the Smart Inbox context functions

Also read:
- `android/docs/API_CONTRACT.md` §2, §3, §5 and §8
- `supabase/functions/list-notify/handler.ts`

Two read-only audits checked the current iOS and Android sync code; their evidence is cited as iOS `SLSE` (`ServicesSharedListSyncEngine.swift`) and Android `Engine` (`core/data/…/SharedListSyncEngine.kt`). The current apps are the "older apps" once this ships.

---

## 1. Summary

**A group is a top-level list.** It is a row with `layout = 'group'`. Lists join it through a new column `grocery_lists.group_id`, not through `parent_list_id`.

**Groups reuse what lists already have.** Memberships and invites sit either on the group root (the whole group) or on one list in the group (that list only). A person's role on a list is the higher of the two. Two existing role helpers are rewritten, and every policy built on them follows: `clearlist_tree_role` and `clearlist_list_role`. Trips are untouched.

**Removing an item uses the existing `deleted_at` tombstone.** Every app version already hides and syncs tombstones. Three new server-stamped columns turn tombstones from the last 30 days into a restorable "Done / removed" history. After 30 days the content is scrubbed and the tombstone stays.

**List Rules are five typed columns** on the list (or trip, or group) root. Triggers enforce them for every client write. When an older app does something the rules forbid, the server accepts the request but does not apply it. The app's next pull then undoes the action on its own, with no error and nothing left queued.

---

## 2. Decisions

### 2.1 Groups: the model

**D1. A group is a `grocery_lists` row with `layout = 'group'`, and a list joins it through `group_id`.**

Reasons:
- **The tree columns break older apps.** Both current apps treat any row with `parent_list_id` as a trip stop: they file it into the Archive, and a member can't restore it (iOS `SLSE:2127-2130`, `ModelsTrip.swift:294`; Android `Engine:3120`, `ListRepository.kt:171-185`). A person invited to one list of a group would lose that list on an older app. `group_id` is a key older apps don't know, so they ignore it and show a normal list (scope 25).
- **Trips stay untouched.** The tree guard, tree delete, tree pull, the `has_bills` seam, the 50-list count, the `root_list_id` handover and `list_shares_tree_root` don't change.
- **The group reuses the membership machinery.** The group root is an ordinary root: `list_shares`, `share_invites`, `accept_invite`, the membership RPCs, admin grants, succession and the feed work on it as they are.
- **Older apps see the group as one plain list.** That is the trips precedent (scope 25).

**D2. Groups are one level deep.** (This is the server's rule. On a person's own devices any top-level list, trips too, can be in a folder: D46.)
- A grouped list is top level (`parent_list_id` NULL). It is never a trip root or stop, never a group, and never has children.
- A group root is never in a group and never in a tree.
- So there are no nested groups and no trips in groups (out of scope).

**D3. A group has one owner.**
- Every grouped list has the group root's `user_id`.
- When an admin moves a list they own into the group, the list is handed to the group's owner. The move is the admin's consent, and the app confirms it first.
- Reason: invites, owner rows, `list_shares_keep_owner`, bills, succession and the handover all assume one owner per membership root.
- So "group owner" and "list owner" never differ inside a group.

**D4. The group root holds no items in new apps.**
- It carries the name, emoji, accent colour and the group's rules.
- The server still accepts items on it, because an older app sees it as a plain list and can add to it. Refusing would fail the older app's whole bulk upsert (§5.1).
- New apps show any such items in an "Other items" section of the group page, only when there are some.

**D5. Caps follow the existing ones.**
- **Lists:** at most 50 live lists per group, not counting the root (the trip cap, hint `too_many`).
- **Members:** there is no member cap today, and this design adds none (P3).
- **History:** history is what was removed in the last 30 days, read in pages of at most 200 (§3.2).

### 2.2 Access

**D6. The effective role on a list is the higher of the root role and the group role.**
- For list L, the caller's role is `owner` if `L.user_id = caller`.
- Otherwise it is the higher (owner > editor > viewer) of two roles: their `list_shares` role on L's root (`COALESCE(root_list_id, id)`) and their role on `L.group_id`.
- Stops never have a `group_id`, and grouped lists are their own roots, so this is exact for every list.
- It is implemented by replacing the bodies of `clearlist_tree_role` and `clearlist_list_role`, keeping their signatures. Everything built on them follows: item and feed policies, bills (`clearlist_bill_list_role`), assignee checks, the membership RPCs and the export.
- The few places that read `list_shares` directly are rewritten in §3.1: the two `grocery_lists` policies, `list_rsvps` read, `clearlist_set_rsvp` and `clearlist_prepare_list_notification`.

**D7. Memberships and invites go on the group root or on one list.**
- On the group root, they cover every list in the group, present and future (scope 5).
- On a grouped list, they cover that list only (scope 6).
- `list_shares_tree_root` already allows both, because neither row has a parent.
- "Direct share" and "invite link" are the same `share_invites` link. One is sent through the system share sheet and the other copied (§6 of the contract).

**D8. A list-only member sees a normal list.**

They can read:
- the list row (its `group_id` is an opaque id they can't resolve);
- its items, feed and members;
- their own history entries.

The members reply includes the people who reach the list through the group, by name and role, because they tick, add and get assigned there. It never includes the group's name or id.

They can't read the group root, the other lists, or the group's feed. The group root's RLS (D6) enforces this. Apps show a list whose group they can't read as a normal list (scope 8).

**D9. Who counts as an admin.**
- On trip roots (as today) and group roots (new): the owner plus delegated admins (`trip_admins` rows).
- A grouped list's admins are its group's admins. There are no list-level admins inside a group.
- A plain list keeps the owner as its only admin, as today (P2).

### 2.3 Membership rules at group level (scope 10)

**D10. The existing RPCs work at group level.**

The membership RPCs are `clearlist_list_members`, `clearlist_set_member_role`, `clearlist_remove_member`, `clearlist_leave_list`, `clearlist_transfer_ownership` and `clearlist_set_trip_admin`.
- **Given a group's id**, they act on the group's memberships. Any admin manages non-admins. Only the owner manages admins and transfers ownership. Anyone may leave.
- **Given a grouped list's id**, they act on that list's own memberships, and the group's admins are its admins.
- **An owner can't transfer or leave one list of their group** (23514, hint `in_group`). Ownership follows the group.

**D11. Succession works for the group as a whole.**
- The successor is the group admin with the oldest grant, else the longest-standing group member. List-only members aren't candidates: they don't know the group exists.
- One handover moves everything:
  - the group root and every grouped list, deleted ones too;
  - the owner rows on lists that have their own memberships;
  - the revocation of every usable invite on any of them.

**D12. Account deletion hands groups over first.**
- First, every live group with another member goes whole to its successor.
- Then come the other roots with members, as today.
- A grouped list whose group found no successor leaves the group. It goes to its own successor, or goes with the account.

### 2.4 Moving, archiving and deleting (scope 3, 9)

**D13. Moving a list in** (`clearlist_group_add_list`; what the server can't hold is kept in the folder for that person only: D46):
- **Who:** the caller must own the list and be the group's owner or one of its admins.
- **The list's own shares stay.** Group members gain access.
- **Rules:** the list starts following the group's rules.
- **Ownership:** if the caller isn't the group's owner, the list goes to the group's owner. The caller keeps admin power through the group. If the list had its own members, the caller's owner row on it becomes an editor row, and the group owner gets the owner row. The list's usable invites are revoked, because they named the previous owner.
- **Refused** (23514 `clearlist_tree:`, hints in §4) when the list:
  - is a trip, stop or group, or has children;
  - is in another group (remove it first);
  - would make the group too full;
  - is deleted;
  - or the group is gone;
  - or the list has any bill or settlement (`has_bills`, as for trips: bill access follows list access).

**D14. Moving a list out** (`clearlist_group_remove_list`):
- **Who:** the group's owner or one of its admins.
- **The list** stays the group owner's top-level list. It keeps its own shares and its current effective rules.
- **Group-only members** lose access. Their assignments and RSVPs on it are released.
- **Refused** with a bill or settlement (`has_bills`).

**D15. Owners can also write `group_id` directly.**
- `group_id` joins the owner-only structure group (§5.1 of the contract), which personal groups need for the backup.
- A guard enforces D2, D3, D5 and D13.
- Every refusal uses the `clearlist_tree:` message prefix. Both apps already handle that prefix by dropping the structure part and snapping back (§5.4 of the contract), so an older owner app that turns a grouped list into a trip, or files it under one, is refused cleanly.

**D16. Archiving a group archives its root only.** `is_archived` is owner-only, as for a list. Apps show the group's lists with it in the Archive and read them as archived. Their rows don't change, and unarchiving brings them back.

**D17. Deleting a group offers two choices.** "Delete group, keep its lists" or "Delete group and its N lists".
- **On the server,** soft-deleting a group root detaches its live lists (`group_id` → NULL). They survive as the owner's top-level lists and keep their own shares.
- **"And its lists":** the app deletes each list first, by the normal list delete.
- **Older owner apps:** this is also safe when one deletes what looks to it like an empty list.

### 2.5 Removing items and the history (scope 11–17)

**D18. A removal is the existing tombstone** (`list_items.deleted_at`).
- The history is the tombstones removed in the last 30 days. There is no new table.
- Reason: every app version hides tombstones, pulls carry them, and an upsert never revives one (§5.3 and §5.7 of the contract). Older apps therefore can't show a removed item as live.

**D19. The server stamps each removal.**
- The columns are `removed_at`, `removed_by` and `removed_kind` (`removed`, `cleared` or `not_added`).
- `removed_at` is the server's clock and drives retention. `deleted_at` stays whatever the client sent, so a client can't backdate an entry to purge it early.
- Clients never write these columns.

**D20. The removal rule.**
- **Ticked** means `is_checked = true`. A pending tick (D33) and a crossed-out item are not ticked.
- **Author** means `list_items.user_id`. RLS sets it to the inserter, the stamp trigger pins it on update, and a deleted account's items go to the list's owner.
- A **non-admin editor** may:
  - remove a **ticked** item when "members can clear" is on;
  - remove an **unticked** item only if they added it and "members can delete their own" is on.
- **Admins** may remove anything.
- A **leaver's** unticked items are therefore admin-only, while anyone may clear their ticked ones (scope 17). A leaver who rejoins is again the author of their items.

**D21. The rule is race-safe.**
- A `BEFORE UPDATE OF deleted_at` trigger judges `OLD`. `OLD` is the latest committed row, because an UPDATE re-reads it under the row lock.
- So a tick and a removal racing on one item happen one after the other, and the second sees what the first did.
- Ticking someone's item and then clearing it needs no extra guard. Both acts are attributed (`checked_by_id`, `removed_by`), both show in the feed, and the item stays restorable for 30 days. The Chores preset blocks it outright.

**D22. A refused removal is accepted but not applied.**
- `deleted_at` stays NULL, and the row is returned with HTTP 2xx.
- **Older apps then** acknowledge the delete (iOS `SLSE:2511-2515`, Android `Engine:2646-2649`). Their next delta pull brings the live row, and they re-create the item (iOS `SLSE:1913-1917`, Android `Engine:2514`). Pulls are never echo-filtered (`SLSE:1812`, `Engine:1988` filter only realtime). The item comes back with no queue and no loop.
- **The feed row is retracted.** An older app posts the `deleted` row before the PATCH (§5.7 of the contract), so the trigger deletes that row.
- **Why not an error:** a 4xx or 5xx keeps the tombstone queued forever, re-sent on every launch, foreground and reconnect, with the item hidden locally (iOS `SLSE:2537`, Android `Engine:2663-2668`). An empty reply does the same after a members refetch (`SLSE:2547-2556`, `Engine:2681`).

**D23. Restoring goes through an RPC only.**
- Clients can't un-delete with a PATCH. The trigger keeps `deleted_at` instead.
- A restore returns the item exactly as it was, except that an item removed while ticked comes back unticked (scope 15).
- Older apps re-create a restored item at their next pull.

**D24. After 30 days the history entry is scrubbed, not hard-deleted.**
- The tombstone keeps its id, list, deletion times and kind. `user_id` becomes the list's owner, `name` becomes `''`, everything else becomes NULL or its default, and `purged_at` is set.
- Why not hard-delete: a stale device's fallback upsert (§5.3) or full-pull re-push (§5.6) would re-create a hard-deleted item, and a long-offline device needs the tombstone.
- Purged rows can't be restored. A client UPDATE of a purged row is skipped, so a stale device can't write content back into it.
- "Empty history" (admins) runs the same scrub at once.
- In-app copy doesn't promise erasure (scope 35).

**D25. The server records who ticked.**
- A new `checked_by_id` is server-stamped on every tick.
- `checked_by` stays the display text that clients send.
- The history and approvals need an id that a client can't make up (scope 11).

**D26. Clients may hard-DELETE an item only on a personal list.** The caller must be the owner, and no one else may be able to reach the list. No app hard-deletes today (both audits), so this only closes a way round the history.

**D27. Moving an item to another list is a copy plus a removal.** The removal follows D20.
- **New apps** offer "Copy to…" instead of "Move to…" when the person may not remove the item.
- **Older apps:** the copy lands, the removal is refused, and the original reappears. The result is a duplicate, never a loss.

**D28. The feed and the undo toast.**
- **Single removal:** keeps the `deleted` action. New apps render it as "Alex removed Bread".
- **Bulk clear:** posts one `cleared` row with `item_count` ("Sam cleared 6 ticked items").
- **Server-written rows:** `restored`, `history_emptied`, `rules_changed`, `tick_confirmed` and `tick_rejected`.
- **Older apps** drop actions they don't know (§5.9 of the contract).
- **Undo:** the 4-second undo toast is unchanged for single and bulk removals (iOS `deleteWithUndo`, Android `ItemDeleteUndo`).

### 2.6 List Rules (scope 18–23)

**D29. Storage.**
- The rules are typed columns on `grocery_lists`: five booleans, plus `rules_follow_group` and a revision counter `rules_rev`.
- A list's effective rules are the columns of its root (`COALESCE(root_list_id, id)`).
- A group's rules are copied into every list that follows the group, in the same transaction that changes them.
- So the item triggers read one row, and a list-only member can read their list's effective rules without seeing the group.

**D30. Who sets the rules.**
- Only the owner of the root sets them, through `clearlist_set_list_rules`. Admins don't.
- An ownership transfer moves the right, because the check reads the current owner.
- Trips: set on the trip root, and every stop follows.

**D31. Group rules and per-list overrides.**
- **Default:** the group's rules apply to every list in the group.
- **Override:** the owner can customise one list (`rules_follow_group = false`) and later "Reset to group".
- **Moving in** starts following the group, and any override is cleared.
- **Moving out** keeps the list's current columns, which are its effective rules, as its own.

**D32. What each toggle means for a non-admin editor.**

Viewers stay read-only and admins may do everything. The defaults are the "Everyday" preset.

| Action | Allowed when | An older app's refused action |
|---|---|---|
| Add an item | "Members can add items" | Stored as a "Not added" history entry (D34). It disappears at the next pull. |
| Tick an item they added | Always; with approval on, it becomes pending | Pending: it shows unticked at the next pull |
| Tick someone else's item | "Members can tick items off"; with approval on, it becomes pending | Dropped or pending: it shows unticked at the next pull |
| Untick an item | "Members can tick items off", or the item is theirs | Dropped: it shows ticked at the next pull |
| Cross out ("not needed") | Approval off, and ("Members can tick items off" or the item is theirs) (P1) | Dropped |
| Restore a crossed-out item | "Members can tick items off", or the item is theirs | Dropped |
| Clear a ticked item | "Members can clear ticked items" | The item reappears at the next pull |
| Delete an unticked item | The item is theirs, and "Members can delete items they added" | The item reappears at the next pull |
| Edit text or quantity, assign, set a due date or link | Always, as today | — |

The presets are computed, not stored:
- **Everyday:** all toggles on, except approval off.
- **Chores:** approval on, clearing off and deleting off; adding and ticking stay on.
- **Custom:** anything else.

**D33. Approval.**
- **Storage:** a pending tick is stored unticked (`is_checked = false`), with `tick_pending_by`, `tick_pending_at` and `tick_pending_name`. Older apps show it as unticked (scope 25).
- **Reviewing:** admins confirm or reject it, and the ticker can withdraw it, through `clearlist_review_ticks`. A confirm ticks the item in the ticker's name and time.
- **Notifications:** admins get a `pending` alert from list-notify. That includes ticks from older apps, whose `collected` call is turned into `pending` (§3.3).
- **Turning approval off** leaves existing pending ticks pending and reviewable.
- **Clearing:** only confirmed ticks count as ticked, so members can't clear pending ones (scope 21).

**D34. A refused add is stored as a history entry, not refused.**
- The insert is accepted as a tombstone with `removed_kind = 'not_added'`.
- An older app's next pull deletes the item. A full pull sees the tombstone, so the app never re-pushes the item as missing (§5.6 of the contract).
- An admin can restore the entry from the history, which approves the addition.
- Why not an error: a hard refusal fails the older app's whole bulk upsert, and the app retries it at every flush. A skipped insert would stay on that one device for ever.

**D35. A refused tick, untick or cross-out is dropped.**
- The trigger keeps the old check group and cross-out pair, and the write still bumps `updated_at`.
- This is the existing precedent (`list_items_cross_out`, §2.2 of the contract): the sender's next pull brings back the stored state.

**D36. A gate on the feed.** A trigger on `list_activity` drops any client-posted `added`, `checked`, `unchecked` or `cleared` row that describes an action refused or made pending under the rules. Older apps post those rows, and they would show actions that never happened.

### 2.7 Older apps (scope 25)

| Situation | What an older app shows and does | Why it is safe |
|---|---|---|
| A member of a shared group | One plain list with the group's name and emoji, usually empty. The group's lists don't show. | Trips precedent. The import doesn't fetch the children of a non-trip root (iOS `SLSE:2118-2121`; Android `isTreeRoot`, `Engine:2449`). |
| A list shared on its own inside a group | A normal list | `parent_list_id` is NULL; `group_id` is ignored |
| The owner's other device, not yet updated | The group root as an empty list; grouped lists as normal top-level lists. Sharing either one means the right thing (D7). | The old backup never sends `group_id`, so the server keeps it |
| An older owner app deletes the group root | Stop Sharing plus a soft delete, as for a list | The server detaches the lists, and they survive (D17) |
| An older owner app makes a grouped list a trip, or files it under one | The structure change snaps back | Refused with `clearlist_tree:` and hint `in_group`, which both apps already handle |
| A refused removal (an unticked item someone else added, or a toggle) | Acknowledged; reappears at the next pull | D22 |
| A refused add | Acknowledged; disappears at the next pull | D34 |
| A refused tick, untick or cross-out | Acknowledged; reverts at the next pull | D35 |
| A tick made pending | Shows unticked after the next pull; admins are alerted | D33 |
| An item restored from the history | Re-created at the next pull | D23 |
| An entry purged after 30 days | Nothing visible: the tombstone stays | D24 |
| Bulk "clear collected" under the defaults | Works for everyone | Ticked items are clearable |
| Moving an item to another stop | Copy lands; a refused removal leaves a duplicate | D27 |

The "next pull" happens on launch, on foreground, on reconnect, and when the list is opened (channel subscribe). That is iOS `SLSE:400, 413, 375, 608` and Android `Engine:289, 315, 328, 1798`.

### 2.8 Other features (scope 27–32)

**D37. Notifications.**
- `clearlist_prepare_list_notification` reads the actor's role with `clearlist_list_role`.
- The audience is the list's owner, the members on its root and the members on its group.
- A person is muted for a list if their row on its root or on its group is muted.
- `clearlist_set_list_muted` is unchanged. New apps pass the group's id to mute a whole group.
- There is a new kind, `pending`, sent to admins (D33).

**D38. Personal groups sync like personal lists** (scope 4).
- On iOS the group root and `groupID` sync through SwiftData and CloudKit. On Android they are stored in Room. Both send them to the write-only Supabase backup as part of the structure group, parents (group roots) first.
- Sharing a group follows trips' `shareTree`:
  1. upload the root and its lists as sole-writer rows;
  2. bootstrap the owner row on the root;
  3. upsert the items;
  4. create the invite on the root.

**D39. The Smart Inbox files into grouped lists** through the ordinary item path, so effective roles and the rules apply.
- List pickers show "List · Group" for people who can see the group.
- Pickers leave out group roots, and lists where the person may not add.
- The server side of the inbox is unchanged. Its context functions read only trips.

**D40. Widgets, Lock Screen, Watch, Siri, App Intents, Shortcuts and search.**
- Grouped lists are top-level lists, so every list picker and intent keeps working.
- Pickers and Spotlight leave out group roots (they hold no items) and show the subtitle "in {group}".
- An add or tick from these surfaces goes through the same sync and rules.
  - A refused add says so in the intent's reply ("Only admins can add items to {list}.", OWNER REVIEW).
  - A pending tick shows unticked, with a clock glyph where the row has room (widget medium and large, Watch).

**D41. Bills, settlements and trip AI are unchanged** (scope 32).
- They stay per list or per trip.
- Bill access follows the effective role (`clearlist_bill_list_role` → `clearlist_list_role`).
- Lists with bills can't change group (D13, D14).
- Trip AI checks `layout = 'itinerary'` itself (`clearlist_trip_ai_manager`), so group admins get no AI powers.

**D42. The account export and Download My Data** (scope 30).
- The export already covers:
  - group roots and their rule columns, through `lists` (what the person owns);
  - group memberships, through `memberships`;
  - the person's history entries, through `items` (tombstones they added).
- Two additions:
  - `items` also covers rows they removed, ticked or have pending, on lists they are still on;
  - `activity` covers the new actions.
- Download My Data (Settings ▸ Account, scope 38) renders the export as it is.

**D43. Backup prune treats grouped lists as shared when their group is shared.** A list counts as personal only if neither its root nor its group has a membership. Pruning a group root (`p_forget`) detaches its lists through the foreign key's `ON DELETE SET NULL`.

**D44. Account deletion** (scope 29).
- Succession follows D11 and D12.
- The DB-01 clearing reaches grouped lists and history rows, because its UPDATEs don't filter on `deleted_at`.
- The leaver's id is cleared from `removed_by`, `checked_by_id` and `tick_pending_by` on other people's rows.
- A pending tick by the leaver is dropped.

---

## 3. Migration plan

There are two migrations, both "step A": non-destructive and re-runnable. They stay **unapplied** until the owner says so (scope 37).

| File | Contents |
|---|---|
| `20261219100000_list_groups.sql` | §3.1 |
| `20261219100100_item_rules_history.sql` | §3.2 |

Conventions for both:
- **Functions:** `SECURITY DEFINER` (unless noted), `SET search_path = ''`, with `REVOKE ALL … FROM PUBLIC, anon, authenticated` on internal ones.
- **Client RPCs:** `EXECUTE` granted to `authenticated` only, with no caller id among the arguments.
- **"Client role"** means `current_user IN ('anon', 'authenticated')`. Use it in a trigger's `WHEN`, or inside an INVOKER function, as `list_shares_keep_owner` and `list_shares_write_guard` do.
- **Refusal messages:** structure refusals start with `clearlist_tree: `, rule refusals with `clearlist_rules: `, and membership refusals keep `clearlist_members: `.

### 3.1 `20261219100000_list_groups.sql`

**1. The column.**
```sql
ALTER TABLE public.grocery_lists
  ADD COLUMN group_id uuid CONSTRAINT grocery_lists_group_fk REFERENCES public.grocery_lists(id) ON DELETE SET NULL,
  ADD CONSTRAINT grocery_lists_group_shape CHECK (
    group_id IS DISTINCT FROM id
    AND (group_id IS NULL OR (parent_list_id IS NULL AND layout IS DISTINCT FROM 'itinerary' AND layout IS DISTINCT FROM 'group'))
    AND (layout IS DISTINCT FROM 'group' OR parent_list_id IS NULL));
CREATE INDEX idx_grocery_lists_group ON public.grocery_lists (group_id) WHERE group_id IS NOT NULL;
```
Realtime publishes the table without a column list, so the column reaches subscribers with no change.

**2. `grocery_lists_group_guard`** fires `BEFORE INSERT OR UPDATE OF group_id, layout, parent_list_id, user_id` and is DEFINER. It sorts before `grocery_lists_tree_guard`.

1. **Non-owner write.** For a client role's UPDATE where `OLD.user_id IS DISTINCT FROM auth.uid()`, set `NEW.group_id := OLD.group_id` and return. The tree guard restores the rest.
2. **Final owner.** Set `v_owner` to `OLD.user_id` for a client-role UPDATE, else to `NEW.user_id`.
3. **A group stays a group while it has lists.** If `OLD.layout = 'group'`, `NEW.layout` differs, and any row has `group_id = NEW.id`, set `NEW.layout := 'group'`.
4. **A group stays at the top level.** If `NEW.layout = 'group'` and `parent_list_id` or `group_id` is set, raise `clearlist_tree: a group stays at the top level` with hint `group_top_level`.
5. If `NEW.group_id IS NULL`, return.
6. **No trip in a group.** If `NEW.parent_list_id IS NOT NULL` or `NEW.layout = 'itinerary'`, raise `clearlist_tree: a list in a group can't be a trip or a stop` with hint `in_group`.
7. **Read the group.** Read the row `NEW.group_id` `FOR NO KEY UPDATE` (GB-02: the lock the touch of 4a takes; it was `FOR SHARE`). If it is missing, isn't `layout = 'group'`, or has a parent, raise hint `not_a_group`.
8. **Same owner.** If the group's `user_id` differs from `v_owner` and `current_setting('clearlist.owner_transfer', true)` differs from `NEW.group_id::text`, raise hint `other_owner`.
9. **On a move**, meaning an INSERT or a change of `group_id`, checks run in this order:
   1. `OLD.group_id` was set and differs: hint `in_other_group`.
   2. The group is soft-deleted: hint `group_missing`.
   3. Any row has `parent_list_id = NEW.id`: hint `has_children`.
   4. On UPDATE, any `bills` or `bill_settlements` row names `NEW.id`: hint `has_bills`.
   5. The group already has 50 or more live lists other than `NEW.id`: hint `too_many`.

   Every raise uses `ERRCODE '23514'`.

**3. `grocery_lists_group_delete`** fires `AFTER UPDATE OF deleted_at` `WHEN (OLD.deleted_at IS NULL AND NEW.deleted_at IS NOT NULL AND NEW.layout = 'group')`.
- It runs `UPDATE grocery_lists SET group_id = NULL WHERE group_id = NEW.id AND deleted_at IS NULL`.
- Deleted lists keep their `group_id`.

**4. `grocery_lists_group_release`** fires `AFTER UPDATE OF group_id` `WHEN (OLD.group_id IS NOT NULL AND NEW.group_id IS DISTINCT FROM OLD.group_id)`. For list `NEW.id` it:
- sets `assignee_id` and `assignee_name` to NULL on items whose `assignee_id` now has `clearlist_list_role(NEW.id, assignee_id) IS NULL`;
- deletes `list_rsvps` rows of `NEW.id` for users with no role left.

**4a. `grocery_lists_group_touch`** (GB-02, DEFINER) touches the group's row when a list joins or leaves it, so the group's channel hears every move (§5.2, §4 §5.23).
- Three row triggers: `AFTER UPDATE` `WHEN (NEW.group_id IS DISTINCT FROM OLD.group_id)` (no column list, so a value another trigger set counts too), `AFTER INSERT` `WHEN (NEW.group_id IS NOT NULL)` and `AFTER DELETE` `WHEN (OLD.group_id IS NOT NULL)`.
- Body: `UPDATE grocery_lists SET updated_at = now(), last_modified_by = auth.uid() WHERE id IN (OLD.group_id, NEW.group_id) AND deleted_at IS NULL`. It runs in the move's transaction, so a pull run on the event sees the move. `last_modified_by` is the mover, or null on a server path, so no member's app drops the event as its own echo.
- **No loop.** The touch names no column that any `grocery_lists` trigger watches, and a group's `group_id` is null, so it fires nothing further. A deleted group isn't touched: when a group is deleted, its own row is the event, not one touch per list it lets go.
- **Race-safe.** The move and the touch commit together. Two moves into one group queue on the group row at the guard (step 7), which now takes the touch's lock mode. So neither holds a share lock while it waits for the other's, and the 50-list count sees the other's move.
- A soft delete or archive of a grouped list keeps `group_id`, so it still arrives through `group_id=eq.G` and needs no touch.

**5. The role helpers.** These are `CREATE OR REPLACE`, with the same signatures and grants.
- `clearlist_tree_role(p_list)` returns `owner` when `l.user_id = auth.uid()`. Otherwise it returns `clearlist_role_max(r1, r2)`:
  - `r1` is the caller's `list_shares` role on `COALESCE(l.root_list_id, l.id)`;
  - `r2` is their role on `l.group_id`.
- `clearlist_list_role(p_list, p_user)` works the same way for any user.
- New internal function `clearlist_role_max(a text, b text) RETURNS text`, IMMUTABLE: `CASE WHEN 'owner' IN (a,b) THEN 'owner' WHEN 'editor' IN (a,b) THEN 'editor' WHEN 'viewer' IN (a,b) THEN 'viewer' END`.

**6. Policies and the RSVP RPC.**
- `"grocery_lists: read"`: `USING (user_id = uid OR is_list_member(COALESCE(root_list_id, id), uid) OR (group_id IS NOT NULL AND is_list_member(group_id, uid)))`.
- `"grocery_lists: update"`: the same, using `has_list_role(…, ARRAY['owner','editor'])`.
- `"list_rsvps: member read"`: `USING (public.clearlist_tree_role(list_id) IS NOT NULL)`.
- `clearlist_set_rsvp`: the membership test becomes `public.clearlist_list_role(p_list, auth.uid()) IS NOT NULL`.
- `list_items`, `list_activity`, bills, `list_shares` and `share_invites` keep their policies. The first three inherit the change through the helpers, and the last two stay per membership row.

**7. Admins.**
- `clearlist_delegated_admin`: the condition becomes `l.layout IN ('itinerary','group')`.
- `clearlist_member_admin(p_root, p_user)` requires that the user is active and the list is live and top level, and then accepts any of:
  - `l.user_id = p_user`;
  - `clearlist_delegated_admin(p_root, p_user)`;
  - `l.group_id IS NOT NULL` and `clearlist_delegated_admin(l.group_id, p_user)`, with the group live.
- `clearlist_successor`: the grant join accepts `layout IN ('itinerary','group')`.
- `clearlist_set_trip_admin`:
  - it accepts a live root with `layout IN ('itinerary','group')`;
  - both `clearlist_trip_ai_manager` checks become `clearlist_member_admin` (the same answer for trips);
  - the reply is unchanged.
- `grocery_lists_release_trip_admins`:
  - its `WHEN` becomes `OLD.parent_list_id IS NULL AND OLD.layout IN ('itinerary','group') AND (NEW.parent_list_id IS NOT NULL OR NEW.layout IS DISTINCT FROM OLD.layout OR NEW.user_id IS DISTINCT FROM OLD.user_id)` (drop and recreate the trigger);
  - in its body, the handover skip accepts `NEW.layout IN ('itinerary','group')`.
- New internal function `clearlist_item_admin(p_list uuid, p_user uuid) RETURNS boolean`. It is true when the user is active and any of these holds:
  - `l.user_id = p_user`;
  - `clearlist_delegated_admin(COALESCE(l.root_list_id, l.id), p_user)`;
  - `l.group_id IS NOT NULL` and `clearlist_delegated_admin(l.group_id, p_user)`.

**8. Locks.**
- `clearlist_members_lock(p_root, p_rows)` takes the same advisory key. With `p_rows` it locks, in this order and each in id order:
  1. the invites of `p_root`, then those of every list with `group_id = p_root`;
  2. their memberships;
  3. the grants on `p_root`;
  4. the lists with `id = p_root OR root_list_id = p_root OR group_id = p_root`.
- **Group key before list key.** Every membership RPC called with a grouped list's id first takes `clearlist_members_lock(l.group_id, false)`, then the list's own key. This way a group admin's demotion and that admin's change to a list serialise.

**9. The stamp.** In `clearlist_stamp_modified`, the `owner_transfer` exception for `grocery_lists` also passes when the setting equals `OLD.group_id::text`.

**10. `clearlist_hand_over(p_root, p_to, p_keep_previous)`.**
- Set `v_group := layout = 'group'`.
- When `p_root` is itself a grouped list (it is handed over alone, D12): in one UPDATE with `owner_transfer = p_root`, set `user_id = p_to` and `group_id = NULL`. The rest is as today.
- Otherwise:
  1. Update `user_id` where `id = p_root OR root_list_id = p_root OR group_id = p_root`.
  2. Root memberships and grants are handled as today, with `v_trip OR v_group` wherever `v_trip` gates the grant for the previous owner.
  3. On each grouped list that has any `list_shares` row:
     - the previous owner's `owner` row becomes `editor` (with `p_keep_previous`) or is deleted;
     - `p_to`'s row becomes `owner`, inserted if missing, with `display_name` from the profile.
  4. Revoke the usable invites on `p_root` and on every grouped list.

**11. The membership RPCs.**
- `clearlist_members_json(p_root, p_user)` gains these keys:
  - `isGroup`;
  - `groupId`: the list's `group_id` when `p_user` has a role on the group, else null;
  - `groupMembers`: for a grouped list, the group's rows in the `members` shape, including `isAdmin`; otherwise `[]`.
- Its other keys change as follows:
  - `canManageAdmins = (v_trip OR v_group) AND owner = p_user`;
  - `isAdmin` is computed for trips and groups;
  - `successorId` is null for a grouped list.
- `clearlist_set_member_role` and `clearlist_remove_member`: the "only the owner changes an admin" test becomes `clearlist_delegated_admin(v_root, p_member)` OR (`v_root` is grouped AND `clearlist_delegated_admin(group, p_member)`).
- `clearlist_leave_list`: when the caller owns the list and the list is grouped, raise `clearlist_members: leave the group instead` (23514, hint `in_group`).
- `clearlist_transfer_ownership`: on a grouped list, raise hint `in_group`.

**12. `clearlist_handover_shared_items(p_user)`**, the final body is in §3.2. Its loop:
1. First, live groups (`layout = 'group'`) owned by `p_user` with any other membership on the root, in id order: `clearlist_succeed`.
2. Then, as today, roots owned by `p_user` (grouped lists included) with another membership on the root.

`clearlist_release_list_names`: `v_lists` adds lists whose `group_id` is in the same set.

**13. The new RPCs.**
- `clearlist_group_add_list(p_group uuid, p_list uuid) → json`:
  1. Common checks; `p_group` and `p_list` must be non-null.
  2. The caller owns `p_list` (42501 `owner_only`).
  3. `clearlist_member_admin(p_group, caller)` (42501 `not_admin`).
  4. Take the group's lock, then the list's (`clearlist_members_lock(…, true)` for both).
  5. If `group_id = p_group` already, return.
  6. If the caller isn't the group's owner:
     1. Call `clearlist_hand_over(p_list, group_owner, false)`. With `false` it inserts no row: an existing owner row of the caller becomes `editor`, and usable invites are revoked.
     2. Then, only if `p_list` has any `list_shares` row, upsert the group owner's row as `owner`. Insert it with the profile's `display_name`, or on conflict set `role = 'owner'`.

     A list without members therefore gets no membership.
  7. `UPDATE … SET group_id = p_group` (the guard checks).

  It returns `{"groupId","listId","ownerId","moved":bool}`.
- `clearlist_group_remove_list(p_list uuid) → json`:
  1. Common checks; the list exists and the caller has a role on it (else 42501 `forbidden`).
  2. If `group_id` is null, return `moved:false`.
  3. `clearlist_member_admin(group, caller)` (`not_admin`).
  4. Any bill or settlement names it: 23514 `clearlist_tree: a list with bills can't leave its group`, hint `has_bills`.
  5. Take the group's lock; `SET group_id = NULL`.

  It returns the same shape.

**14. Invites.**
- `accept_invite`'s success reply gains `"layout"`.
- `preview_invite`'s reply gains `"layout"` and, for a group, `"list_count"` (its live lists).
- Nothing else changes.

**15. Notifications.** `clearlist_prepare_list_notification` keeps the body as in `20261107150000`, with these changes:
- the actor check is `clearlist_list_role(p_list, p_actor) IN ('owner','editor')`;
- both audiences add `UNION SELECT s.user_id FROM list_shares s WHERE s.list_id = v_list.group_id`;
- both mute tests check rows on `v_root` or `v_list.group_id`.

§3.2 replaces it again.

**16. Release triggers.**
- `list_shares_release_assignments`: the list set becomes `l.id = OLD.list_id OR l.root_list_id = OLD.list_id OR l.group_id = OLD.list_id`, and only items whose assignee has `clearlist_list_role(li.list_id, OLD.user_id) IS NULL` are cleared.
- `list_shares_release_extras`: delete the leaver's `list_rsvps` on `OLD.list_id` and on lists with `group_id = OLD.list_id`, where no role is left.

**17. Backup prune.** `clearlist_backup_personal` returns false also when `EXISTS (list_shares on the list's group_id)`. It locks the group row `FOR UPDATE` after the root.

### 3.2 `20261219100100_item_rules_history.sql`

**1. Columns.**
```sql
ALTER TABLE public.grocery_lists
  ADD COLUMN rule_members_add boolean NOT NULL DEFAULT true,
  ADD COLUMN rule_members_tick boolean NOT NULL DEFAULT true,
  ADD COLUMN rule_tick_approval boolean NOT NULL DEFAULT false,
  ADD COLUMN rule_members_clear boolean NOT NULL DEFAULT true,
  ADD COLUMN rule_members_delete_own boolean NOT NULL DEFAULT true,
  ADD COLUMN rules_follow_group boolean NOT NULL DEFAULT true,
  ADD COLUMN rules_rev integer NOT NULL DEFAULT 0 CONSTRAINT grocery_lists_rules_rev_range CHECK (rules_rev BETWEEN 0 AND 100000000);
ALTER TABLE public.list_items
  ADD COLUMN checked_by_id uuid,
  ADD COLUMN tick_pending_by uuid,
  ADD COLUMN tick_pending_at timestamptz CONSTRAINT list_items_tick_pending_at_finite CHECK (isfinite(tick_pending_at)),
  ADD COLUMN tick_pending_name text CONSTRAINT list_items_tick_pending_name_length CHECK (char_length(tick_pending_name) <= 200),
  ADD COLUMN removed_at timestamptz,
  ADD COLUMN removed_by uuid,
  ADD COLUMN removed_kind text CONSTRAINT list_items_removed_kind_check CHECK (removed_kind IN ('removed','cleared','not_added')),
  ADD COLUMN purged_at timestamptz,
  ADD CONSTRAINT list_items_tick_pending_whole CHECK ((tick_pending_by IS NULL) = (tick_pending_at IS NULL)
    AND (tick_pending_by IS NULL OR NOT is_checked));
CREATE INDEX idx_list_items_history ON public.list_items (list_id, removed_at DESC, id DESC)
  WHERE deleted_at IS NOT NULL AND purged_at IS NULL;
CREATE INDEX idx_list_items_purge ON public.list_items ((COALESCE(removed_at, deleted_at)))
  WHERE deleted_at IS NOT NULL AND purged_at IS NULL;
ALTER TABLE public.list_activity ADD COLUMN item_count integer
  CONSTRAINT list_activity_item_count_range CHECK (item_count BETWEEN 1 AND 100000);
```

Notes:
- The new id columns have no foreign key, like `last_modified_by`. The erasure clears them.
- `list_activity_action_check` is dropped and recreated with the 13 current values plus `cleared`, `restored`, `rules_changed`, `tick_confirmed`, `tick_rejected` and `history_emptied`.
- The `list_activity_admin_actions` trigger's `WHEN` list gains the last five, which are server-only.
- `clearlist_list_notifications`' kind CHECK (as recreated by `20261107160000:668`) gains `pending`.

**2. Internal helpers.**
- `clearlist_item_rules(p_list uuid)` returns `(add, tick, approval, clear, delete_own)` read from the row `COALESCE(root_list_id, id)` of `p_list`.
- `clearlist_retract_removal_feed(p_list uuid, p_user uuid, p_name text)` deletes the single newest `list_activity` row with that `list_id`, `user_id` and `action = 'deleted'`, where `item_name IS NOT DISTINCT FROM left(p_name, 1000)` and `created_at > now() - interval '10 minutes'`.

**3. Rules on lists.**
- **`grocery_lists_rules_pin`**, `BEFORE INSERT OR UPDATE OF` the seven rule columns, `WHEN` client role:
  - on UPDATE, restore all seven from `OLD`;
  - on INSERT, set the defaults (`true, true, false, true, true`, follow `true`, rev 0), or the group's five values when `NEW.group_id` is set.
- **`grocery_lists_rules_sync`**, `BEFORE UPDATE OF group_id`, for every role. It sorts after `grocery_lists_group_guard` and after `grocery_lists_rules_pin`, so a client's pinned values can't undo the copy:
  - when `NEW.group_id` is set and changed, copy the group's five columns, set `rules_follow_group := true` and add 1 to `rules_rev`;
  - when `NEW.group_id` becomes NULL, keep the five columns and set `rules_follow_group := true`.

**4. `list_items_rules_insert`** fires `BEFORE INSERT`, `WHEN` client role.
1. If a row with `NEW.id` already exists (the upsert will update it), return `NEW` unchanged.
2. Set `NEW.removed_* := NULL`, `NEW.purged_at := NULL` and `NEW.tick_pending_* := NULL`, and set `NEW.checked_by_id` to `auth.uid()` if `NEW.is_checked`, else NULL.
3. For an admin (`clearlist_item_admin`), return.
4. Read the rules. If "add" is off, store the row as a tombstone and return:
   - `deleted_at := now()`, `removed_at := now()`, `removed_by := uid` and `removed_kind := 'not_added'`.
5. If approval is on:
   - a `NEW.is_checked` becomes pending: `is_checked := false`, `checked_at := NULL`, `checked_by := NULL` and `checked_by_id := NULL`, with the pending triple set from `uid`, `now()` and the profile name (else the sent `checked_by`, else `'Someone'`);
   - a cross-out is dropped (`crossed_out_at := NULL`, `crossed_out_by := NULL`).

**5. `list_items_rules_tick`** fires `BEFORE UPDATE OF is_checked, checked_by, checked_at, crossed_out_at, crossed_out_by, checked_by_id, tick_pending_by, tick_pending_at, tick_pending_name`, `WHEN` client role. It sorts after `list_items_cross_out`.
1. **Pin.** Set `NEW.checked_by_id` and the pending triple from `OLD`, and keep the sent name as `v_sent := NEW.checked_by`.
2. Compute the transitions:

   | Variable | Meaning |
   |---|---|
   | `tick_on` | `NOT OLD.is_checked AND NEW.is_checked` |
   | `tick_off` | the reverse of `tick_on` |
   | `cross_on` | `OLD.crossed_out_at IS NULL AND NEW.crossed_out_at IS NOT NULL` |
   | `cross_off` | `OLD.crossed_out_at` set, `NEW.crossed_out_at` NULL and `NOT NEW.is_checked` |
   | `own` | `OLD.user_id = uid` |

   `revert()` restores `is_checked`, `checked_by`, `checked_at`, `crossed_out_at` and `crossed_out_by` from `OLD`.
3. **Admin.** On `tick_on`, set `checked_by_id := uid`. On `tick_on` or `cross_on`, clear the pending triple. On `tick_off`, set `checked_by_id := NULL`. Return.
4. **Non-admin**, with `may := rules.tick OR own`:
   - `tick_on` and not `may`: `revert()`.
   - `tick_on` and approval on: `revert()`. Then, if the pending triple is empty, set it from `uid`, `now()` and the profile name (else `v_sent`, else `'Someone'`).
   - `tick_on` otherwise: `checked_by_id := uid`, and clear the pending triple.
   - `tick_off`: if not `may`, `revert()`; else `checked_by_id := NULL`.
   - `cross_on` without `tick_on`, when not `may` or approval is on: restore the cross-out pair from `OLD`.
   - `cross_off` when not `may`: restore the pair from `OLD`.

**6. `list_items_rules_remove`** fires `BEFORE UPDATE OF deleted_at, removed_at, removed_by, removed_kind, purged_at`, `WHEN` client role. It is DEFINER, and its role test comes from the `WHEN`.
1. **Pin.** Set `NEW.removed_at`, `removed_by`, `removed_kind` and `purged_at` from `OLD`.
2. **No revival.** If `OLD.deleted_at IS NOT NULL`, set `NEW.deleted_at := OLD.deleted_at` and return. A client can't revive a tombstone or move its time.
3. If `NEW.deleted_at IS NULL`, return.
4. **Decide.** Let `ticked := OLD.is_checked` and `own := OLD.user_id = uid`. The removal is allowed when any of these holds:
   - `clearlist_item_admin(OLD.list_id, uid)`;
   - `ticked` AND `rules.clear`;
   - NOT `ticked` AND `own` AND `rules.delete_own`.
5. **Refused:** `NEW.deleted_at := NULL`, then `PERFORM clearlist_retract_removal_feed(OLD.list_id, uid, OLD.name)`, then return `NEW`.
6. **Allowed:** `removed_at := now()`, `removed_by := uid` and `removed_kind := CASE WHEN ticked THEN 'cleared' ELSE 'removed' END`, and clear the pending triple.

The owner's list-wide item delete (§5.10 of the contract) and the stop-delete cascade (an INVOKER trigger, running as the owner) take the admin path.

**7. `list_items_purged_frozen`** fires `BEFORE UPDATE`, `WHEN (OLD.purged_at IS NOT NULL AND current_user IN ('anon','authenticated'))`, and returns NULL. The client's update of a purged tombstone is skipped, and PostgREST still answers 2xx.

**8. `list_activity_rules_gate`** fires `BEFORE INSERT ON list_activity`, `WHEN` client role. For a poster who isn't an admin of `NEW.list_id`, return NULL (the row is skipped) when:

| Action | Skipped when |
|---|---|
| `added` | rules.add is off |
| `checked` | approval is on, or (rules.tick is off and no live item in the list has `user_id = poster` and `name = NEW.item_name`) |
| `unchecked` | rules.tick is off and no such own item exists |
| `cleared` | rules.clear is off |

**9. The hard DELETE policy.** `"list_items: delete"` becomes `USING (public.clearlist_tree_role(list_id) = 'owner' AND public.clearlist_list_personal(list_id))`. The new STABLE helper `clearlist_list_personal(p_list)` is true when there is no membership on the list's root or its group.

**10. Client RPCs.** The common refusals are these, as for the membership RPCs:

| Code | Message | Hint | When |
|---|---|---|---|
| 42501 | "Not a member of this list" | `account_unavailable` | no session, or an account being deleted |
| 42501 | "Not a member of this list" | `forbidden` | not on the live list, or no such list (the same answer for any id) |
| 22023 | "Invalid request" | `invalid_request` | a null or malformed argument |
| 42501 | "Only admins can do this" | `not_admin` | |
| 42501 | "Only the owner can do this" | `owner_only` | |

- **`clearlist_set_list_rules(p_list uuid, p_rules jsonb DEFAULT NULL, p_follow_group boolean DEFAULT false) → json`**
  1. `R := COALESCE(root_list_id, id)`. `R` must be live and the caller must be its owner (`owner_only`).
  2. If `p_follow_group` is true, `R` must be grouped (else `invalid_request`). Copy the group's five values and set `rules_follow_group := true`.
  3. Otherwise `p_rules` must be an object with exactly the keys `membersAdd`, `membersTick`, `tickApproval`, `membersClear` and `membersDeleteOwn`, all booleans (else `invalid_request`). Write them to `R`, and set `rules_follow_group := false` if `R` is grouped.
  4. If `R` is a group root, also write the five values to every list with `group_id = R AND rules_follow_group`, live or deleted.
  5. Lock `R`, then those lists, `FOR UPDATE` in id order.
  6. Add 1 to `rules_rev` on each changed row. An unchanged call writes nothing and logs nothing.
  7. **Feed:** one `rules_changed` row on `R` with `item_name` = the preset (`everyday`, `chores`, `custom` or `group` for a reset). For a group root, also one on each following list that has its own memberships, so list-only members see it (scope 23).
  8. **Reply:** `{"listId","rules":{…5…},"followGroup","inGroup","groupId","rev","preset"}`, where `groupId` is set only for the owner.
- **`clearlist_review_ticks(p_list uuid, p_items uuid[], p_action text) → json`**, with `p_action` one of `confirm`, `reject` or `withdraw`, and 1–500 ids.
  - `confirm` and `reject` need `clearlist_item_admin`. `withdraw` acts only on the caller's own pending ticks; an admin's `withdraw` is a reject.
  - Items of `p_list` that are live and pending are locked `FOR UPDATE` in id order. Others are `skipped`.
  - **Confirm:** `is_checked := true`, `checked_at := tick_pending_at`, `checked_by := tick_pending_name`, `checked_by_id := tick_pending_by`; the cross-out pair and the pending triple become NULL.
  - **Reject or withdraw:** the pending triple becomes NULL.
  - **Feed:** one `tick_confirmed` or `tick_rejected` row, with `item_count`, `item_name` when there is one item, and `target_name` when there is one ticker.
  - **Reply:** `{"listId","confirmed":[],"rejected":[],"withdrawn":[],"skipped":[]}`.
- **`clearlist_item_history(p_list uuid, p_before text DEFAULT NULL, p_limit integer DEFAULT 100) → json`**
  - **Who:** any role on the list, viewers included.
  - **Rows:** tombstones of `p_list` with `removed_at > now() - interval '30 days' AND purged_at IS NULL`. Admins get all of them; others only those with `user_id = caller`.
  - **Order:** `removed_at DESC, id DESC`. The cursor is `"<removed_at Z>|<id>"`; the limit is 1–200.
  - **Each entry:**
    - the item: `id`, `name`, `emoji`, `quantity`, `unit` and `notes`;
    - who added it: `addedBy` (`added_by`), `addedById` (`user_id`) and `addedAt` (`created_at`);
    - who ticked it: `checkedBy`, `checkedById` and `checkedAt`;
    - who crossed it out: `crossedOutBy` and `crossedOutAt`;
    - the removal: `kind` (`removed_kind`), `removedById`, `removedAt`, and `removedBy` (the membership name on the root or group, else the profile name, else null);
    - `canRestore`.
  - **Reply:** `{"listId","entries":[…],"cursor":…|null,"canEmpty":<admin>}`.
- **`clearlist_restore_items(p_list uuid, p_items uuid[]) → json`**, 1–100 ids.
  - The list must be live. An item can be restored when it is a tombstone of `p_list`, `purged_at IS NULL`, and `removed_at` is within 30 days, and the caller is either:
    - an admin; or
    - its author (`user_id = caller`), with role `owner` or `editor`, and rules.add on.
  - Others are `skipped`. Rows are locked in id order.
  - **Each restore** sets `deleted_at` and the `removed_*` columns to NULL and clears the pending triple. If `removed_kind` was `cleared`, it also sets `is_checked := false` and `checked_at`, `checked_by` and `checked_by_id` to NULL.
  - **Feed:** one `restored` row with `item_count`, and `item_name` when there is one item.
  - **Reply:** `{"listId","restored":[],"skipped":[]}`.
- **`clearlist_empty_item_history(p_list uuid) → json`**: admin only. It runs `clearlist_scrub_items` on every unpurged tombstone of `p_list`, writes a `history_emptied` row, and replies `{"listId","purged":n}`.

**11. The purge.**
- `clearlist_scrub_items(p_ids uuid[])` is internal. Its single UPDATE:
  - keeps `id`, `list_id`, `deleted_at`, `created_at`, `removed_at`, `removed_kind`, `sort_order`, `version` and `updated_at` (the last two move through their triggers);
  - sets `user_id` to the list's owner, `name` to `''` and `purged_at` to `now()`;
  - sets every other column to NULL where nullable, else to its column default: `quantity` 1, `unit 'each'`, `category 'other'`, `is_checked` false, `source 'manual'`. That includes `last_modified_by` and every id and name column.

  Every NOT VALID CHECK holds after the scrub.
- `clearlist_purge_item_history(p_limit integer DEFAULT 5000) RETURNS integer` is service role only. It scrubs up to `p_limit` rows with `deleted_at IS NOT NULL AND purged_at IS NULL AND COALESCE(removed_at, deleted_at) < now() - interval '30 days'`, oldest first.
- pg_cron job `purge-item-history` runs at `17 * * * *` (hourly, so the first backlog of old tombstones spreads out). It is scheduled as in `20261128180000` (unschedule by name, then schedule), only where `cron.schedule` exists.

**12. Notifications** (final body of `clearlist_prepare_list_notification`, keeping §3.1's group audience).
- `p_kind` accepts `pending`.
- `collected` from an actor who isn't an admin, on a list whose rules have approval on, is handled as `pending`.
- `pending` works like this:
  - **Items:** those of `p_list` with `tick_pending_by = p_actor AND tick_pending_at > COALESCE(v_last, now() - interval '12 hours')`.
  - **Audience:** the list's admins (the owner, plus delegated admins of the root and the group, all active), minus the actor and muted members, and minus anyone with `items_collected = false`.
  - **Rate gap:** 60 s. The batch shape is `collected`'s, with `all_done = false`.

**13. The export** (`clearlist_account_export`, the `items` section predicate). Add `OR ((x.removed_by = $1 OR x.checked_by_id = $1 OR x.tick_pending_by = $1) AND public.clearlist_list_role(x.list_id, $1) IS NOT NULL)`. Nothing else changes.

**14. Erasure** (the final bodies; they keep §3.1's changes).
- `clearlist_release_list_names` also, on other people's rows:
  - sets `removed_by` and `checked_by_id` to NULL where they equal `p_user`;
  - clears the pending triple where `tick_pending_by = p_user`.
- `clearlist_handover_shared_items`, in the update of the leaver's own items, also sets `checked_by_id`, `removed_by` and the pending triple to NULL where they are the leaver's.

### 3.3 Edge function `list-notify`

- `Kind` and `KINDS` add `"pending"`.
- The body for `pending` is `{"listId","kind":"pending"}`.
- `message()` for `pending`: `` `${actor} ticked ${items}. Tap to approve.` `` (OWNER REVIEW).
- Sealed push (E2E) and the rest are unchanged.
- Tests go in `supabase/tests/list-notify-*.test.mjs`.

### 3.4 Rollout (`supabase/ROLLOUT.md`, added in the build commit)

- **Order:** §3.1, then §3.2, then deploy `list-notify`, then the apps. Every new column is nullable or has a default, and older apps never send one, so the server can go first.
- **New apps** send `group_id` and read the new columns. They need both migrations live before a TestFlight or Play build (`PGRST204` otherwise, as M5).
- **iOS CloudKit schema:** deploy the new optional `ClearList` and `ListItem` attributes to production, as M5's structure fields were.
- **Pre-check:** no row has `layout = 'group'` (`SELECT count(*)`), because the new CHECK assumes none.
- **After apply,** watch the hourly purge. The first runs scrub every tombstone older than 30 days, and members' next delta pulls re-receive those tombstones once.
- **Approval:** the owner applies, as for every migration (scope 37).

---

## 4. API contract changes (for `android/docs/API_CONTRACT.md`)

The build commit pastes these into the contract next to the sections named. They describe the server after §3.

**§2.1 `grocery_lists`: new rows**

| Column | Type | Null / default / constraint | Apps |
|---|---|---|---|
| `group_id` | uuid | null = not in a group; FK `grocery_lists(id)` ON DELETE SET NULL; CHECK `grocery_lists_group_shape` | W (owner only, structure group) / R |
| `rule_members_add`, `rule_members_tick`, `rule_members_clear`, `rule_members_delete_own` | bool | NOT NULL default true; **pinned for clients** | R |
| `rule_tick_approval` | bool | NOT NULL default false; pinned | R |
| `rules_follow_group` | bool | NOT NULL default true; meaningful on a grouped list; pinned | R |
| `rules_rev` | int | NOT NULL default 0; +1 per change; pinned | R |

**Groups.**
- A group is a top-level row with `layout = 'group'`. Its lists have `group_id` set to it.
- A grouped list is top level and is never `'itinerary'` or `'group'`. It has no children, and the same owner as its group. A group holds at most 50 live lists.
- The **structure group** is now five columns: `layout`, `parent_list_id`, `root_list_id`, `sort_order_in_parent` and `group_id`. All five go once any is set; sole-writer rows always send all five; only the owner sends them.
- Refusals use the same shape as the trip ones (23514 with `clearlist_tree: …`). New hints:

| `hint` | When |
|---|---|
| `group_top_level` | a `'group'` row with a parent or a group |
| `in_group` | a grouped list would become a trip or a stop |
| `not_a_group` | `group_id` names a row that isn't a live top-level group |
| `in_other_group` | moving from one group straight to another |
| `group_missing` | moving a list into a soft-deleted group (an INSERT naming one is stored outside the group instead, GB-01) |
| `deleted` | `clearlist_group_add_list` on a deleted list (GB-01) |

Existing hints reused: `other_owner`, `has_children` (also: a list with stops can't become a group), `has_bills` (also: an owner's direct write moving a list out of its group, GB-01) and `too_many`.

A group admin who isn't the owner can't create a list straight into the group (`other_owner`): they create their own list and call §3.36, which hands it to the group's owner (GB-01).

**Triggers.**
- `grocery_lists_group_guard`, `grocery_lists_group_delete` and `grocery_lists_group_release` (§3.1 2–4).
- `grocery_lists_rules_pin` and `grocery_lists_rules_sync` (§3.2 3).

**RLS.** SELECT and UPDATE also accept a membership on `group_id`.

**§2.2 `list_items`: new rows**

| Column | Type | Constraint | Apps |
|---|---|---|---|
| `checked_by_id` | uuid | server-stamped on tick, NULL on untick | R |
| `tick_pending_by`, `tick_pending_at`, `tick_pending_name` | uuid, timestamptz, text ≤ 200 | all set or all null; never with `is_checked` | R |
| `removed_at`, `removed_by` | timestamptz, uuid | server-stamped when `deleted_at` is first set | R |
| `removed_kind` | text | `removed`, `cleared` or `not_added` | R |
| `purged_at` | timestamptz | set by the 30-day scrub | R |

**Rules on items.** Triggers `list_items_rules_insert`, `list_items_rules_tick`, `list_items_rules_remove` and `list_items_purged_frozen` (§3.2 4–7). A refused or pending write is **never an error**:

| What the client sends | What the server stores |
|---|---|
| An add (members-add off) | A `not_added` tombstone |
| A tick (approval on) | Pending: `is_checked` stays false |
| A refused tick, untick or cross-out | The old values are kept |
| A refused removal | `deleted_at` stays NULL; the row is returned |
| `deleted_at` NULL on a tombstone | Ignored |
| Any write to a purged row | Skipped |

Every accepted-but-changed write bumps `updated_at`, so the sender's next pull brings the stored state. The removal rule is in D20, and the toggle table in D32.

**RLS.** DELETE becomes owner-only on a personal list (§3.2 9).

**§2.3 and §2.4: memberships and invites.**
- Rows may be on a group root or on a grouped list.
- The **membership authority** table gains a "Group admin" column, the same as "Delegated admin".
- A grouped list's admins are its group's.
- An owner can't leave or transfer one grouped list (23514 `in_group`).
- The handover moves the whole group (D11).

**§2.5 `list_activity`.**
- New column `item_count` (int, 1–100000).
- New actions: `cleared` (client-posted, one per bulk clear), `restored`, `rules_changed` (`item_name` = the preset key), `tick_confirmed`, `tick_rejected` and `history_emptied`. The last five are server-only; a client insert gets 42501.
- Trigger `list_activity_rules_gate` skips client rows for refused or pending actions.

**§3.1 and §3.2.** Both `accept_invite` success replies (new member and `already_member`) gain `"layout"` (the root's: `null`, `"itinerary"` or `"group"`). A new join is refused once the root holds 50 memberships, the owner's row included (P3; nobody already on it is affected): `{"error":"This list already has 50 members"}` or, for a group, `{"error":"This group already has 50 members"}`. The `preview_invite` reply gains `"layout"` and `"list_count"`: a group's live lists, `null` for anything else (P5).

**§3.7.** To mute a group, pass the group's id. For a grouped list, a person counts as muted if their row on the list or on its group is muted.

**§3.12 `list-notify`.**
- New kind `pending` (`{"listId","kind":"pending"}`): to the list's admins. "Sam ticked Bins. Tap to approve." (OWNER REVIEW)
- `collected` from a non-admin on an approval list is treated as `pending`.
- New kind `reviewed` (P6, `{"listId","kind":"reviewed"}`), sent by an admin's app after §3.39 confirms or rejects: one alert per person whose ticks the caller reviewed since their last such batch, "Olive approved Bins" or "Olive didn't approve Bins" (OWNER REVIEW). A ticker's own withdraw sends nothing.
- Audiences include group members.

**§3.28.** `clearlist_set_trip_admin` accepts any live top-level list that isn't in a group: a trip, a group, or a plain shared list (P2). A stop or a grouped list gets 22023 `invalid_request` (a grouped list's admins are its group's). The caller must manage the list's members (`clearlist_member_admin`; on a trip the same answer as before); the reply is unchanged. Trip AI powers stay with trips (`clearlist_trip_ai_manager` still reads `layout = 'itinerary'`).

**§3.31–§3.35.** New reply keys, on every reply: `isGroup`; `groupId` (the list's group, only when the caller has a role on the group, else `null`); `groupMembers` (for a grouped list, the group's memberships in the `members` shape, `isAdmin` included; `[]` otherwise). Changed keys (GB-01): `isAdmin` is computed on every root (P2); `canManageAdmins` and `canTransfer` are true for the owner of any root that isn't in a group, and false on a grouped list (its admins and its owner are its group's: manage them through the group's own reply and §3.28 on the group); `successorId` is `null` on a grouped list.
- `clearlist_leave_list` by the owner of a grouped list: 23514 `clearlist_members: leave the group instead`, hint `in_group`.
- `clearlist_transfer_ownership` on a grouped list: after the `owner_only` check, 23514 `clearlist_members: transfer the group instead`, hint `in_group`.

**§3.36 `clearlist_group_add_list(p_group uuid, p_list uuid) → json`** and **§3.37 `clearlist_group_remove_list(p_list uuid) → json`**: §3.1 13, refusals D13 and D14. Reply: `{"groupId","listId","ownerId","moved"}`; `moved` is false when nothing changed (already in that group; not in a group). For §3.37, `groupId` is the group the list left (`null` when it wasn't in one).
- §3.36 refusals, in order: 22023 `invalid_request` (a null argument); 42501 `forbidden` (no role on the list); 42501 `owner_only` (not the list's owner); 42501 `forbidden` (no role on the group); 23514 `not_a_group`, `group_missing`; 42501 `not_admin`; 23514 `deleted` (the list is deleted); then the guard's `in_group`, `group_top_level`, `in_other_group`, `has_children`, `has_bills`, `too_many`.
- §3.37 refusals: 22023 `invalid_request`; 42501 `forbidden` (no role on the list); 42501 `not_admin`; 23514 `has_bills`.

**§3.38 `clearlist_set_list_rules(p_list uuid, p_rules jsonb, p_follow_group bool) → json`**. Example:
```json
{"p_list":"…","p_rules":{"membersAdd":true,"membersTick":true,"tickApproval":true,"membersClear":false,"membersDeleteOwn":false}}
→ {"listId":"…","rules":{…},"followGroup":false,"inGroup":false,"groupId":null,"rev":3,"preset":"chores"}
```
Reset a grouped list with `{"p_list":"…","p_follow_group":true}`. `listId` is the root whose rules were set (a stop's: its trip). `preset` describes the stored values (`everyday`, `chores` or `custom`); the feed row of a reset says `group`. `followGroup` is true only for a grouped list that follows its group; `groupId` is the list's group. A null `p_follow_group` is 22023 `invalid_request`.

**§3.39 `clearlist_review_ticks(p_list, p_items, p_action)`**, **§3.40 `clearlist_item_history(p_list, p_before, p_limit)`**, **§3.41 `clearlist_restore_items(p_list, p_items)`** and **§3.42 `clearlist_empty_item_history(p_list)`**: shapes as in §3.2 10, with (GB-01):
- §3.39: a ticker's `withdraw` writes no feed row; `target_name` is the ticker's pending name. Reply ids are sorted.
- §3.40: the cursor is `"<removed_at as YYYY-MM-DDTHH:MM:SS.ffffffZ>|<id>"`; pass it back verbatim. Times in entries are whole-second `Z`.
- §3.42: the `history_emptied` row is written only when something was scrubbed.

**§5.7 Soft-delete (new apps).**
- Request: `PATCH list_items?id=eq.{id}&select=id,deleted_at` (`Prefer: return=representation`).
- A row with `deleted_at` null means **refused**. Restore the item locally, drop the tombstone, and show the refusal text.
- Older apps keep `select=id` (D22).

**§5.3 Tick PATCH (new apps).**
- Request: `select=id,is_checked,tick_pending_by,crossed_out_at`.
- Pending: `tick_pending_by` = me and `is_checked` false.
- Refused: `is_checked` differs from what was sent and no pending is mine. Revert locally and show the refusal text.

**§5.23 Group pull** (new).
- Request: `GET grocery_lists?group_id=eq.<G>&or=(deleted_at.is.null,id.in.(<known ids>))&select=*&order=id.asc&limit=100`. These are the rules of §5.17, with `group_id` for `root_list_id`.
- Realtime group channel `realtime:coop:<G>`, with bindings:
  - `grocery_lists` filtered by `id=eq.G`;
  - `grocery_lists` filtered by `group_id=eq.G`;
  - `list_shares` filtered by `list_id=eq.G`;
  - `list_activity` filtered by `list_id=eq.G`.
- **A list joining or leaving G touches G's row** (GB-02, §3.1 4a). On every path (§3.36, §3.37, the owner's direct write, a list created in G, a hard delete, a handover that takes a list out), the same transaction sends an UPDATE of G. Only `updated_at` and `last_modified_by` change; `last_modified_by` is the mover, or null on a server path.
  - A list that left can't be heard any other way. Its new row fails `group_id=eq.G` and the read policy of anyone who reached it only through G, and `grocery_lists` keeps no old row (replica identity default), so `oldRecord` never names the group.
  - Clients run the group pull on any event for G's own row, their own echo included (the mover's other devices).
  - Older apps see a plain list saved with nothing visible changed.

**§7.6.** The actions list is as in §2.5 above.

**§8 Personal backup.**
- `group_id` travels in the structure group.
- `listBatches` puts a row whose `group_id` is in the batch after that group.
- A group root is sent whenever any of its lists is.
- **Prune:** a list is personal only if neither its root nor its group has a membership.

**§12 Export.** The `items` section also covers rows the person removed, ticked or has pending, on lists they are still on. Lists include the rule columns. A new last section `tick_reviews` holds the reviews of their pending ticks and those they made (server-only table `clearlist_tick_reviews`, kept a day for the `reviewed` alert).

---

## 5. Client work (iOS and Android, ported feature for feature)

### 5.1 Models and storage

**iOS (SwiftData; optional attributes, so CloudKit takes them as M5's did).**
- `ClearList` gains `groupID: UUID?`, the five `rule…: Bool?`, `rulesFollowGroup: Bool?` and `rulesRev: Int?`. Nil means unknown, and reads as the defaults.
- `ListItem` gains `addedByUserID: String?` (from `user_id`), `checkedByUserID: String?` and `tickPendingBy`, `tickPendingAt` and `tickPendingName`.
- `RemoteList` and `RemoteListItem` (`ServicesSupabaseManager.swift`) decode the new keys.
- `TripLayout` gains `group = "group"`, and `ClearList.isGroup` is `layout == "group" && parentListID == nil`.

**Android (Room).**
- `MIGRATION_n_n+1` adds the same columns to `lists` and `items`.
- `RemoteList` and `RemoteListItem` decode them (unknown keys are already ignored).
- `ClearList.isGroup` matches iOS.

**Both.**
- After upgrade, reset the item cursors of shared lists once (a full pull), so `addedByUserID` is filled. Until then an unknown author is treated as "not mine": the delete action is offered, and the server decides.

### 5.2 Sync

- **Group import.**
  - When `importRemoteSharedLists` meets a membership whose root is a `group`, it creates the group copy, runs the group pull (§5.23), and imports each list as a shared copy.
  - The role is the higher of the group role and any list-level role.
  - A list-level membership whose `group_id` can't be read (the group GET is empty) is a normal list.
- **The group channel** (§5.23) is open while Home shows the group or its page is open. The item channels per open list are unchanged.
  - **An event for the group's own row** (`id=eq.G`) runs the group pull, even when `last_modified_by` is this account (another of its devices moved a list). Apply the row's metadata as today, then pull. The server touches that row whenever a list joins or leaves the group (GB-02, §3.1 4a). When a list leaves, that touch is the only event that reaches a member who had the list only through the group.
  - **A list's row** (`group_id=eq.G`) is a list that joined, changed, was archived or was deleted. Its `oldRecord` carries only `id`, so never read the group from it.
- **Revocation.**
  - Losing the group membership revokes every list held only through the group (read-only, archived, as today).
  - Lists with their own membership stay, with that role.
  - Losing a list-level membership while still in the group only lowers the role.
- **Moves.**
  - Shared groups: online only, through §3.36 and §3.37, then a group pull.
  - Personal groups: a local change, which goes in the next backup.
  - Moving a personal list into a shared group first uploads it as sole-writer rows (as `shareTree`). A list that leaves a shared group and has no members of its own becomes personal and keeps its ids, since the server row stays the owner's.
- **Sharing a group:** D38. Sharing one list in a group follows today's list share.
- **Rules state.** Read from the list row on every metadata pull. Writes go through §3.38 only.
- **Removals.**
  - §5.7's new `select` (above), plus a local pre-check: `canRemove(item)` per D20, using `addedByUserID`, the rules and the admin flag from the members state.
  - A pulled tombstone with `removed_kind = 'not_added'`, `user_id` = me and a recent `removed_at` shows "Not added: only admins add items to this list." once.
- **Ticks.**
  - Under approval, the local tick shows as pending at once and sends the normal check group. The reply's stored state wins (§5.3 above).
  - After a pending tick, call list-notify `pending`. After a review, nothing.
- **The bulk clear** posts one `cleared` feed row with `item_count`, then the per-item tombstones as today.
- **"Move to…"** becomes "Copy to…" when `canRemove` is false (D27).
- **Old-app paths stay.** Keep the existing reply handling for every other status (iOS `SLSE:2522-2556`; Android `Engine:2651-2690`). The new refusal branch only adds the restore.

### 5.3 Screens (scope 33; every one in all five styles, §5.5)

1. **Home group card.** Gone since 24 December: folders show only in the Folders tab (§10, D47).
2. **New group.** In the "+" menu, "New Group": name, emoji, accent. Then "Add lists", a multi-select of eligible top-level lists (not trips, groups or grouped lists, and in a shared group not lists with bills).
3. **Group page.**
   - The lists, with "New list in this group".
   - People (when shared), List Rules, Share.
   - "Other items" (D4), only when there are some.
   - The group feed (rules changes, joins).
4. **Move.**
   - On a list's menu: "Move to Group…" (a picker of groups where the person is the owner or an admin) and "Remove from Group".
   - Confirmations:
     - "Everyone in {group} will be able to see and edit this list." (OWNER REVIEW)
     - When an admin moves their own list in: "{owner} will own this list. You'll still be able to edit it." (OWNER REVIEW)
     - When removing: "People who are only in {group} will lose access." (OWNER REVIEW)
5. **The share sheet.**
   - From a group: "Share group" (an invite on the root).
   - From a list in a group, for the owner: two rows, "Share {group}" and "Share this list only".
   - A list-only member's sheet never names the group.
6. **Group People sheet.** The existing People sheet on the group root, with admin rows and the admin controls of trips (§3.28). On a grouped list: its own members, then "Through {group}" with the group members, read-only and with no heading for list-only viewers.
7. **List Rules** (list or group settings ▸ "List Rules").
   - Preset chips at the top: Everyday, Chores, and Custom (shown only when matching neither).
   - The five toggles (copy in §5.6), editable by the owner only. Others see them read-only, with "Set by {owner}".
   - In a grouped list:
     - while following, the header says "Following group rules", with "Customise for this list";
     - once customised, the header offers "Reset to group".
   - The share flow's first step for a new list or group offers the two presets.
8. **Pending ticks.**
   - **Row:** a dashed tick ring with a clock, and "Waiting for approval · {name}".
   - **Admins** get swipe actions Approve and Reject, plus a banner "{n} ticks to approve", whose "Review" opens a sheet with Approve all.
   - **The ticker** can "Withdraw" from the row's menu.
9. **The history** (list menu ▸ "Done and removed").
   - Shown to admins, and to members with entries.
   - Each row: name; "Added by A · Ticked by B, 2 Dec · Cleared by B, 3 Dec"; and "Restore".
   - Admins also get "Empty history" behind a confirmation.
   - Footer: "Removed items show here for 30 days." (OWNER REVIEW, no promise of erasure).
10. **Undo toast.** The existing one. For a bulk clear: "Cleared {n} ticked items · Undo".
11. **Refusal and disabled states.**
    - Hide Delete, Clear and Add where the rules forbid them.
    - Where a control has to stay visible, show a one-line footnote, for example "Only admins can delete items others added." (OWNER REVIEW)
12. **Widgets, Watch, intents and Spotlight** (D40): pickers leave out group roots and show "in {group}".

### 5.4 Per-platform file targets (to re-find by symbol)

**iOS:**
- `ViewsHomeView` (the card), new `ViewsGroupPage`, `ViewsNewGroupSheet`, `ViewsMoveToGroupSheet`;
- `ViewsShareListSheet`, new `ViewsListRulesView`, `ViewsItemHistoryView`, `ViewsPendingTicksSheet`;
- `ViewsComponentsItemRow` (the pending state);
- `ServicesSharedListSyncEngine` (import, group pull, revocation, the removal and tick replies), `ServicesSupabaseManager` (RPCs, decoding), `ServicesSupabaseService` (backup);
- `ServicesMembership`, `ModelsList`/`ModelsListItem`/`ModelsTrip`;
- `AppIntents*` and `ClearlistWidget/SelectListIntent` (pickers);
- `ServicesInboxApplier` (pickers, add rule).

**Android:** the same modules.
- `feature/home`, a new `feature/groups`, `feature/listdetail` (pending, history, rules);
- `core/data/SharedListSyncEngine`, `TripTreeSync` (no change beyond `isStop` staying parent-based), `PersonalBackup`;
- `core/network/SupabaseRest` and `SupabaseRpc`;
- `core/sync/SupabaseRows` (structure group, `listBatches`);
- Room entities and migrations; Glance widgets; inbox pickers.

### 5.5 Styles (scope 34)

Add rows 16–25 to `docs/STYLE_COVERAGE.md`. Each needs all five styles: iOS through `styledList`, `styledRow`, `styledCard` and `styledCanvas` plus a gallery entry; Android through the `ClearlistTheme` tokens and `styledCard`, plus a Roborazzi golden per style.

| # | Screen |
|---|---|
| 16 | (Home group card: gone, D47) |
| 17 | Group page |
| 18 | New Group sheet and Add Lists picker |
| 19 | Move to Group picker and its confirmations |
| 20 | Share sheet with "Share group" and "Share this list only" |
| 21 | Group People sheet (including "Through {group}") |
| 22 | List Rules (presets, toggles, following or customised) |
| 23 | Pending tick row, admin banner and review sheet |
| 24 | Done and removed history |
| 25 | Bulk-clear undo toast |

iOS gallery keys: `grouppage`, `newgroup`, `movetogroup`, `sharegroup`, `grouppeople`, `listrules`, `pendingticks`, `history` and `cleartoast`, added to `newerScreensShow(in:)`.

### 5.6 Copy (scope 35)

All of this is new and marked **OWNER REVIEW** in the code and the strings files. No line promises an outcome the server can't guarantee (the TXT-02 rule, `docs/gdpr/IMAGE_REDACTION.md:298`).

| Where | Copy |
|---|---|
| Toggles | "Members can add items" / "Members can tick items off" / "Ticks need an admin's approval" / "Members can clear ticked items" / "Members can delete items they added" |
| Presets | "Everyday: everyone can add, tick and tidy up." / "Chores: ticks wait for an admin to approve them, and only admins remove items." |
| Pending | "Waiting for approval" |
| History | "Done and removed" / "Restore" / "Empty history" / "Removed items show here for 30 days." |
| Refusals | "Only admins can delete items others added." / "Only admins can add items to this list." / "Only admins can clear items on this list." |
| Feed | "{name} removed {item}" / "{name} cleared {n} ticked items" / "{name} restored {item}" / "{name} changed the list rules" / "{name} approved {n} ticks" / "{name} emptied the history" |

### 5.7 Client tests (ports mirror iOS; `android/docs/TEST_PORT_MAP.md` gains a row per test)

- **Group import:** role max; a list-level share with an unreadable group shows as a normal list; revocation by path.
- **`canRemove` and `canTick`:** truth tables over role, admin, author, ticked/pending/crossed and the five toggles (the D32 table).
- **The removal reply:** a live row means refused; restore, no queue.
- **The tick reply:** pending and refused.
- **"Not added"** tombstone notice.
- **Structure group:** five columns; `listBatches` puts groups first; the backup sends the group root with its lists.
- **Presets:** computation and the Custom state.
- **Move to Copy** when `canRemove` is false.
- **Feed rendering** of the new actions; unknown actions are still dropped.
- **The current-code regressions** of §6.3, kept as tests of the old path.

---

## 6. Test plan (server: `supabase/tests/*.test.mjs`, run with the backend command in `CLAUDE.md`)

### 6.1 RLS matrix (`groups-rls.test.mjs`)

**Actors:**
- O, the group owner;
- GA, a group admin;
- GE, a group editor;
- GV, a group viewer;
- LE, a list-only editor on list A;
- LV, a list-only viewer on A;
- B2, a group viewer who is also a list editor on A;
- X, an outsider.

**Objects:**
- the group root G;
- list A (grouped, with list-level shares) and sibling B;
- items, feed and RSVPs of A and B;
- `list_shares` and `share_invites` of G and A;
- a bill on A.

**Assertions:**
- **SELECT and UPDATE** on each object for each actor.
- **B2 holds editor on A and viewer on B.**
- **LE and LV can't read G, B or G's memberships.** `clearlist_list_members(A)` returns `groupMembers` with no `groupId` for them.
- **Unchanged answers.** The same test re-runs the existing `trips-rls` "existing lists" cases (D6 doesn't change any non-group answer).

### 6.2 Delete rule and List Rules matrices (`item-rules.test.mjs`, `list-rules.test.mjs`)

**Actors:**
- the owner;
- a group admin;
- a trip admin (on a trip);
- an editor who added the item;
- an editor who didn't;
- a viewer;
- a leaver (left; rejoined);
- an author whose account was deleted.

**Item states:** unticked, ticked, pending and crossed out.

**Rules:** Everyday, Chores, each toggle off alone, and approval with each of clear and delete on or off.

**For each cell, assert:**
- the stored `deleted_at`, `is_checked`, cross-out pair and pending triple;
- the stamps `removed_*` and `checked_by_id`;
- the reply is 2xx with the row;
- the feed row is kept, skipped or retracted.

**Race-safety:** two connections run a tick and a removal on one item in both orders. Assert the outcome matches the serial order.

**RPCs:**
- `set_list_rules`: owner only; transfer moves the right; group propagation reaches following lists only; override and reset; move-in follows; move-out keeps; rev and feed rows; no-op writes nothing.
- `review_ticks`: confirm, reject and withdraw, with admin and ticker rights.
- `restore_items`: author vs admin, add off, a cleared item comes back unticked, 30-day and purged limits.
- `empty_item_history`.
- `item_history`: visibility and paging.

### 6.3 Old-app compatibility (`groups-old-app.test.mjs`)

Replay the exact current requests (§5.2, §5.3, §5.6, §5.7 and §5.9 of the contract, with `select=id`) and assert the server's side of D22, D34 and D35:
- each refused action answers 2xx (soft delete: a non-empty array; insert: 201);
- the stored state is unchanged (for an add: a `not_added` tombstone);
- the next delta pull (`updated_at=gt.<cursor>`) returns the row;
- nothing is left that the app would re-send.

Also assert:
- the old full-row upsert of a purged row is skipped;
- an old owner's backup row without `group_id` keeps it;
- an old owner's PATCH making a grouped list a trip gets 23514 `clearlist_tree:` with hint `in_group`;
- an old owner's soft delete of G detaches A and B.

**Client side, in both apps' current code paths (kept as regression tests):** a refused soft delete, a dropped tick and a `not_added` tombstone each end, after one pull, with the server's state locally and an empty queue.

### 6.4 Moving lists (`groups-move.test.mjs`)

- `add_list`: by the owner; by an admin with their own list (the handover, the editor row kept, invites revoked); by an editor (`not_admin`); by a non-owner of the list (`owner_only`).
- Each refusal hint from D13: trip, stop, group, children, other group, full at 50, deleted, `has_bills`.
- `remove_list`: by an admin; with bills; assignments and RSVPs released only for people who lost access.
- The owner's direct PATCH and the backup path, including parents first.
- Deleting a group detaches its lists; "and its lists" deletes them.
- Archive keeps the list rows.
- The group's channel (`groups-realtime.test.mjs`, GB-02): each move, on every path, reaches the group-only members as one UPDATE of the group's row, in the move's transaction. Nothing else is written, and a deleted group is its own single event.

### 6.5 Membership and account deletion with groups (`groups-membership.test.mjs`, `groups-account-deletion.test.mjs`)

**Membership:**
- The member RPCs on G and on A: authority per scope 10.
- Owner leave or transfer on A gets `in_group`.
- Leave G with succession to the oldest group admin, else the earliest member.
- Transfer G moves every list, the owner rows on A and the invites.

**Account deletion:**
- A shared group goes whole to its successor.
- A personal group with A shared alone: A leaves the group and goes to its successor; G and B go with the account.
- DB-01 clears names and ids on history rows (`removed_by`, `checked_by_id` and the pending triple).
- The export covers group roots, rules, memberships and history rows.
- Backup prune skips grouped lists of a shared group and prunes a personal group root with its lists detached.

### 6.6 History purge (`history-purge.test.mjs`)

- A 31-day-old entry is scrubbed: content and ids nulled, the tombstone kept, `purged_at` set.
- A 29-day-old entry isn't.
- A backdated `deleted_at` doesn't purge early (`removed_at` rules).
- Legacy tombstones without `removed_at` purge by `deleted_at`.
- Batching by `p_limit` works.
- A purged row can't be restored, and a client update to it is skipped.
- Every NOT VALID CHECK holds after the scrub.

### 6.7 Notifications

- `pending` goes to admins only, and respects mutes on the root or the group and the `items_collected` preference.
- An old app's `collected` under approval becomes `pending`.
- Group members are in the `collected` audience of every grouped list; list-only members only in their list's.

---

## 7. Open questions for the owner

None blocks the build: every decision above has a safe default. The lead should confirm or reject the proposals in §8.

---

## 8. Proposed additions (not in SCOPE; for the lead to confirm)

- **P1. Crossing out ("not needed") follows the tick toggles.** Under approval only admins cross out, and with "Members can tick items off" off, members cross out only their own items. Otherwise Chores could be bypassed by marking chores "not needed". This is designed in (D32, §3.2 5) and is easy to drop.
- **P2. Delegated admins on plain shared lists.** Today only trips have them, and groups will. List Rules would then have a second approver outside groups and trips. It is the same `trip_admins` table with the layout condition dropped. Not designed in.
- **P3. A member cap.** None exists today on lists or groups (scope 26 says "follow the existing caps"). For example: 50 members per root. Not designed in.
- **P4. "Not added" history entries.** An older app's refused add lands in the history, and an admin's Restore approves it. This is designed in (D34) as the clean way to undo an add. It is user-visible, so it is listed here.
- **P5. The web invite page wording for groups.** `preview_invite` now returns `layout` and `list_count`, so `web/` could say "Join the group … (4 lists)". Not designed in.
- **P6. A "reviewed" alert to the ticker** when an admin confirms or rejects. Scope 21 asks only for admin alerts. Not designed in.
- **P7. "Direct share" by person.** Today sharing is the invite link only, sent through the share sheet or copied. Adding a known ClearList user without a link doesn't exist and isn't designed here.

---


### Lead decisions on the proposals (18 Dec 2026)

| # | Decision | Note |
| --- | --- | --- |
| P1 | Accepted | Already designed in. It closes the "not needed" way round Chores. |
| P2 | Accepted | Build delegated admins on plain shared lists: the same `trip_admins` table with the layout condition dropped. The owner's item rules and List Rules speak of "admins" on every shared list. |
| P3 | Accepted, 50 members per root | It applies to new joins only. An existing membership is never removed; a join over the cap is refused with a clear message. |
| P4 | Accepted | Already designed in. |
| P5 | Accepted | The web invite page says "Join the group … (N lists)". The copy follows the no-promises rule and is marked OWNER REVIEW. |
| P6 | Accepted | The person who ticked gets a "reviewed" alert when an admin confirms or rejects, with a new list-notify kind. |
| P7 | Rejected | Not asked for. Sharing stays by invite link, as today. SCOPE lines 5–6 read "invite link". |

## Build notes (GB-01)

GB-01 built the backend on `local/groups-backend` (from `claude/list-groups`), 18–19 December 2026: `20261219100000_list_groups.sql` and `20261219100100_item_rules_history.sql` (both **NOT APPLIED**), `list-notify`, and the tests of §6. Where the design met the real code, these were decided; §4 above is kept accurate (changes there are marked GB-01).

**Lead decisions built.**
- **P2 (admins on plain lists).** `clearlist_delegated_admin` accepts a grant on any top-level root that isn't in a group. `clearlist_set_trip_admin` takes trips, groups and plain lists (a stop or a grouped list: `invalid_request`), and its caller check is `clearlist_member_admin`. `grocery_lists_release_trip_admins` now fires for every root: when it becomes a stop, changes layout, changes owner or joins a group. A transfer makes the previous owner a delegated admin on trips and groups only, as designed; on a plain list they stay an editor. Trip AI keeps its own `layout = 'itinerary'` check, so no new admin gets AI powers.
- **P3 (50 members per root).** `accept_invite` counts the root's memberships (the owner's row included) under its own advisory key (`members-cap:<root>`, taken only there, after the invite lock, so it can't deadlock with the membership locks) and refuses the 51st with a plain error string (§4 §3.1). Members already on a list are never touched.
- **P5.** `preview_invite` returns `layout` and `list_count` (null except for a group). The web page wording is the client agent's.
- **P6 (the "reviewed" alert).** A pending tick that is rejected leaves no trace of who ticked, so `clearlist_review_ticks` records each confirm and reject in a server-only table `clearlist_tick_reviews` (no client access; rows go after a day with the hourly purge, and with the item, the list or either account through their foreign keys). list-notify's kind `reviewed` reads it: one batch per ticker and outcome. The table is in the account export (`tick_reviews`) and the GDPR world.

**Decisions where the design was silent or met the code differently.**
1. **Client or server, inside a definer trigger.** A `SECURITY DEFINER` function always sees its owner as `current_user`, so `grocery_lists_group_guard` runs from two triggers with complementary `WHEN (current_user …)` clauses, passing `'client'` or `'server'` as its argument. The item and list rule triggers use `WHEN` as designed.
2. **The handover writes a whole group in one statement**, in no set order. The guard skips its checks for a grouped list whose `group_id` doesn't change while `clearlist.owner_transfer` names the group (the stamp trigger accepts the group id as the handover name too).
3. **Group key before list key** is a helper, `clearlist_group_key_lock`, called first by every membership RPC and by `clearlist_succeed`. `clearlist_leave_list` keeps the exact statement the membership race test pins.
4. **The scrub can't run as the emptier.** `list_items_added_by` and the stamp trigger pin `added_by`, `user_id` and `last_modified_by` whenever a JWT is present. `clearlist_scrub_items` names itself in the transaction-local `clearlist.item_scrub`, and both triggers let only definer code (never a client role) through with it, as `clearlist.owner_transfer` does.
5. **The pending tick is whole.** `list_items_tick_pending_whole` ties all three columns (by, at, name), as §4 says, not just by and at; a name alone can't be stored.
6. **Renames.** Re-sending a tick or a cross-out on an item that already has one only renames `checked_by` / `crossed_out_by`. Someone who may not tick the item can't rename either (kept as stored).
7. **The collected alert** leaves out items whose `checked_by_id` is someone else (a refused untick leaves the item ticked and last modified by the refused member).
8. **Withdraw** writes no feed row; `empty_item_history` writes `history_emptied` only when it scrubbed something.
9. **A group with stops.** A list with stops can't become a group (`has_children`), so no live stop ever sits under a group.
10. **Moving out with bills.** `clearlist_group_remove_list` refuses it, and so does the guard for an owner's direct write of `group_id = NULL`. Server paths (a group's delete, a handover that takes a grouped list out of its group) aren't refused: a deleted group's lists always leave it.
11. **Payment links** (`clearlist_payment_links`) include the group's members: bill access follows the effective role (D41). Bill and settlement alert mutes still read the root only (unchanged, D41); a group-level mute doesn't silence a grouped list's bill alert.
12. **Release on leaving.** `list_shares_release_assignments` clears only where the leaver has no role left (D14). For a list outside a group this also keeps the owner's own assignments when they Stop Sharing (they still own the list); before, those were cleared too.
13. **RSVPs on a stop.** `clearlist_set_rsvp` reads the effective role, so members of a trip may now RSVP on a stop id as well as on the trip (no app does).
14. **Restoring a deleted grouped list** whose group was deleted meanwhile leaves `group_id` set (deleted lists keep it, D17). No app restores deleted lists today; if one ever does, the list should be taken out of the group first.
15. **A list created offline in a group deleted meanwhile** (an INSERT naming a deleted group) is kept, outside the group, as the delete left the group's other lists; moving an existing list into a deleted group is still refused (`group_missing`). Without this, one stale row would fail a whole backup batch on every retry.
16. **The guard reads the group only on a move or an owner change**, so the everyday full-row writes of a grouped list (the backup, an older owner app) neither lock the group row nor count its lists.
17. **`clearlist_group_add_list` refuses a list already in another group before any handover** (`in_other_group`): handing a grouped list over alone takes it out of its group, which would have bypassed the check.

**Tests.** `groups-rls`, `item-rules` (the removal and tick matrices: 10 rule sets × 9 actors × 4 item states, and × 4 actions), `list-rules`, `groups-old-app`, `groups-move`, `groups-membership`, `groups-account-deletion`, `history-purge` and `list-notify-groups`. PGlite has one connection, so the race of §6.2 is staged in both serial orders, and the decision is pinned to `OLD` (no second read). As for the membership file, two sessions in staging should also run a tick and a removal on one item at once before the owner applies (ROLLOUT).

**Existing tests updated to the owner's new rules** (never weakened): `sync` (an editor no longer removes an unticked item someone else added), `plan-votes` and `trips-rls` (no client hard-deletes an item of a shared list, D26), `members-authority` and `trip-ai-admins` (P2), `trip-ai-accept` (eight new `list_items` columns), and the GDPR world (`gdpr/db-world.mjs`, `erasure-known.mjs`, the erasure and export tests seed and check the new columns and table). `full-schema` and `trips-rls` leave the two new files out where they rebuild an older schema on purpose.

## Build notes (GB-02)

GB-02, 19 December 2026, on `local/groups-backend-2` (from `claude/list-groups`). The Android agent found the gap; it applies to iOS too.

**The gap.** Nothing touched a group's row when a list joined or left it. When a list left, the group's channel carried nothing that a member who reached the list only through the group could receive:
- its new row has `group_id` null, so it fails `group_id=eq.G`;
- that member can no longer read the row, so it fails the read policy realtime checks;
- `grocery_lists` keeps the default replica identity, so the old row is the key alone, and both apps' `oldRecord["group_id"]` test never matches.

Those members saw the change only at their next pull. A list joining did arrive through `group_id=eq.G`.

**The fix: `grocery_lists_group_touch`** (§3.1 4a). Every way a list joins or leaves a live group touches the group's row in the same transaction (`updated_at`, and `last_modified_by` = the mover or null). Those ways are an UPDATE that changes `group_id`, an INSERT in a group, and a DELETE. There was no pattern to copy: `20261107150000` never touches a trip's root on a structural change. Its properties:
- **Race-safe.** The touch commits with the move. The guard now locks the group `FOR NO KEY UPDATE`, the touch's own mode, instead of `FOR SHARE`. Otherwise two moves into one group would each hold a share lock and deadlock at their touches. As a side effect, the 50-list cap now holds under concurrent moves.
- **Old apps.** To an older app the group is a plain list whose row was saved with nothing visible changed, as for a rules change.
- **No loop.** The touch writes no watched column, so it fires no trigger of its own.

**Edited in place, not a new file.** `20261219100000_list_groups.sql` (the guard's lock and the new section) was changed directly, because neither `20261219100000` nor `20261219100100` has been applied anywhere. `20261219100100` is unchanged (ROLLOUT says so).

**Left as it is.** A direct owner write that takes a list out of a group locks the list, then the group. RPCs that lock the whole group first (`clearlist_members_lock(G, true)`, `clearlist_set_list_rules`, a group's delete) lock in the other order. So a direct move-out racing one of them on the same group can end in a deadlock: Postgres aborts one side (40P01), and that side retries; nothing is lost or half-applied. Direct writes of `group_id` are for personal groups (§5.2), so the only actor is the owner's own devices.

**Clients (not changed here).**
- Android already pulls the group on a group's `Root` event (`SharedListSyncEngine`, `TreeRoute.Root`), but returns early on its own echo.
- iOS's `.root` route applies the row without a group pull. It needs `syncGroupIfGroup` there.
- Both should pull on their own echo too (§5.2).

**Tests.** `groups-realtime.test.mjs` (4 tests) records each `grocery_lists` change as the publication carries it (every column; the key alone as the old row). It then serves the group channel's bindings as Realtime does: the filter is matched on the new row, then the read policy is checked as the subscriber. It covers:
- §3.37 reaching Gene, Gwen and Bea (group-only) as one UPDATE of G stamped by the mover, in the move's transaction, while Leo and Xena hear nothing;
- each other path, including a server handover with a null stamp;
- the writes that must not touch (an unchanged re-send, a member's kept write, archive, soft delete);
- a group's delete as one event;
- the backup's batch (one touch per list, nothing more);
- the guard's lock mode and the three triggers.

Three mutants (no touch, no stamp, touching deleted groups) each fail it. The full backend suite runs 1926 tests (1922 before), all passing.

## 9. Scope line → design section

| Scope | Design |
|---|---|
| 1 Group holds lists; no trips | D1, D2 |
| 2 At most one group per list | D2, §3.1 2 (`in_other_group`) |
| 3 Home card; create, add, move, rename, archive, delete; effect on lists | D16, D17, §5.3 1–4 |
| 4 Personal groups sync | D38, §4 §8, §5.1, §5.2 |
| 5 Sharing the group covers all lists, present and future | D7, D6 |
| 6 Sharing one list in a group | D7, D8 |
| 7 Role = the higher of group and list | D6, §3.1 5 |
| 8 A list-only member doesn't see the group | D8, §6.1 |
| 9 Owners and admins move lists in and out; access and shares | D13, D14, §3.1 13 |
| 10 Membership rules at group level | D9, D10, D11, §3.1 7–11 |
| 11 Ticking open to editors; who ticked is recorded | D25, D32, §3.2 5 |
| 12 Every removal path counts as deleting | D20, D27, §5.2 |
| 13 Unticked: only the author or an admin | D20, §3.2 6 |
| 14 Any editor clears ticked items | D20, D32 |
| 15 History, restore, 30 days, empty | D18, D19, D23, D24, §3.2 10–11, §5.3 9 |
| 16 Feed logs removals; undo | D28, §5.3 10 |
| 17 A leaver's items | D20 |
| 18 List Rules section; owner only; admins always | D29, D30, §5.3 7 |
| 19 The five toggles and defaults | D32, §3.2 1 |
| 20 Presets and Custom | D32, §5.3 7 |
| 21 Approval, pending, admin alerts; only confirmed ticks cleared | D33, §3.2 10, 12, §3.3 |
| 22 Group rules default; per-list override; move in and out | D31, §3.2 3, 10 |
| 23 Rule changes in the feed | D28, §3.2 10 (`rules_changed`) |
| 24 Server enforcement, race-safe | D21, D35, §3.2 4–8 |
| 25 Older apps | D22, D34, D35, §2.7, §6.3 |
| 26 Caps | D5, §3.1 2, §3.2 10 |
| 27 Notifications | D37, §3.1 15, §3.2 12, §3.3 |
| 28 Smart Inbox | D39 |
| 29 Account deletion, succession, DB-01 | D11, D12, D44, §3.1 12, §3.2 14, §6.5 |
| 30 Export, Download My Data, backup prune | D42, D43, §3.2 13, §3.1 17 |
| 31 Widgets, Lock Screen, Watch, Siri, Shortcuts, search | D40, §5.3 12 |
| 32 Bills, settlements, trip AI unchanged | D41 |
| 33 The screens | §5.3 |
| 34 Five styles | §5.5 |
| 35 Copy rule and OWNER REVIEW | §5.6 |
| 36 Tests and port map | §6, §5.7 |
| 37 Contract and ROLLOUT updated; migrations unapplied | §3 (header), §3.4, §4 |
| 38 Download My Data in Settings ▸ Account | D42 (already in hand; the export feeds it unchanged) |
| 39 DB-02 decided | D20 (a leaver's items stay; admins delete). Recording it in `docs/gdpr/FINDINGS.md` is already in hand; the row there still reads "owner: keep…" |

## 10. Folders (the owner, 24 December 2026)

Groups are called **folders** in everything a person reads. Code names, test identifiers, the wire (`layout = 'group'`, `group_id`), the widget kind and the deep link host `group` stay as they are. Words about people ("friend group", a bill's group, "Ask Group to Vote") don't change. Nothing here changes the server.

**D45. A folder is private until it is shared.** One person can use it just to tidy their lists. Sharing it gives the people invited everything in it, as before (D7, D38).

**D46. Any top-level list can go in any folder: `folderID`.**
- The live server refuses `group_id` when the folder isn't on it, isn't the list's owner's, or the list is a trip (`not_a_group`, D2, D3). Moving a shared list into a private folder was refused, and the list silently jumped back out.
- A list has a second, personal field, `folderID`: the private folder *this person* keeps it in. It is like a pin: carried by iCloud between a person's own iPhones, never sent to the server or shown to anyone else, and not in the server backup. Rules, owner and members of the list don't change.
- **Which field.** `group_id` when the server can hold it: a personal list (not a trip) in a private folder, or a list this person owns (not a trip) in a shared folder, through `clearlist_group_add_list`. `folderID` for everything else: a shared list in a private folder, a trip in any folder, a list someone else owns in any folder.
- **Where a list shows:** the folder of `group_id` when that folder is on this device, else the folder of `folderID` when that is, else Lists.
- In a shared folder, lists held by `folderID` have their own section, "Only You See These Here".
- **Moves between folders** are one action: out of the old one (with D14's notice when it is shared), then into the new one.
- **Changes that move a list from one field to the other:** a personal list in a private folder that is shared on its own, or made a trip: `group_id` → `folderID`, before anything is sent. A private folder being shared: `folderID` → `group_id` for the lists this person owns that aren't trips; the rest stay in "Only You See These Here".
- Deleting a folder and keeping its lists clears both fields. A view-only member can file the list for themselves. A list can leave a folder when `folderID` holds it, the folder isn't shared, or the person owns the list or manages the folder. A list made a template leaves its folder.
- Never moved: a stop, a folder, a template, an archived list, "Kept for Later".

**D47. Where folders show.** Folders show only in the Folders tab, and a list in a folder only inside it. Lists has the lists in no folder. Searching Lists still finds a list in a folder, by its name or its items. A row on a folder's page has every action a row on Lists has, and the page keeps Lists' order. Folders are made in the Folders tab, from "Move to Folder…" or by accepting a suggestion. A link, widget or invite that opens a folder switches to the Folders tab.

**D48. The layout no longer waits for the V2 switch.** Home, Lists and Folders are the tabs for everyone, Insights opens from the top of Settings and Lists' search, and "Open ClearList on" is always in Settings. The switch keeps what V2 *adds*: Ask ClearList, projects, recipes and cooking, item details, trip suggestions and the new Smart Inbox filing.

**D49. Lists keeps itself tidy** (`ListTidy`, the same on both phones; `ListTidyVectors.json`). None of it changes saved data except an accepted suggestion.
- **Enough lists:** the filter row and "Not Used Lately" appear from 8 lists on Lists.
- **Filter row:** All, Shared, then the kinds the person has: Groceries, To-Do, Packing, Gifts, Trips, Projects, Other. Shared only when some are and some aren't; no row when there would be one kind and no Shared. A choice lasts until the app closes, and gives way to All when nothing is left in it.
- **Not Used Lately:** lists not changed or opened for 30 days fold into one row at the bottom, when there are at least 3. A tap opens it in place. Pinned lists, permanent lists, lists that repeat, and lists with a day still to come (their own, a trip's, or an open item's) never fold. A list comes back when it is opened or changed. Search ignores it.
- **Suggested folders:** one card at a time, never for a pinned list, and nothing moves until it is tapped:
  1. a list whose name holds every word of a private folder's name: move it there;
  2. from 8 lists, 3 or more that share a word in their names (3 letters or more, not a number, not a word for a kind of list): a folder of that name;
  3. from 8 lists, 4 or more of one kind (not To-Do or Other): a folder named after the kind.
- "Not Now" is remembered: per list and folder for 1, per word or kind for 2 and 3. It also ends the suggestions until the app is next opened. It is kept with Home's choices on this device and goes with the account.
- Accepting shows a toast with Undo, which takes the lists out again and deletes a folder the suggestion made.
