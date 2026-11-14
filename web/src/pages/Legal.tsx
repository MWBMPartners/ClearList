import { supportEmail } from "../lib/config";

export function PrivacyPage() {
  return <article className="card panel" style={{ width: "min(680px, 100%)" }}>
    <h1 style={{ fontSize: 36 }}>Privacy</h1>
    <p>ClearList uses your account identifier, email where provided, and display name for shared lists. Lists you share, their items, membership and activity are stored with Supabase so the people you invite can collaborate.</p>
    <p>Personal lists and app data may sync between your Apple devices through iCloud. If you choose receipt scanning, the image and recognised text are sent through our server to Anthropic to extract receipt details. Avoid scanning information you do not want processed. Optional location features use device location when you grant permission.</p>
    {/* DRAFT, NOT YET APPROVED BY THE OWNER (M9b booking import). Remove this comment and set "Last updated" when approved. */}
    <p>If you import a booking, the text, photo or PDF you choose is sent through our server to Anthropic to read its dates, places and references, and isn't stored. A booking you share into ClearList waits on your phone until you add it or discard it, and is removed after seven days at most. Calendar files you export are made on your device and go only where you share them.</p>
    <p>Invitation links contain a secret. Anyone with a valid, unused link may join with the permissions selected by the owner. Public invitation pages do not display list contents. This website does not use advertising trackers.</p>
    <p>We do not sell personal information. Server providers process information to operate the service. We retain account and shared-list data while needed to provide it. Deleting your account removes its associated server records and owned storage; a nonidentifying deletion receipt is retained to safely confirm retries.</p>
    <p>In the iPhone app, use Settings → Delete account to remove your ClearList account and its associated data. Apple-linked accounts require fresh Apple authorization. For a legacy email account, access requests, corrections, or help with deletion, contact <a href={`mailto:${supportEmail}`}>{supportEmail}</a>.</p>
    <p className="muted">Last updated 26 September 2026.</p>
  </article>;
}
export function SupportPage() {
  return <article className="card panel" style={{ width: "min(680px, 100%)" }}>
    <h1 style={{ fontSize: 36 }}>How can we help?</h1>
    <p>For help with an invitation, your account, or ClearList for iPhone, email <a href={`mailto:${supportEmail}?subject=ClearList%20support`}>{supportEmail}</a>.</p>
    <h2>Invitations</h2><p>Open the link on your iPhone, then choose Open ClearList. If the invitation is expired or already used, ask the list owner for a new one.</p>
    <h2>Your account</h2><p>Browser sign-in and list editing are currently unavailable. Existing browser sessions can be signed out using the button at the top of this page. Use the iPhone app for shared lists.</p>
    <h2>Account deletion</h2><p>Use Settings → Delete account in the iPhone app. If you have an older email/password account or cannot access the app, contact us from the email linked to your account and request account deletion. We will verify ownership before removing data. Never send your password, sign-in codes or receipt photos by email.</p>
  </article>;
}
