import { useEffect, useState } from "react";
import { Link } from "react-router-dom";
import { appName, authorizationID, grantedPermissions, type Permission, PERMISSIONS, redirectHost, safeRedirect } from "../lib/consent";

// Supabase Auth sends people here (Site URL + /oauth/consent) when an AI app
// asks to connect to Clearlist. They sign in with the Apple ID they use in
// the app, see what the app is asking for, and approve or deny. supabase-js
// loads only on this page.

type Details = { clientID: string; name: string; uri: string; redirectHost: string | null; email: string };
type State =
  | { step: "loading" }
  | { step: "signIn" }
  | { step: "consent"; details: Details }
  | { step: "leaving" }
  | { step: "error"; message: string };

async function client() {
  return (await import("../lib/supabase")).supabase;
}

export function ConsentPage() {
  const id = authorizationID(window.location.search);
  const [state, setState] = useState<State>({ step: "loading" });
  // Only reading starts ticked: changing anything is a deliberate choice.
  const [ticked, setTicked] = useState<Set<Permission>>(new Set(["lists:read"]));
  const [busy, setBusy] = useState(false);

  const leave = (url: unknown) => {
    const target = safeRedirect(url);
    if (!target) { setState({ step: "error", message: "ClearList couldn't send you back to the app. Start connecting again from your AI app." }); return; }
    setState({ step: "leaving" });
    window.location.assign(target);
  };

  useEffect(() => {
    if (!id) { setState({ step: "error", message: "This link is incomplete. Start connecting again from your AI app." }); return; }
    // Local development only (removed from production builds): /oauth/consent?authorization_id=x&preview=consent
    if (import.meta.env.DEV && new URLSearchParams(window.location.search).get("preview") === "consent") {
      setState({ step: "consent", details: { clientID: "preview", name: "Claude", uri: "https://claude.ai", redirectHost: "claude.ai", email: "you@privaterelay.appleid.com" } });
      return;
    }
    let cancelled = false;
    void (async () => {
      try {
        const supabase = await client();
        // Back from Sign in with Apple: finish signing in, then tidy the URL.
        const code = new URLSearchParams(window.location.search).get("code");
        if (code) {
          const { error } = await supabase.auth.exchangeCodeForSession(code);
          window.history.replaceState(null, "", `${window.location.pathname}?authorization_id=${encodeURIComponent(id)}`);
          if (error) throw error;
        }
        const { data: { session } } = await supabase.auth.getSession();
        if (!session) { if (!cancelled) setState({ step: "signIn" }); return; }
        const { data, error } = await supabase.auth.oauth.getAuthorizationDetails(id);
        if (error || !data) throw error ?? new Error("No details");
        if ("redirect_url" in data) { leave(data.redirect_url); return; }   // already approved before
        if (!cancelled) setState({ step: "consent", details: {
          clientID: data.client.id, name: appName(data.client.name), uri: data.client.uri ?? "",
          redirectHost: redirectHost(data.redirect_uri), email: data.user.email ?? "" } });
      } catch {
        if (!cancelled) setState({ step: "error", message: "This request has expired or couldn't be loaded. Start connecting again from your AI app." });
      }
    })();
    return () => { cancelled = true; };
  }, [id]);

  const signIn = async () => {
    setBusy(true);
    const supabase = await client();
    const { error } = await supabase.auth.signInWithOAuth({ provider: "apple", options: { redirectTo: window.location.href } });
    if (error) { setBusy(false); setState({ step: "error", message: "Sign in with Apple isn't available right now. Please try again." }); }
  };

  const decide = async (approve: boolean, details: Details) => {
    if (!id) return;
    setBusy(true);
    try {
      const supabase = await client();
      if (approve) {
        const { error } = await supabase.rpc("ai_set_client_permissions",
          { p_client_id: details.clientID, p_client_name: details.name, p_scopes: grantedPermissions(ticked) });
        if (error) throw error;
      }
      const { data, error } = approve
        ? await supabase.auth.oauth.approveAuthorization(id, { skipBrowserRedirect: true })
        : await supabase.auth.oauth.denyAuthorization(id, { skipBrowserRedirect: true });
      if (error || !data) throw error ?? new Error("No redirect");
      leave(data.redirect_url);
    } catch {
      setBusy(false);
      setState({ step: "error", message: "That didn't go through. Start connecting again from your AI app." });
    }
  };

  const signOut = async () => {
    const supabase = await client();
    await supabase.auth.signOut({ scope: "local" });
    setState({ step: "signIn" });
  };

  return <section className="card panel consent" aria-live="polite">
    <p className="kicker">Connect an AI app</p>
    {state.step === "loading" && <p className="lede">Loading…</p>}
    {state.step === "leaving" && <p className="lede">Taking you back to your AI app…</p>}
    {state.step === "error" && <><h1>Something went wrong</h1><p className="lede" role="alert">{state.message}</p>
      <p className="muted"><Link to="/support">Contact support</Link></p></>}
    {state.step === "signIn" && <>
      <h1>Sign in to continue</h1>
      <p className="lede">Use the Apple ID you sign in to ClearList with on your iPhone.</p>
      <button className="btn" type="button" disabled={busy} onClick={() => void signIn()}>Sign in with Apple</button>
    </>}
    {state.step === "consent" && <>
      <h1>{state.details.name} wants to connect to your ClearList</h1>
      {state.details.redirectHost && <p>After you choose, you'll go to <strong>{state.details.redirectHost}</strong>. If that isn't the AI app you
        meant to connect, choose Deny.</p>}
      {state.details.uri && <p className="muted">The app says its website is {state.details.uri} (not verified by ClearList).</p>}
      <p className="lede"><strong>Only lists you've turned AI on for will be visible.</strong> Each list's own setting (Read only,
        Can tick off, or Can tick off &amp; add notes) still applies, and nothing can be deleted.</p>
      <fieldset className="permissions">
        <legend>Allow {state.details.name} to:</legend>
        {PERMISSIONS.map(p => <label key={p.id} className="permission">
          <input type="checkbox" checked={p.required || ticked.has(p.id)} disabled={p.required || busy}
            onChange={e => setTicked(prev => { const next = new Set(prev); if (e.target.checked) next.add(p.id); else next.delete(p.id); return next; })} />
          <span><strong>{p.title}</strong>{p.required ? " (needed to connect)" : ""}<br /><span className="muted">{p.detail}</span></span>
        </label>)}
      </fieldset>
      <p className="muted">Only connect AI apps you trust. What your AI app does with what it reads is covered by its own privacy policy. You can disconnect it any
        time in ClearList: Settings → Connected AI apps. <Link to="/privacy">ClearList's privacy policy</Link></p>
      <div className="row">
        <button className="btn" type="button" disabled={busy} onClick={() => void decide(true, state.details)}>Allow</button>
        <button className="btn secondary" type="button" disabled={busy} onClick={() => void decide(false, state.details)}>Deny</button>
      </div>
      {state.details.email && <p className="muted">Signed in as {state.details.email}. <button className="linkish" type="button"
        onClick={() => void signOut()}>Not you?</button></p>}
    </>}
  </section>;
}
