import { useState } from "react";
import { Link, Navigate, Route, Routes } from "react-router-dom";
import { useLegacySession } from "./auth";
import { ConsentPage } from "./pages/ConsentPage";
import { JoinPage } from "./pages/JoinPage";
import { Landing } from "./pages/Landing";
import { PrivacyPage, SupportPage } from "./pages/Legal";

export function App() {
  const session = useLegacySession();
  const [error, setError] = useState("");
  return <div className="wrap">
    <header className="top">
      <Link className="brand" to="/"><span className="mark" aria-hidden="true">✓</span>ClearList</Link>
      <nav className="nav" aria-label="Main navigation"><Link to="/support">Support</Link>
        {session.signedIn && <button className="btn secondary" type="button" onClick={() => {
          void session.signOut().catch(() => setError("Could not sign out. Please try again."));
        }}>Sign out of browser</button>}
      </nav>
    </header>
    {error && <p className="error" role="alert">{error}</p>}
    {session.signedIn && <p className="muted">Browser list editing is currently unavailable. Your account remains available in the app. For an older email account or account deletion, <Link to="/support">contact support</Link>.</p>}
    <main><Routes>
      <Route path="/" element={<Landing />} /><Route path="/get" element={<Landing />} />
      <Route path="/join" element={<JoinPage />} /><Route path="/privacy" element={<PrivacyPage />} />
      <Route path="/support" element={<SupportPage />} />
      <Route path="/oauth/consent" element={<ConsentPage />} />
      <Route path="/auth/*" element={<Navigate to="/support" replace />} />
      <Route path="/lists/*" element={<Navigate to="/support" replace />} />
      <Route path="*" element={<Navigate to="/" replace />} />
    </Routes></main>
    <footer className="site"><span>One less thing on your mind.</span><span><Link to="/privacy">Privacy</Link>{" · "}<Link to="/support">Support</Link></span></footer>
  </div>;
}
