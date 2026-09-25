import { useEffect, type ReactNode } from "react";
import { Link, Navigate, Route, Routes, useLocation, useNavigate } from "react-router-dom";
import { useAuth } from "./auth";
import { acceptInvite } from "./lib/api";
import { AuthCallback, AuthPage } from "./pages/AuthPage";
import { JoinPage } from "./pages/JoinPage";
import { Landing } from "./pages/Landing";
import { PrivacyPage, SupportPage } from "./pages/Legal";
import { ListPage } from "./pages/ListPage";
import { ListsPage } from "./pages/ListsPage";

/** Redeems a token stashed by the static /join page after the person signs in. */
function PendingInvite() {
  const auth = useAuth();
  const navigate = useNavigate();
  const location = useLocation();

  useEffect(() => {
    if (!auth.ready || !auth.user) return;
    if (location.pathname === "/join") return;
    const token = sessionStorage.getItem("clearlist.pendingInvite");
    if (!token) return;
    let cancel = false;
    acceptInvite(token)
      .then((result) => {
        if (cancel) return;
        if (result.success === false || result.error) return;
        sessionStorage.removeItem("clearlist.pendingInvite");
        if (result.list_id) navigate(`/lists/${result.list_id}`, { replace: true });
      })
      .catch(() => {});
    return () => {
      cancel = true;
    };
  }, [auth.ready, auth.user, location.pathname, navigate]);

  return null;
}

function Gate({ children }: { children: ReactNode }) {
  const auth = useAuth();
  if (!auth.ready) return <p className="muted">Loading…</p>;
  if (!auth.user) return <Navigate to="/auth" replace />;
  return children;
}

export function App() {
  const auth = useAuth();
  return (
    <div className="wrap">
      <header className="top">
        <Link className="brand" to="/">
          <span className="mark">✓</span>
          ClearList
        </Link>
        <nav className="nav">
          {auth.user ? (
            <>
              <Link to="/lists">Lists</Link>
              <button className="btn secondary" type="button" onClick={() => { void auth.signOut(); }}>
                Sign out
              </button>
            </>
          ) : (
            <Link className="btn" to="/auth">Sign in</Link>
          )}
        </nav>
      </header>
      <PendingInvite />
      <Routes>
        <Route path="/" element={<Landing />} />
        <Route path="/get" element={<Landing />} />
        <Route path="/auth" element={<AuthPage />} />
        <Route path="/auth/callback" element={<AuthCallback />} />
        <Route path="/join" element={<JoinPage />} />
        <Route path="/lists" element={<Gate><ListsPage /></Gate>} />
        <Route path="/lists/:id" element={<Gate><ListPage /></Gate>} />
        <Route path="/privacy" element={<PrivacyPage />} />
        <Route path="/support" element={<SupportPage />} />
        <Route path="*" element={<Navigate to="/" replace />} />
      </Routes>
      <footer className="site">
        <span>ClearList · shared lists for the household</span>
        <span>
          <Link to="/privacy">Privacy</Link>
          {" · "}
          <Link to="/support">Support</Link>
        </span>
      </footer>
    </div>
  );
}
