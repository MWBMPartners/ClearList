import { useEffect, useState } from "react";
import { Link } from "react-router-dom";
import {
  type AppIdentity, appIdentity, type AuthorizationRequest, authorizationID, canAllow, consentHeading, isMissingFunction,
  needsConfirmation, type Permission, PERMISSIONS, permissionsRequest, safeRedirect,
} from "../lib/consent";

// Supabase Auth sends people here (Site URL + /oauth/consent) when an AI app
// asks to connect to Clearlist. They sign in with the Apple ID they use in
// the app, see what the app is asking for, and approve or deny. supabase-js
// loads only on this page.
//
// Any website can register an app calling itself "Claude", so the app's own
// name is never shown as if it were checked: the database works out who is
// really asking from where the app sends people back (ai_consent_details).

type Details = {
  request: AuthorizationRequest;
  identity: AppIdentity;
  uri: string;
  email: string;
  /** The database predates ai_consent_details: save permissions the old way. */
  legacy: boolean;
};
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
  // "I started connecting from … myself", for an app ClearList doesn't recognise.
  const [confirmed, setConfirmed] = useState(false);
  const [busy, setBusy] = useState(false);

  const leave = (url: unknown) => {
    const target = safeRedirect(url);
    if (!target) { setState({ step: "error", message: "ClearList couldn't send you back to the app. Start connecting again from your AI app." }); return; }
    setState({ step: "leaving" });
    window.location.assign(target);
  };

  useEffect(() => {
    if (!id) { setState({ step: "error", message: "This link is incomplete. Start connecting again from your AI app." }); return; }
    // Local development only (removed from production builds):
    // /oauth/consent?authorization_id=preview1&preview=consent-verified (or consent-local, consent-unknown)
    if (import.meta.env.DEV) {
      const preview = new URLSearchParams(window.location.search).get("preview");
      const previews: Record<string, AppIdentity> = {
        "consent": { kind: "verified", name: "Claude", host: "claude.ai" },
        "consent-verified": { kind: "verified", name: "Claude", host: "claude.ai" },
        "consent-local": { kind: "local", claimedName: "Claude Code", host: "localhost:6274" },
        "consent-unknown": { kind: "unknown", claimedName: "Claude", host: "claude-connect.example" },
      };
      if (preview && previews[preview]) {
        setState({ step: "consent", details: { request: { clientID: "preview", name: "Claude", redirectURI: null },
          identity: previews[preview], uri: "https://claude.ai", email: "you@privaterelay.appleid.com", legacy: false } });
        return;
      }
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
        const request: AuthorizationRequest = { clientID: data.client.id, name: data.client.name, redirectURI: data.redirect_uri };
        // Any failure here means "unknown": never trust the app's own name instead.
        const checked = await supabase.rpc("ai_consent_details", { p_authorization_id: id });
        if (!cancelled) setState({ step: "consent", details: {
          request, identity: appIdentity(checked.error ? null : checked.data, request), uri: data.client.uri ?? "",
          email: data.user.email ?? "", legacy: !!checked.error && isMissingFunction(checked.error, checked.status) } });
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
    if (!id || (approve && !canAllow(details.identity, confirmed))) return;
    setBusy(true);
    try {
      const supabase = await client();
      if (approve) {
        const { error } = await supabase.rpc("ai_set_client_permissions",
          permissionsRequest(details.request, details.identity, ticked, confirmed, details.legacy));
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
    {state.step === "consent" && <Consent details={state.details} ticked={ticked} setTicked={setTicked} confirmed={confirmed}
      setConfirmed={setConfirmed} busy={busy} decide={decide} signOut={signOut} />}
  </section>;
}

function Consent({ details, ticked, setTicked, confirmed, setConfirmed, busy, decide, signOut }: {
  details: Details;
  ticked: Set<Permission>;
  setTicked: (update: (prev: Set<Permission>) => Set<Permission>) => void;
  confirmed: boolean;
  setConfirmed: (value: boolean) => void;
  busy: boolean;
  decide: (approve: boolean, details: Details) => Promise<void>;
  signOut: () => Promise<void>;
}) {
  const { identity } = details;
  const host = identity.host ?? "an address ClearList can't show";
  const writes = canAllow(identity, confirmed);
  return <>
    <h1>{consentHeading(identity)}</h1>
    {identity.kind === "verified" && <p><span className="verified">✓ Verified</span> ClearList checked that this is {identity.name}.
      {identity.host && <> You'll go back to <strong>{identity.host}</strong>.</>}</p>}
    {identity.kind === "local" && <p>It calls itself “{identity.claimedName}” and is running on your own computer, for example Claude
      Code or Claude Desktop. After you choose, you'll go back to <strong>{host}</strong> on this computer. If you didn't just start
      connecting an app here, choose Deny.</p>}
    {identity.kind === "unknown" && <>
      <div className="warning" role="note">
        <p><strong>It calls itself “{identity.claimedName}”, but ClearList can't check that.</strong></p>
        <p>If you choose Allow, access to your AI lists goes to <strong>{host}</strong>. Only continue if you started connecting from
          that app yourself. If a website, email or message sent you here, choose Deny.</p>
      </div>
      <label className="permission confirm">
        <input type="checkbox" checked={confirmed} disabled={busy} onChange={e => setConfirmed(e.target.checked)} />
        <span><strong>I started connecting from {host} myself</strong></span>
      </label>
    </>}
    {identity.kind !== "verified" && details.uri && <p className="muted">The app says its website is {details.uri} (not verified by ClearList).</p>}
    <p className="lede"><strong>Only lists you've turned AI on for will be visible.</strong> Each list's own setting (Read only,
      Can tick off, or Can tick off &amp; add notes) still applies, and nothing can be deleted.</p>
    <fieldset className="permissions">
      <legend>Allow {identity.kind === "verified" ? identity.name : "this app"} to:</legend>
      {PERMISSIONS.map(p => {
        const locked = !p.required && !writes;
        return <label key={p.id} className="permission">
          <input type="checkbox" checked={p.required || (!locked && ticked.has(p.id))} disabled={p.required || locked || busy}
            onChange={e => setTicked(prev => { const next = new Set(prev); if (e.target.checked) next.add(p.id); else next.delete(p.id); return next; })} />
          <span><strong>{p.title}</strong>{p.required ? " (needed to connect)" : ""}{locked ? " (tick the box above first)" : ""}<br />
            <span className="muted">{p.detail}</span></span>
        </label>;
      })}
    </fieldset>
    <p className="muted">Only connect AI apps you trust. What your AI app does with what it reads is covered by its own privacy policy. You can disconnect it any
      time in ClearList: Settings → Connected AI apps. <Link to="/privacy">ClearList's privacy policy</Link></p>
    <div className="row">
      <button className="btn" type="button" disabled={busy || !canAllow(identity, confirmed)} onClick={() => void decide(true, details)}>Allow</button>
      <button className="btn secondary" type="button" disabled={busy} onClick={() => void decide(false, details)}>Deny</button>
    </div>
    {needsConfirmation(identity) && !confirmed && <p className="muted">Allow is available once you've ticked the box above.</p>}
    {details.email && <p className="muted">Signed in as {details.email}. <button className="linkish" type="button"
      onClick={() => void signOut()}>Not you?</button></p>}
  </>;
}
