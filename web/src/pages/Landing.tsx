import { Link } from "react-router-dom";
import { useAuth } from "../auth";

export function Landing() {
  const { user } = useAuth();
  return (
    <>
      <section className="hero">
        <div>
          <div className="kicker">Shared lists · iPhone and web</div>
          <h1>Shop the same list, from anywhere.</h1>
          <p className="lede">
            ClearList keeps a household list in sync. Add milk on your phone, check it off
            in the browser, and see who did it — live, with a link anyone can open.
          </p>
          <div className="row">
            <Link className="btn" to={user ? "/lists" : "/auth"}>
              {user ? "Open your lists" : "Start a shared list"}
            </Link>
            <Link className="btn secondary" to="/auth">Sign in</Link>
          </div>
        </div>
        <div className="card phone" aria-hidden="true">
          <header>
            <strong>🛒 Weekly shop</strong>
            <span className="pill">Live</span>
          </header>
          <div className="item"><span className="tick" /><span>Oat milk</span></div>
          <div className="item"><span className="tick" /><span>Sourdough</span></div>
          <div className="item"><span className="tick on" /><span className="struck">Eggs</span></div>
          <p className="muted">Alex checked off eggs · just now</p>
        </div>
      </section>

      <section className="grid">
        <article className="card">
          <div>⚡</div>
          <h3>Live between devices</h3>
          <p>The same list the iPhone app shares. Adds, edits, and check-offs show up for everyone on it.</p>
        </article>
        <article className="card">
          <div>🔗</div>
          <h3>One link to join</h3>
          <p>Send a single-use invite. It opens this site in a browser and the ClearList app on iPhone.</p>
        </article>
        <article className="card">
          <div>👀</div>
          <h3>Owner, editor, viewer</h3>
          <p>Decide whether someone can shop the list or only look. Leave or stop sharing whenever you want.</p>
        </article>
      </section>

      <section className="steps">
        <div className="card"><div className="num">1</div><h3>Create a list</h3><p className="muted">On the web or in the app. Sign in with the same ClearList account.</p></div>
        <div className="card"><div className="num">2</div><h3>Share the link</h3><p className="muted">A 7-day, single-use invite. Messages, WhatsApp, and email all make it tappable.</p></div>
        <div className="card"><div className="num">3</div><h3>Shop together</h3><p className="muted">Check items off as you go. The activity feed shows who did what.</p></div>
      </section>
    </>
  );
}
