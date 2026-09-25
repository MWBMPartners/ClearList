import { useEffect, useState, type FormEvent } from "react";
import { Link, useNavigate } from "react-router-dom";
import { useAuth } from "../auth";
import { createList, fetchMyMemberships, fetchVisibleLists } from "../lib/api";
import { LIST_TYPES, listTypeMeta } from "../lib/emoji";
import type { GroceryList, ListMember } from "../lib/types";

export function ListsPage() {
  const auth = useAuth();
  const navigate = useNavigate();
  const [lists, setLists] = useState<GroceryList[]>([]);
  const [roles, setRoles] = useState<Record<string, string>>({});
  const [error, setError] = useState<string | null>(null);
  const [creating, setCreating] = useState(false);
  const [name, setName] = useState("");
  const [type, setType] = useState<string>("grocery");
  const [busy, setBusy] = useState(false);

  async function load() {
    const [rows, memberships] = await Promise.all([fetchVisibleLists(), fetchMyMemberships()]);
    setLists(rows.filter((l) => !l.is_archived));
    const map: Record<string, string> = {};
    for (const m of memberships as ListMember[]) map[m.list_id] = m.role;
    setRoles(map);
  }

  useEffect(() => {
    load().catch((err: Error) => setError(err.message));
  }, []);

  async function onCreate(e: FormEvent) {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      const meta = listTypeMeta(type);
      const id = await createList({
        name: name.trim(),
        emoji: meta.emoji,
        listType: type,
        accent: meta.color,
        displayName: auth.displayName,
      });
      navigate(`/lists/${id}`);
    } catch (err) {
      setError(err instanceof Error ? err.message : "Couldn't create the list.");
      setBusy(false);
    }
  }

  return (
    <>
      <div className="top" style={{ paddingTop: 0 }}>
        <h2 style={{ margin: 0 }}>Your lists</h2>
        <button className="btn" type="button" onClick={() => setCreating((v) => !v)}>New list</button>
      </div>
      {error && <p className="error">{error}</p>}
      {creating && (
        <form className="card panel" onSubmit={onCreate} style={{ marginLeft: 0 }}>
          <label htmlFor="list-name">Name</label>
          <input id="list-name" value={name} onChange={(e) => setName(e.target.value)} required placeholder="Weekly shop" />
          <label htmlFor="list-type">Type</label>
          <select id="list-type" value={type} onChange={(e) => setType(e.target.value)}>
            {LIST_TYPES.map((t) => <option key={t.id} value={t.id}>{t.emoji} {t.label}</option>)}
          </select>
          <div className="stack">
            <button className="btn" disabled={busy} type="submit">{busy ? "Creating…" : "Create and share"}</button>
          </div>
        </form>
      )}
      {lists.length === 0 && !error && (
        <p className="muted">No lists yet. Create one here, or join from an invite link.</p>
      )}
      <div className="lists">
        {lists.map((list) => (
          <Link key={list.id} className="card list-card" to={`/lists/${list.id}`}>
            <span style={{ fontSize: 28 }}>{list.emoji}</span>
            <strong>{list.name}</strong>
            <span className="muted">{roles[list.id] ?? (list.user_id === auth.user?.id ? "owner" : "shared")} · {listTypeMeta(list.list_type).label}</span>
          </Link>
        ))}
      </div>
    </>
  );
}
