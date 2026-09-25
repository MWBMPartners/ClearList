import { useEffect, useState, type FormEvent } from "react";
import { Link, useNavigate, useSearchParams } from "react-router-dom";
import { useAuth } from "../auth";

export function AuthPage() {
  const auth = useAuth();
  const navigate = useNavigate();
  const [params] = useSearchParams();
  const next = params.get("next") || "/lists";
  const [mode, setMode] = useState<"in" | "up">(params.get("mode") === "up" ? "up" : "in");
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  const [name, setName] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    setNotice(null);
    setBusy(true);
    try {
      if (mode === "in") {
        await auth.signIn(email.trim(), password);
        navigate(next);
      } else {
        const result = await auth.signUp(email.trim(), password, name.trim() || "Someone");
        if (result === "session") navigate(next);
        else setNotice("Check your email to confirm the account, then sign in. If the link opens the ClearList app, come back here and sign in with the same password.");
      }
    } catch (err) {
      setError(err instanceof Error ? err.message : "Something went wrong.");
    } finally {
      setBusy(false);
    }
  }

  return (
    <form className="card auth-card" onSubmit={submit}>
      <h2 style={{ marginTop: 0 }}>{mode === "in" ? "Sign in" : "Create an account"}</h2>
      <p className="muted">
        Use the same email as the ClearList app. Shared lists follow the account, not the device.
      </p>
      {mode === "up" && (
        <>
          <label htmlFor="name">Your name</label>
          <input id="name" value={name} onChange={(e) => setName(e.target.value)} placeholder="Alex" autoComplete="name" required />
        </>
      )}
      <label htmlFor="email">Email</label>
      <input id="email" type="email" value={email} onChange={(e) => setEmail(e.target.value)} autoComplete="email" required />
      <label htmlFor="password">Password</label>
      <input id="password" type="password" value={password} onChange={(e) => setPassword(e.target.value)} autoComplete={mode === "in" ? "current-password" : "new-password"} minLength={6} required />
      {error && <p className="error">{error}</p>}
      {notice && <p className="ok">{notice}</p>}
      <div className="stack">
        <button className="btn" type="submit" disabled={busy}>{busy ? "Working…" : mode === "in" ? "Sign in" : "Create account"}</button>
        <button
          className="btn secondary"
          type="button"
          disabled={busy}
          onClick={() => { setError(null); auth.signInWithApple().catch((err: Error) => setError(err.message)); }}
        >
          Continue with Apple
        </button>
        <button className="ghost" type="button" onClick={() => { setMode(mode === "in" ? "up" : "in"); setError(null); }}>
          {mode === "in" ? "Need an account? Create one" : "Already have an account? Sign in"}
        </button>
      </div>
      <p className="muted" style={{ fontSize: 13 }}>
        Apple sign-in on the web needs <code>https://clearl1st.mwbm.io/auth/callback</code> in the Supabase redirect allow list. Email and password work as soon as the account is confirmed.
      </p>
      <Link to="/">Back home</Link>
    </form>
  );
}

export function AuthCallback() {
  const auth = useAuth();
  const navigate = useNavigate();

  useEffect(() => {
    if (!auth.ready || !auth.user) return;
    const pending = sessionStorage.getItem("clearlist.pendingInvite");
    navigate(pending ? `/join?token=${encodeURIComponent(pending)}` : "/lists", { replace: true });
  }, [auth.ready, auth.user, navigate]);

  return (
    <div className="card auth-card">
      <h2>Signing you in…</h2>
      <p className="muted">If this sits here, the confirmation link may have opened without a web session. Sign in with your email and password.</p>
      <Link className="btn" to="/auth">Go to sign in</Link>
    </div>
  );
}
