import { supportEmail } from "../lib/config";

export function PrivacyPage() {
  return <article className="card panel" style={{ width: "min(680px, 100%)" }}>
    <h1 style={{ fontSize: 36 }}>Privacy</h1>
    <p>ClearList uses your account identifier, email where provided, and display name for shared lists. Lists you share, their items, membership and activity are stored with Supabase so the people you invite can collaborate.</p>
    <p>Personal lists and app data may sync between your Apple devices through iCloud. If you choose receipt scanning, the image and recognised text are sent through our server to Anthropic to extract receipt details. Avoid scanning information you do not want processed. Optional location features use device location when you grant permission.</p>
    {/* DRAFT, NOT YET APPROVED BY THE OWNER (M9b booking import). Remove this comment and set "Last updated" when approved. */}
    <p>If you import a booking, the text, photo or PDF you choose is sent through our server to Anthropic to read its dates, places and references, and isn't stored. A booking you share into ClearList waits on your phone until you add it or discard it, and is removed after seven days at most. Calendar files you export are made on your device and go only where you share them.</p>
    {/* DRAFT (M8 balances, design docs/plans/designs/M8-balances.md §12.2): not yet approved by the owner. Remove this comment, and the "(to confirm)" words, when it is. */}
    <p>Balances and payment links. ClearList works out who owes whom from the bills and payments on a list; it doesn't store a balance. When you mark a payment as made on a shared list, who paid whom, how much and when are stored on our servers and visible to the list's members, and, unless the person who received the money recorded it, it counts only once they confirm it. On your own lists they stay on your device and in your iCloud. Recurring bills on a shared list are made by our server on their dates for the list's members, and are stored like other shared bills. You can add your own Monzo, PayPal or Revolut username in Settings so people you share a list with can open your payment page; only they can see it, and you can remove it at any time. ClearList never sees, holds or moves money: a payment link opens the provider's own app or website, and whether you pay is between you and them. To show amounts in your currency, our server fetches the European Central Bank's daily reference rates through Frankfurter and keeps the latest ones for everyone, so the stored rates hold no information about you or your bills. Your requests to our server for rates are counted against your account to keep the service within its limits (to confirm: how long that count is kept). If you delete your account, your payment usernames are deleted; payments others recorded with you stay without your name, so their balances still add up.</p>
    {/* DRAFT, not yet approved by the owner (M9a, docs/PLAY_DATA_SAFETY.md §7 item 16). Remove the comment markers only when approved. */}
    {/* <p>On Android, the day map loads its map tiles from OpenFreeMap, which receives your device's IP address and the part of the map you view. ClearList stores none of it. On iPhone, Optimise Day sends the coordinates of a day's places, and the time you leave for drive and transit plans, to our server to look up travel times, as Android already does for travel between plans. Leave reminders, the Now and Next widget and the Live Activity or ongoing notification stay on your device.</p> */}
    <p>Invitation links contain a secret. Anyone with a valid, unused link may join with the permissions selected by the owner. Public invitation pages do not display list contents. This website does not use advertising trackers.</p>
    {/* DRAFT FOR THE OWNER, NOT APPROVED: the paragraph below is not yet published wording. Remove this comment and the paragraph's draft status once the owner approves it. */}
    <p>On a shared trip, members can vote for ideas. Your votes are visible to the trip's members and are deleted when you leave the trip or delete your account.</p>
    {/* DRAFT FOR THE OWNER, NOT APPROVED (M9e link price check, design docs/plans/designs/M9e-link-price-check.md §12). Remove the comment markers only when approved. */}
    {/* <p>When you tap Check Price Now, our server fetches the item's page once to read its price, as it does for previews; we keep the price the link had when it was added, with the item. Nothing checks prices in the background.</p> */}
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
