import { Link } from "react-router-dom";
import { appName, developerName, supportEmail } from "../lib/config";

const mail = (subject: string) => `mailto:${supportEmail}?subject=${encodeURIComponent(subject)}`;
const Email = ({ subject = `${appName} privacy` }: { subject?: string }) => <a href={mail(subject)}>{supportEmail}</a>;

export function PrivacyPage() {
  return <article className="card panel legal" style={{ width: "min(720px, 100%)" }}>
    <h1 style={{ fontSize: 36 }}>Privacy Policy</h1>
    <p className="muted">Last updated 6 November 2026.</p>
    <p>This policy covers {appName} for iPhone (with its Apple Watch app, widgets and share extension), {appName} for Android (with its Wear OS app and widgets), and this website. {appName} is developed by {developerName}. For any privacy question or request, email <Email />.</p>

    <h2 id="summary">In short</h2>
    <ul>
      <li>You can use {appName} without an account. Signed out, your lists, receipts and settings stay on your device.</li>
      <li>Information leaves your device only for the features described below, and only over encrypted connections (HTTPS).</li>
      <li>We don't sell personal information, show ads, or use advertising or tracking tools, in the apps or on this website.</li>
    </ul>

    <h2 id="account">Your account</h2>
    <p>An account is optional. You need one for shared lists, cloud backup and AI receipt scanning. There are no {appName} passwords:</p>
    <ul>
      <li><strong>On iPhone</strong> you sign in with Apple.</li>
      <li><strong>On Android</strong> you sign in with Google.</li>
    </ul>
    <p>From Apple or Google we receive an account identifier, your email address (with Apple this may be a private relay address) and your name, if the provider gives it. Our sign-in service also keeps the profile details the provider sends; for Google this includes a link to your profile picture, which {appName} doesn't use. Your name fills your <strong>display name</strong>, which you can change in Settings. Your display name is shown to the people in lists you share or join. Your email address is never shown to other people.</p>
    <p>Earlier versions of this website offered email accounts. If you have one, email <Email subject={`${appName} email account`} /> for help or to delete it.</p>

    <h2 id="shared-lists">Shared lists and what collaborators see</h2>
    <p>When you share a list, or join one through an invitation, the list is stored on our server so that every member sees changes live. Everyone in a shared list can see:</p>
    <ul>
      <li>the list's name, emoji, colour, budget and, for an event list, its date and place;</li>
      <li>its items, with their quantities, units, prices, aisles, notes, due dates and who an item is given to;</li>
      <li>the members' display names and roles, and their replies to an event;</li>
      <li>who added, ticked, gave or deleted an item and when, and who joined or left, in the list's activity feed;</li>
      <li>when a member is shopping from the list right now.</li>
    </ul>
    <p>A shared-list alert can show another member an item's name and its note. Members never see your email address, your personal lists, your receipts or your location.</p>
    <p>Invitation links contain a secret code. Anyone with a valid, unused link can join with the permissions the owner chose, so share links only with people you trust. Our server stores only a scrambled (hashed) form of the code, and links expire after seven days. Invitation pages on this website never show a list's contents.</p>

    <h2 id="backup">Cloud backup of personal lists</h2>
    <p>While you are signed in, both apps back up your personal lists and their items to your account on our server. Deleting a personal list or item in the app removes it from your device, but not its backed-up copy. Backed-up copies are deleted when you delete your account, or sooner if you ask us (see <Link to="/delete-account">Delete your account</Link>).</p>

    <h2 id="receipts">Receipt scanning and AI</h2>
    <p>You can scan a receipt with the camera, choose a photo of one (or, on Android, a file), or, on iPhone, scan one that Find Receipts in Photos suggests. How it is read depends on your setup:</p>
    <ul>
      <li><strong>On your device:</strong> without a sign-in or your own key, or once your free AI scans have run out and you have no key, the receipt is read on the device by Apple's or Google's on-device text recognition, and nothing is uploaded.</li>
      <li><strong>AI reading through our server:</strong> signed-in accounts get 4 free AI receipt scans a month. The receipt image is sent through our server to Anthropic, our AI provider, which returns the receipt's details, such as the shop, items and prices. Our server doesn't store the image. For each scan it records the outcome, the AI model, the size of the request and the time, to apply the monthly allowance and limit abuse. Anthropic processes the image on our behalf and may keep it for a limited time under its commercial terms.</li>
      <li><strong>Your own Anthropic key:</strong> if you add a personal Anthropic API key in Settings › Receipt AI, the image goes straight from your device to Anthropic under your own Anthropic account and its terms. The key is stored encrypted on your device.</li>
    </ul>
    <p>Saved receipts stay on your device. Avoid scanning anything you don't want processed.</p>

    <h2 id="photos-camera">Camera and photos</h2>
    <ul>
      <li><strong>Camera:</strong> {appName} uses the camera, when you open a scanner, to scan barcodes, receipts, printed or handwritten lists, and recipes. Barcodes and text are read on the device. Only a receipt you choose to read with AI is uploaded, as described above.</li>
      <li><strong>Choosing a photo:</strong> you can pick a receipt photo or a screenshot of a list from your library. The app gets only the photo you choose. On Android, {appName} uses the system photo picker and asks for no photo permission.</li>
      <li><strong>Find Receipts in Photos</strong> (iPhone only; optional, off until you turn it on in Settings › Features): {appName} asks for access to your photo library, then looks through photos from the last 7 days on your iPhone for one that looks like a receipt, and offers to scan it. This happens on the device. A photo is uploaded only if you then choose to scan it with AI. You can allow access to all photos or only selected photos, and turn the feature off at any time. The Android app doesn't have this feature and never reads your photo library.</li>
      <li><strong>Item photos</strong> you add to items stay on your device (and, on iPhone, in iCloud). They are never uploaded to our server, including for shared lists.</li>
    </ul>

    <h2 id="microphone">Microphone and speech</h2>
    <p>The microphone button in the add bar lets you add items by speaking. {appName} asks for microphone access the first time you tap it. Your speech is turned into text by your device's speech recognition: on the device where the language is supported, otherwise by your platform's speech service (Apple's on iPhone, your phone's default recognition service on Android) under its own terms. {appName} receives only the text, never the audio, and doesn't store recordings.</p>

    <h2 id="location">Location and store arrival reminders</h2>
    <p>Store arrival reminders are optional and off until you turn them on, in Settings › Features › Store Locations, or by saving a store when you finish a shopping trip.</p>
    <ul>
      <li><strong>What it's for:</strong> when you save a store, {appName} records where it is. When you later arrive at a saved store, it reminds you of the list linked to that store.</li>
      <li><strong>Background location:</strong> arrival reminders work even when {appName} is closed, so they need location access “all the time” (“Allow all the time” on Android, “Always” on iPhone). Your phone's own location services watch for your arrival at up to 20 saved stores and wake {appName} when you get there. With location allowed only while using the app, {appName} can still save stores, but arrival reminders stay off.</li>
      <li><strong>While you shop:</strong> with location allowed, {appName} checks where you are when you start shopping, to offer to save a store you haven't saved yet.</li>
      <li><strong>Where it goes:</strong> your location and saved stores are never sent to our server or shared with other members. On Android, saved stores stay on the phone; on iPhone they may sync between your Apple devices through iCloud.</li>
    </ul>
    <p>You can delete saved stores in the app, and turn location access off at any time in your phone's settings.</p>

    <h2 id="calendar">Calendar scanning</h2>
    <p>Calendar Scanning (Settings › Travel) looks at your calendar's events for the next 60 days to spot upcoming trips and suggest packing lists. {appName} asks for calendar access when you turn it on. Events are read on your device and never sent to us; the trips it finds are kept on your device. A packing list you create is a list like any other.</p>

    <h2 id="open-food-facts">Product and nutrition information (Open Food Facts)</h2>
    <p>To show product details and nutrition, {appName} looks products up in <a href="https://world.openfoodfacts.org/">Open Food Facts</a>, an independent, open food database. It sends the barcode number when you scan a product, and product names from your saved receipts when you save a receipt, view nutrition in Analytics or export your data. No account identifier is sent, but Open Food Facts receives your device's IP address, as any website would. Open Food Facts is not our service provider: its own privacy policy applies.</p>

    <h2 id="notifications">Notifications</h2>
    <p>Reminders you set are scheduled on your device. For shared-list alerts, while you are signed in with notifications allowed, your device's push token (from Apple's push notification service on iPhone, or Google's Firebase Cloud Messaging on Android) is stored with your account, together with your alert preferences and the lists you've muted. The token is removed when you sign out.</p>
    <p>On Android, Firebase also creates an installation ID for the app and sends it to Google when the app starts, whether or not you are signed in, so that push notifications can work.</p>

    <h2 id="google-services">Google services on Android</h2>
    <p>On Android, barcode and text recognition use Google's ML Kit, which reads images on the device. When you use a scanner, ML Kit sends Google information about the device and app, identifiers for this installation and performance figures, which Google uses for diagnostics and usage analytics. Signing in uses Google's own sign-in sheet.</p>

    <h2 id="recipes">Recipes</h2>
    <p>When you import a recipe from a link, your device fetches that page directly from the website; the address isn't sent to us. Recipes opened from a {appName} recipe code are fetched from our server, and importing one into a list records which recipe went into which list.</p>

    <h2 id="device-backups">Your device's own backups</h2>
    <p>On iPhone, personal lists, receipts and history may sync between your Apple devices through iCloud, under Apple's terms. On Android, Android's backup may include your lists, receipts, saved stores and settings in your Google Account; your sign-in session and personal API key are never included. We can't read either backup.</p>

    <h2 id="who">Who receives information</h2>
    <ul>
      <li><strong>Service providers that process it for us:</strong> Supabase (our database, sign-in, live updates and server functions), Anthropic (AI receipt reading), Apple Push Notification service and Google Firebase (notifications).</li>
      <li><strong>Sign-in providers:</strong> Apple on iPhone, Google on Android.</li>
      <li><strong>Independent third party:</strong> Open Food Facts (product lookups, above).</li>
      <li><strong>People you choose:</strong> the members of lists you share or join, and anyone you send an invitation, list or export to with your phone's share sheet.</li>
      <li><strong>Platform services you control:</strong> iCloud, Android backup, speech recognition and Google's ML Kit, under Apple's or Google's terms.</li>
    </ul>

    <h2 id="security">How we protect it</h2>
    <p>Every connection the apps make is encrypted (HTTPS). Our database lets each account read only its own data and the lists it belongs to. Invitation codes are stored only in hashed form. Your sign-in session and any personal Anthropic key are kept in the iOS Keychain on iPhone, and encrypted with an Android Keystore key on Android.</p>

    <h2 id="retention">How long we keep it</h2>
    <ul>
      <li>Your account, profile, shared and backed-up lists, activity feed, alert settings and scan records: while your account exists, until you delete it.</li>
      <li>When a shared list or item is deleted, the server keeps a deleted marker on it so every member's device removes it too, until the list owner's account is deleted.</li>
      <li>Push tokens: until you sign out or delete your account. Invitation links: they expire after seven days, or when the owner revokes them.</li>
      <li>Receipt images: our server doesn't keep them.</li>
      <li>Data on your devices: until you delete it or the app.</li>
    </ul>

    <h2 id="deletion">Deleting your account and data</h2>
    <p>On iPhone or Android, open Settings in {appName} and choose Account › Delete Account. You can also ask us by email, without the app. <Link to="/delete-account">Delete your account</Link> has the steps, what is deleted, what is kept and how long it takes, and how to ask us to delete some of your data without deleting your account.</p>

    <h2 id="choices">Your choices and requests</h2>
    <p>Every permission is optional and asked for when you first use the feature that needs it; you can withdraw it in your phone's settings. To ask for a copy of your information, a correction, or deletion, email <Email /> from the address linked to your account. We'll confirm the account is yours before acting.</p>

    <h2 id="website">This website</h2>
    <p>This website doesn't use advertising, analytics or tracking tools. An invitation link's code is passed to the {appName} app on your device; the website doesn't redeem invitations or show list contents.</p>

    <h2 id="changes">Changes</h2>
    <p>We'll update this page, and its date, when what {appName} does with your information changes.</p>
  </article>;
}

