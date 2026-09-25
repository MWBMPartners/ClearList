import { supportEmail } from "../lib/config";

export function PrivacyPage() {
  return (
    <article className="card panel" style={{ width: "min(680px, 100%)" }}>
      <h2>Privacy</h2>
      <p>
        ClearList stores the account you create (email and display name) and the lists you
        choose to share: list names, items, who checked them, and invite links. That data
        lives in our Supabase project so the iPhone app and this website can show the same list.
      </p>
      <p>
        Lists you never share stay on your devices via iCloud. Receipt photos, purchase
        history, and voice input are features of the iPhone app and are not uploaded by this
        website.
      </p>
      <p>
        We don't sell personal information. Invite links are single-use secrets: anyone who
        has a valid link can join that one list as the role the owner chose.
      </p>
      <p>
        To delete a shared list's collaboration, the owner can stop sharing. To close the
        account, email <a href={`mailto:${supportEmail}`}>{supportEmail}</a>.
      </p>
    </article>
  );
}

export function SupportPage() {
  return (
    <article className="card panel" style={{ width: "min(680px, 100%)" }}>
      <h2>Support</h2>
      <p>Questions about a shared list, a sign-in, or the iPhone app:</p>
      <p><a className="btn" href={`mailto:${supportEmail}?subject=ClearList%20support`}>{supportEmail}</a></p>
      <p className="muted">
        Invite links expire after 7 days and work once. If a link says it is invalid, ask the
        list owner for a new one.
      </p>
    </article>
  );
}
