import { useEffect, useState } from "react";
import { Link, useNavigate, useSearchParams } from "react-router-dom";
import { useAuth } from "../auth";
import { acceptInvite, previewInvite } from "../lib/api";
import { appStoreUrl } from "../lib/config";
import { appDeepLink } from "../lib/links";
import { useOpenInApp } from "../openApp";
import type { InvitePreview } from "../lib/types";

export function JoinPage() {
  const [params] = useSearchParams();
  const token = (params.get("token") ?? "").trim();
  const auth = useAuth();
  const navigate = useNavigate();
  const [preview, setPreview] = useState<InvitePreview | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [showBrowser, setShowBrowser] = useState(false);

  useOpenInApp(token ? appDeepLink(token) : null);

  useEffect(() => {
    if (!token) return;
    sessionStorage.setItem("clearlist.pendingInvite", token);
    previewInvite(token).then(setPreview).catch((err: Error) => setError(err.message));
  }, [token, auth.user?.id]);

  async function join() {
    setBusy(true);
    setError(null);
    try {
      const result = await acceptInvite(token);
      if (result.success === false || result.error) {
        throw new Error(result.error || "Couldn't join this list.");
      }
      sessionStorage.removeItem("clearlist.pendingInvite");
      if (result.list_id) navigate(`/lists/${result.list_id}`);
      else navigate("/lists");
    } catch (err) {
      setError(err instanceof Error ? err.message : "Couldn't join.");
      setBusy(false);
    }
  }

  if (!token) {
    return (
      <div className="card panel">
        <h2>Invite link incomplete</h2>
        <p className="muted">This page needs the token from a ClearList share link.</p>
        <Link to="/">Go home</Link>
      </div>
    );
  }

  const title = preview?.list_name;
  const blocked = preview?.error;

  return (
    <div className="card panel" style={{ textAlign: "center" }}>
      <div style={{ fontSize: 56 }}>{preview?.list_emoji || "📝"}</div>
      <div className="pill">Shared list invite</div>
      <h2>{title || "You're invited"}</h2>
      {preview?.inviter_name && title && (
        <p className="muted">
          <strong>{preview.inviter_name}</strong> invited you
          {typeof preview.item_count === "number" ? ` · ${preview.item_count} item${preview.item_count === 1 ? "" : "s"}` : ""}.
          {preview.role === "viewer" ? " You can view the list." : " You can add and check off items."}
        </p>
      )}
      {!title && !blocked && <p className="muted">Loading the invite…</p>}
      {blocked && <p className="muted">{blocked}</p>}
      {error && <p className="error">{error}</p>}
      <div className="stack">
        <a className="btn" href={appDeepLink(token)}>Open in ClearList</a>
        <a className="btn secondary" href={appStoreUrl}>Get ClearList</a>
        {!showBrowser ? (
          <button className="ghost" type="button" onClick={() => setShowBrowser(true)}>
            Don’t have an iPhone? Join in the browser
          </button>
        ) : auth.user ? (
          <button className="btn secondary" type="button" disabled={busy || Boolean(blocked && !title)} onClick={() => { void join(); }}>
            {busy ? "Joining…" : "Join this list"}
          </button>
        ) : (
          <Link className="btn secondary" to={`/auth?next=${encodeURIComponent(`/join?token=${token}`)}`}>
            Sign in to join in the browser
          </Link>
        )}
      </div>
    </div>
  );
}
