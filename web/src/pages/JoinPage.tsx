import { useSearchParams } from "react-router-dom";
import { invitationLink } from "../../public/release.mjs";
import { ReleaseLink } from "./Landing";
export function JoinPage() {
  const [params] = useSearchParams();
  const link = invitationLink(params.get("token"));
  return <section className="card panel" style={{ textAlign: "center" }}>
    <p className="kicker">A list, shared with you</p><h1 style={{ fontSize: 38 }}>{link ? "You’re invited." : "This invitation is incomplete"}</h1>
    <p className="lede">{link ? "Open this invitation in ClearList to join a shared list. Joining happens securely in the app." : "Ask the list owner to send you a new ClearList invitation."}</p>
    <div className="stack">{link && <a className="btn" href={link}>Open in ClearList</a>}<ReleaseLink /></div>
  </section>;
}
