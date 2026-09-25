import { useCallback, useEffect, useMemo, useState, type FormEvent } from "react";
import { Link, useNavigate, useParams } from "react-router-dom";
import { useAuth } from "../auth";
import {
  activitySentence,
  addItem,
  createInvite,
  fetchActivity,
  fetchInvites,
  fetchItems,
  fetchMembers,
  fetchVisibleLists,
  leaveList,
  money,
  removeMember,
  revokeInvite,
  setChecked,
  softDeleteItem,
  stopSharing,
  updateMemberRole,
} from "../lib/api";
import { appBounceJoinURL, webJoinURL } from "../lib/links";
import { categoryLabel } from "../lib/emoji";
import { supabase } from "../lib/supabase";
import type { ActivityRow, GroceryList, ListItem, ListMember, ShareInvite } from "../lib/types";

export function ListPage() {
  const { id = "" } = useParams();
  const auth = useAuth();
  const navigate = useNavigate();
  const [list, setList] = useState<GroceryList | null>(null);
  const [items, setItems] = useState<ListItem[]>([]);
  const [members, setMembers] = useState<ListMember[]>([]);
  const [activity, setActivity] = useState<ActivityRow[]>([]);
  const [invites, setInvites] = useState<ShareInvite[]>([]);
  const [draft, setDraft] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [copied, setCopied] = useState<string | null>(null);
  const [missing, setMissing] = useState(false);

  const me = members.find((m) => m.user_id === auth.user?.id);
  const role = me?.role ?? (list?.user_id === auth.user?.id ? "owner" : "viewer");
  const canEdit = role === "owner" || role === "editor";
  const isOwner = role === "owner";

  const reload = useCallback(async () => {
    const [lists, nextItems, nextMembers, nextActivity] = await Promise.all([
      fetchVisibleLists(),
      fetchItems(id),
      fetchMembers(id),
      fetchActivity(id),
    ]);
    const found = lists.find((l) => l.id === id) ?? null;
    setList(found);
    setMissing(!found);
    setItems(nextItems);
    setMembers(nextMembers);
    setActivity(nextActivity);
    const mine = nextMembers.find((m) => m.user_id === auth.user?.id);
    if (mine?.role === "owner" || found?.user_id === auth.user?.id) {
      setInvites(await fetchInvites(id));
    }
  }, [id, auth.user?.id]);

  useEffect(() => {
    reload().catch((err: Error) => setError(err.message));
  }, [reload]);

  useEffect(() => {
    const channel = supabase
      .channel(`web-coop:${id}`)
      .on("postgres_changes", { event: "*", schema: "public", table: "list_items", filter: `list_id=eq.${id}` }, () => { void reload(); })
      .on("postgres_changes", { event: "*", schema: "public", table: "list_shares", filter: `list_id=eq.${id}` }, () => { void reload(); })
      .on("postgres_changes", { event: "INSERT", schema: "public", table: "list_activity", filter: `list_id=eq.${id}` }, () => { void reload(); })
      .subscribe();
    return () => { void supabase.removeChannel(channel); };
  }, [id, reload]);

  const open = items.filter((i) => !i.is_checked);
  const done = items.filter((i) => i.is_checked);
  const spent = useMemo(
    () => items.filter((i) => i.is_checked).reduce((sum, i) => sum + (i.price ?? 0), 0),
    [items],
  );

  async function onAdd(e: FormEvent) {
    e.preventDefault();
    if (!draft.trim()) return;
    setError(null);
    try {
      await addItem(id, draft, auth.displayName);
      setDraft("");
      await reload();
    } catch (err) {
      setError(err instanceof Error ? err.message : "Couldn't add that.");
    }
  }

  async function copy(text: string, label: string) {
    await navigator.clipboard.writeText(text);
    setCopied(label);
    window.setTimeout(() => setCopied(null), 1600);
  }

  async function onInvite(roleName: "editor" | "viewer") {
    setError(null);
    try {
      const invite = await createInvite(id, roleName);
      setInvites((curr) => [invite, ...curr]);
      await copy(webJoinURL(invite.token, window.location.origin), "link");
    } catch (err) {
      setError(err instanceof Error ? err.message : "Couldn't create a link.");
    }
  }

  if (missing) {
    return (
      <div className="card panel">
        <h2>List unavailable</h2>
        <p className="muted">It may have been deleted, or you don't have access.</p>
        <Link to="/lists">Back to lists</Link>
      </div>
    );
  }

  return (
    <div className="list-layout">
      <div>
        <Link to="/lists" className="muted">← Lists</Link>
        <h2 style={{ marginBottom: 4 }}>{list?.emoji} {list?.name ?? "Loading…"}</h2>
        <p className="muted">
          {open.length} left · {done.length} done
          {list?.budget != null && list.budget > 0 ? ` · budget ${money(list.budget)}` : ""}
          {spent > 0 ? ` · checked ${money(spent)}` : ""}
          {" · "}you are {role}
        </p>
        {error && <p className="error">{error}</p>}
        {canEdit && (
          <form className="card add" onSubmit={onAdd}>
            <input
              aria-label="Add an item"
              placeholder="Add an item — try “2x oat milk”"
              value={draft}
              onChange={(e) => setDraft(e.target.value)}
            />
            <button className="btn" type="submit">Add</button>
          </form>
        )}
        <div className="section-label">To get</div>
        <ItemGroup
          items={open}
          canEdit={canEdit}
          onToggle={(item) => setChecked(item, true, auth.displayName).then(reload)}
          onDelete={(item) => softDeleteItem(item, auth.displayName).then(reload)}
        />
        {done.length > 0 && (
          <>
            <div className="section-label">Done</div>
            <ItemGroup
              items={done}
              canEdit={canEdit}
              onToggle={(item) => setChecked(item, false, auth.displayName).then(reload)}
              onDelete={(item) => softDeleteItem(item, auth.displayName).then(reload)}
            />
          </>
        )}
      </div>

      <aside className="side">
        {isOwner && (
          <section className="card">
            <h3 style={{ marginTop: 0 }}>Invite</h3>
            <p className="muted">Single-use, expires in 7 days. The link opens this website. On iPhone it can also open the app.</p>
            <div className="stack">
              <button className="btn" type="button" onClick={() => onInvite("editor")}>Copy editor link</button>
              <button className="btn secondary" type="button" onClick={() => onInvite("viewer")}>Copy view-only link</button>
            </div>
            {copied && <p className="ok">Copied.</p>}
            {invites.map((invite) => (
              <div key={invite.id} style={{ marginTop: 12 }}>
                <div className="pill">{invite.role}</div>
                <p className="invite">{webJoinURL(invite.token, window.location.origin)}</p>
                <button className="ghost" type="button" onClick={() => copy(appBounceJoinURL(invite.token), invite.id)}>
                  Copy Messages link
                </button>
                <button className="ghost" type="button" onClick={() => revokeInvite(invite.id).then(() => setInvites((c) => c.filter((i) => i.id !== invite.id)))}>
                  Revoke
                </button>
              </div>
            ))}
          </section>
        )}

        <section className="card">
          <h3 style={{ marginTop: 0 }}>People</h3>
          {members.map((member) => (
            <div className="member" key={member.id}>
              <div>
                <strong>{member.display_name || "Member"}</strong>
                <div className="muted" style={{ fontSize: 13 }}>{member.role}</div>
              </div>
              {isOwner && member.user_id !== auth.user?.id && member.role !== "owner" && (
                <div style={{ display: "flex", gap: 6 }}>
                  <select
                    aria-label={`Role for ${member.display_name || "member"}`}
                    value={member.role}
                    onChange={(e) => updateMemberRole(id, member.user_id, e.target.value).then(reload)}
                    style={{ width: "auto" }}
                  >
                    <option value="editor">editor</option>
                    <option value="viewer">viewer</option>
                  </select>
                  <button className="ghost" type="button" onClick={() => removeMember(id, member.user_id).then(reload)}>Remove</button>
                </div>
              )}
            </div>
          ))}
          {!isOwner && (
            <button className="btn danger" type="button" onClick={() => leaveList(id, auth.displayName).then(() => navigate("/lists"))}>
              Leave list
            </button>
          )}
          {isOwner && (
            <button
              className="btn danger"
              type="button"
              onClick={() => {
                if (confirm("Stop sharing? Members lose access. Your list stays.")) {
                  stopSharing(id).then(() => navigate("/lists"));
                }
              }}
            >
              Stop sharing
            </button>
          )}
        </section>

        <section className="card">
          <h3 style={{ marginTop: 0 }}>Activity</h3>
          {activity.length === 0 && <p className="muted">Nothing yet.</p>}
          {activity.map((row) => (
            <p key={row.id} className="muted" style={{ margin: "8px 0" }}>{activitySentence(row)}</p>
          ))}
        </section>
      </aside>
    </div>
  );
}

