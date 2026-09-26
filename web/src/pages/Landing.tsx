import { appStoreUrl } from "../lib/config";
import { appHomeLink } from "../lib/links";

export function ReleaseLink() {
  return appStoreUrl ? <a className="btn secondary" href={appStoreUrl}>Get ClearList</a> : <button className="btn secondary" disabled>Release link coming soon</button>;
}
export function Landing() {
  return <section className="hero">
    <div><p className="kicker">Make room for everyday life</p><h1>A little less<br />to remember.</h1>
      <p className="lede">Groceries, household lists and everyday plans. Keep them together, check them off, and get on with your day.</p>
      <div className="row"><a className="btn" href={appHomeLink()}>Open ClearList</a><ReleaseLink /></div>
      <p className="muted">Made for iPhone. Shared with the people who matter.</p></div>
    <div className="card phone" aria-label="Example grocery list"><header><strong>Weekly groceries</strong><span aria-hidden="true">🍋</span></header>
      {["Fresh tomatoes", "Sourdough bread", "Oat milk", "Something for dinner"].map((item, i) => <div className="item" key={item}><span className={`tick ${i === 0 ? "on" : ""}`} aria-hidden="true" /><span className={i === 0 ? "struck" : ""}>{item}</span></div>)}
      <p className="muted">A little more organised, together.</p></div>
  </section>;
}
