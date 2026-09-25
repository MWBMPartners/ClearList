import { Link } from "react-router-dom";
import { appStoreUrl } from "../lib/config";
import { appHomeLink } from "../lib/links";
import { useOpenInApp } from "../openApp";

/** https://clearl1st.mwbm.io and /get — the link shared for the app itself. */
export function Landing() {
  useOpenInApp(appHomeLink());
  return (
    <div className="card panel" style={{ textAlign: "center" }}>
      <div className="mark" style={{ margin: "0 auto 16px" }}>✓</div>
      <h1 style={{ fontSize: 36 }}>Open ClearList</h1>
      <p className="lede" style={{ marginInline: "auto" }}>
        This link opens the ClearList app. If it isn’t installed, get it from the App Store.
      </p>
      <div className="stack">
        <a className="btn" href={appHomeLink()}>Open ClearList</a>
        <a className="btn secondary" href={appStoreUrl}>Get ClearList</a>
        <Link className="ghost" to="/auth">Use ClearList in the browser</Link>
      </div>
    </div>
  );
}