function ItemGroup({
  items,
  canEdit,
  onToggle,
  onDelete,
}: {
  items: ListItem[];
  canEdit: boolean;
  onToggle: (item: ListItem) => Promise<void>;
  onDelete: (item: ListItem) => Promise<void>;
}) {
  if (items.length === 0) return <p className="muted">Nothing here.</p>;
  return (
    <div className="card">
      {items.map((item) => (
        <div className="row-item" key={item.id}>
          <button
            className={item.is_checked ? "box on" : "box"}
            type="button"
            aria-label={item.is_checked ? `Uncheck ${item.name}` : `Check ${item.name}`}
            disabled={!canEdit}
            onClick={() => { void onToggle(item); }}
          >
            {item.is_checked ? "✓" : ""}
          </button>
          <span>{item.emoji}</span>
          <div style={{ flex: 1 }}>
            <div className={item.is_checked ? "struck" : ""}>
              {item.name}{item.quantity !== 1 ? ` × ${item.quantity}` : ""}
            </div>
            <div className="muted" style={{ fontSize: 12 }}>
              {categoryLabel(item.category)}
              {item.checked_by ? ` · ${item.checked_by}` : ""}
            </div>
          </div>
          {canEdit && (
            <button className="ghost" type="button" onClick={() => { void onDelete(item); }} aria-label={`Remove ${item.name}`}>
              Remove
            </button>
          )}
        </div>
      ))}
    </div>
  );
}