export function DeleteAccountPage() {
  return <article className="card panel legal" style={{ width: "min(720px, 100%)" }}>
    <h1 style={{ fontSize: 36 }}>Delete your {appName} account</h1>
    <p>This page explains how to delete your account and data in <strong>{appName}</strong>, the shopping-list app by <strong>{developerName}</strong>, on iPhone (App Store) and Android (Google Play). You can delete your account in the app, or ask us to do it without the app.</p>

    <h2 id="android">On Android</h2>
    <ol>
      <li>Open {appName}.</li>
      <li>On the Lists screen, tap <strong>Settings</strong> (the sliders button at the top right).</li>
      <li>Under <strong>Account</strong>, tap <strong>Delete Account</strong>.</li>
      <li>Tap <strong>Delete Account</strong> again to confirm.</li>
      <li>Tap <strong>Continue with Google</strong> and choose the Google Account you sign in to {appName} with.</li>
    </ol>

    <h2 id="iphone">On iPhone</h2>
    <ol>
      <li>Open {appName}.</li>
      <li>On the Lists screen, tap <strong>Settings</strong> (the sliders button at the top).</li>
      <li>Under <strong>Account</strong>, tap <strong>Delete Account</strong>.</li>
      <li>Tap <strong>Delete Account</strong> again to confirm.</li>
      <li>Tap <strong>Continue with Apple</strong> and confirm with the Apple ID you sign in to {appName} with.</li>
    </ol>
    <p>The deletion runs straight away. If it's interrupted, for example by a lost connection, Settings shows <strong>Resume Account Deletion</strong>: tap it to finish.</p>

    <h2 id="by-email">Without the app</h2>
    <p>Email <a href={mail(`Delete my ${appName} account`)}>{supportEmail}</a> with the subject “Delete my {appName} account”. Send it from the email address linked to your account: your Google Account's address if you use Android, or your Apple ID's address if you use iPhone. If you chose Hide My Email with Apple, tell us the relay address shown for {appName} in your Apple ID's Sign in with Apple settings. Please include:</p>
    <ul>
      <li>whether you use {appName} on iPhone, Android or both;</li>
      <li>your {appName} display name;</li>
      <li>whether you want the whole account deleted, or only some of your data (see below).</li>
    </ul>
    <p>We'll reply to confirm the account is yours before deleting anything. Never send passwords, sign-in codes or receipt photos by email. Older email accounts from this website can be deleted the same way.</p>

    <h2 id="deleted">What is deleted</h2>
    <ul>
      <li>Your {appName} account and its link to your Apple ID or Google Account (for Apple, {appName}'s Sign in with Apple authorization is revoked), and every signed-in session.</li>
      <li>Your profile: display name and email address.</li>
      <li>Lists you own, shared or backed up, with their items, members, invitations and activity. Members of your shared lists lose access to them.</li>
      <li>Your memberships in other people's lists, your event replies, your activity entries, your alert settings and muted lists, and your devices' push tokens.</li>
      <li>Your AI receipt-scan records and recipe-import records.</li>
    </ul>

    <h2 id="kept">What is kept</h2>
    <ul>
      <li><strong>Items you added to other people's shared lists</strong> stay in those lists and pass to the list's owner, so the other members keep them. Your display name stays on them as plain text (“added by” or “ticked by”), and in the activity entries other members made that name you. They remain until the list's owner deletes them or their own account.</li>
      <li><strong>A deletion receipt</strong> with no account ID, name or email: a one-way code made from the request, its status and the time. It is kept so a repeated request is confirmed safely, and can't be linked back to you.</li>
      <li><strong>Data on your devices:</strong> personal lists, receipts and history stay on your phone (and in iCloud or your Android backup) until you delete them or the app. Deleting your account doesn't erase them.</li>
      <li><strong>Data held by others:</strong> Anthropic may keep a receipt image for a limited time under its terms; Open Food Facts lookups were never linked to your account; Apple and Google keep their own records of your sign-in under their policies.</li>
      <li>If our database host holds a backup taken before your deletion, your data is removed from it when that backup expires.</li>
    </ul>

    <h2 id="some-data">Delete some data without deleting your account</h2>
    <p>In the app you can delete lists, items, receipts, purchase history, saved stores, loyalty cards and more, leave a shared list, stop sharing one, or sign out (which removes this device's push token). Deleting a personal list or item in the app doesn't delete its cloud-backup copy. To have backed-up copies, or any other data we hold, deleted while keeping your account, email <a href={mail(`Delete some of my ${appName} data`)}>{supportEmail}</a> as above and tell us what you want removed.</p>

    <h2 id="how-long">How long it takes</h2>
    <p>In the app, deletion finishes in moments. Email requests are completed within 30 days of confirming the account is yours, and we'll tell you when it's done.</p>
    <p className="muted">See also the <Link to="/privacy">Privacy Policy</Link> and <Link to="/support">Support</Link>.</p>
  </article>;
}

export function SupportPage() {
  return <article className="card panel legal" style={{ width: "min(680px, 100%)" }}>
    <h1 style={{ fontSize: 36 }}>How can we help?</h1>
    <p>For help with an invitation, your account, or {appName} for iPhone or Android, email <a href={mail(`${appName} support`)}>{supportEmail}</a>.</p>
    <h2>Invitations</h2><p>Open the link on your iPhone or Android phone, then choose Open {appName}. If the invitation is expired or already used, ask the list owner for a new one.</p>
    <h2>Your account</h2><p>Sign in from Settings in the app: with Apple on iPhone, or with Google on Android. Browser sign-in and list editing are currently unavailable. Existing browser sessions can be signed out using the button at the top of this page. Use the {appName} app on iPhone or Android for shared lists.</p>
    <h2>Account deletion</h2><p>On iPhone or Android, open Settings in {appName} and choose Account › Delete Account. If you have an older email/password account or can't use the app, contact us from the email linked to your account and ask for your account to be deleted. We will verify ownership before removing data. Never send your password, sign-in codes or receipt photos by email. <Link to="/delete-account">Delete your account</Link> has the full steps and says what is deleted and what is kept.</p>
    <h2>Privacy</h2><p>Read the <Link to="/privacy">Privacy Policy</Link> to see what {appName} collects, why, and who receives it.</p>
  </article>;
}
