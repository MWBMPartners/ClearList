import type { ReactNode } from "react";
import { Link } from "react-router-dom";
import { DraftPolicy } from "../components/DraftPolicy";
import { appName, developerName, supportEmail } from "../lib/config";

const showDraftPolicy = import.meta.env.VITE_SHOW_DRAFT_POLICY === "true";
function draft(node: ReactNode) {
  return showDraftPolicy ? <DraftPolicy>{node}</DraftPolicy> : null;
}

const mail = (subject: string) => `mailto:${supportEmail}?subject=${encodeURIComponent(subject)}`;
const Email = ({ subject = `${appName} privacy` }: { subject?: string }) => <a href={mail(subject)}>{supportEmail}</a>;

export function PrivacyPage() {
  return <article className="card panel legal" style={{ width: "min(720px, 100%)" }}>
    <h1 style={{ fontSize: 36 }}>Privacy Policy</h1>
    {showDraftPolicy ? draft(<>
    {/* DRAFT, NOT YET APPROVED */}
    <p className="muted">Last updated 28 November 2026.</p>
    </>) : null}
    <p>This policy covers {appName} for iPhone (with its Apple Watch app, widgets and share extension), {appName} for Android (with its Wear OS app and widgets), and this website. {appName} is developed by {developerName}. For any privacy question or request, email <Email />.</p>
    {showDraftPolicy ? draft(<>
    {/* DRAFT, NOT YET APPROVED */}
    <p>{developerName} is the data controller for the personal information described here. Postal address: [POSTAL ADDRESS — owner to supply]. Company number: [COMPANY NUMBER — owner to supply].</p>
    </>) : null}

    <h2 id="summary">In short</h2>
    <ul>
      <li>You can use {appName} without an account. Signed out, your lists, receipts and settings stay on your device.</li>
      <li>Information leaves your device only for the features described below, and only over encrypted connections (HTTPS).</li>
      <li>We don't sell personal information, show ads, or use advertising or tracking tools, in the apps or on this website.</li>
    </ul>

    {showDraftPolicy ? draft(<>
    {/* DRAFT, NOT YET APPROVED */}
    <h2 id="lawful-basis">Why we are allowed to use it (UK GDPR Article 6)</h2>
    <p>Each purpose has a UK GDPR Article 6 lawful basis:</p>
    <ul>
      <li><strong>Contract, Article 6(1)(b).</strong> Your account, shared lists, the cloud backup of personal lists while you are signed in, shared-list alerts, invitations, a recipe fetched by its code, and a preview or price for a link you added. On iPhone, place search stays on the device. On Android, place search sends the words you type; a search for a plan's place also sends the coordinates of the stop it belongs to, and our server rounds that centre to about 11 km before the Apple Maps Server API. Weather, on both apps, sends the coordinates of a place on a list rounded to two decimal places, about 1.1 km, to our server and then to WeatherKit. A travel time sends the coordinates of those places, at the precision they were saved, and the time you leave, to our server and then to the Apple Maps Server API. These are the steps you ask us to take to provide {appName}.</li>
      {/* OWNER REVIEW (D-01, DEV-01): the sentences about the first-use notice for receipt and bill scans replace "do not yet show that notice". They describe the apps' notice (ServicesAIScanNotice.swift, its Android twin), whose own wording is also marked OWNER REVIEW. */}
      <li><strong>Consent, Article 6(1)(a).</strong> Optional features you turn on: saving a Monzo, PayPal or Revolut username; store-arrival location, including in the background; and camera, photo library, microphone and calendar access. You can withdraw that consent at any time (see Your rights). Withdrawing it does not affect processing that was lawful before you withdrew it. Where the feature can run on the device instead, refusing leaves that on-device path. Before sending a receipt, bill, or booking to Anthropic, {appName} shows a first-time notice. Choosing Continue records your agreement per account on your device. Choosing Use On-Device or Cancel sends nothing. You can withdraw anytime in Settings › Receipt AI › Forget AI Scan Choice. A signed-out scan that uses your own Anthropic key goes straight to Anthropic under your own account and does not show this notice.</li>
      <li><strong>Legitimate interests, Article 6(1)(f).</strong> Records of calls to our server (the time, the endpoint, the model and token counts when the provider returns them, and whether the call succeeded), kept to apply allowances and limit abuse, and the non-identifying deletion receipt, kept so a repeated deletion request can be confirmed. We do not use these for advertising. You can object, as described under Your rights.</li>
    </ul>
    </>) : null}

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
    {showDraftPolicy ? draft(<>
    {/* CLEARLIST V2, NOT IN THE APPS YET: publish it with the V2 apps, not before (docs/clearlist-v2/SECURITY_PRIVACY.md, what is kept). */}
    <p>Details you add to an item on a shared list, and what you write about what a shared list is for, are part of that list. The other members can see them, and they stay on the list after you leave it or delete your account. Remove them first if you don't want them to stay.</p>
    </>) : null}
    {showDraftPolicy ? draft(<>
    {/* DRAFT FOR THE OWNER, NOT APPROVED: the paragraph below is not yet published wording. Remove this comment and the paragraph's draft status once the owner approves it. */}
    <p>On a shared trip, members can vote for ideas. Your votes are visible to the trip's members and are deleted when you leave the trip or delete your account.</p>
    </>) : null}

    <h2 id="backup">Cloud backup of personal lists</h2>
    <p>While you are signed in, both apps back up your personal lists and their items to your account on our server. Deleting a personal list or item in the app removes it from your device, but not its backed-up copy. Backed-up copies are deleted when you delete your account, or sooner if you ask us (see <Link to="/delete-account">Delete your account</Link>).</p>

    {showDraftPolicy ? draft(<>
    {/* OWNER REVIEW (DEV-05, server 22994c68, apps 956091b1): replaces the published sentence "Deleting a personal list or item in the app removes it from your device, but not its backed-up copy." That sentence is out of date once the prune ships; the owner must approve the change to published text. */}
    <p>After each backup run, your phone tells our server which personal lists and items it no longer holds, and our server deletes those backed-up copies. A personal list or item you delete in the app is therefore removed from its backup at the next backup run. Shared lists are not affected.</p>
    </>) : null}

    <h2 id="receipts">Receipt scanning and AI</h2>
    <p>You can scan a receipt with the camera, choose a photo of one (or, on Android, a file), or, on iPhone, scan one that Find Receipts in Photos suggests. How it is read depends on your setup:</p>
    <ul>
      <li><strong>On your device:</strong> without a sign-in or your own key, or once your free AI scans have run out and you have no key, the receipt is read on the device by Apple's or Google's on-device text recognition, and nothing is uploaded.</li>
      {showDraftPolicy ? draft(<>
    {/* DRAFT, NOT YET APPROVED */}
      <li><strong>AI reading through our server:</strong> signed-in accounts get 4 free AI receipt scans a month. The receipt image is sent through our server to Anthropic, our AI provider, which returns the receipt's details, such as the shop, items and prices. Before it is sent, your phone removes the personal details it can find from the photo, and the text it recognised goes with it, with those details replaced by labels, as described below. Some information may still be shared with Anthropic. Before a receipt, bill, or booking is sent, the first-time notice says so. Choosing Continue records your agreement per account on your device; choosing Use On-Device or Cancel sends nothing. You can withdraw anytime in Settings › Receipt AI › Forget AI Scan Choice. A bill or booking you choose to read with AI is sent the same way. Our server doesn't store the image. For each scan it records the time, the endpoint, the model, the token counts and whether it succeeded, linked to your account, to apply the monthly allowance and limit abuse. Those records are kept for 90 days and then deleted. Anthropic processes the image in the United States and may keep it for a limited time under its commercial terms.</li>
      {/* OWNER REVIEW (DV-02, DEV-01): a redacted scan sends the blacked-out photo and the placeholdered recognised text. The G-05 wording (image only) no longer holds for it. */}
    </>) : null}
      <li><strong>Your own Anthropic key:</strong> if you add a personal Anthropic API key in Settings › Receipt AI, the image goes straight from your device to Anthropic under your own Anthropic account and its terms. The key is stored encrypted on your device.</li>
    </ul>
    {showDraftPolicy ? draft(<>
    {/* OWNER REVIEW (G-D1, AI-01 to AI-05): new wording for placeholders before AI. Not yet approved. The limits sentence needs the owner's approval. */}
    <p>Before text from a receipt, bill or booking goes to Anthropic, our server replaces the personal details it can find in it with labels, so Anthropic receives as few of them as we can manage. The details replaced are: names, including your own name and e-mail address; e-mail addresses; phone numbers; home addresses and postcodes; dates of birth; passport, national and NHS numbers; booking and loyalty references; bank details; number plates; IP addresses; the query part of a web link; and health-related words, such as allergies, medication and religion-linked meals. A card number is shown only as its last four digits and is never restored. Anthropic's reply has each label swapped back for its detail before anything is stored or shown, so you still get the full receipt or booking. The labels are kept in memory for that one request and are not logged or stored. Finding details works by recognising patterns, labels and known names, so it cannot promise to find every detail: a first name on its own in running text, or a number written out in words, may go to Anthropic as written. Some information may therefore still be shared with Anthropic, and choosing Continue on the notice is your agreement to that.</p>
    {/* OWNER REVIEW (DV-01, DV-02; IMAGE_REDACTION §12-13): new wording for blacked-out photos. Not yet approved. */}
    <p>We remove what we can from receipt, bill and booking photos on your phone before they are sent. Your phone reads the printed text on the photo, paints a black box over each personal detail it finds (the same details as above) with its label written in the box, and then sends the changed photo. Anything the phone's reading misses stays on the photo, such as handwriting, faint or small print, faces and signatures, so some information may still be shared with Anthropic. If your phone cannot black out the details, the photo is not sent: a receipt or bill is then read on your device, and a booking shows an error. If the server's reading fails and you have your own Anthropic key, the blacked-out photo goes to Anthropic on your key; if your phone could not black it out, nothing is sent. A photo read with your own key while you are signed out is sent without changes, straight to Anthropic under your own account.</p>
    </>) : null}
    <p>Saved receipts stay on your device. Avoid scanning anything you don't want processed.</p>
    {showDraftPolicy ? draft(<>
    {/* DRAFT, NOT YET APPROVED BY THE OWNER (M9b booking import). Remove this comment and set "Last updated" when approved. */}
    {/* OWNER REVIEW (DV-03, DEV-14): every sentence after the first is new. The booking text is placeholdered and a photo or PDF is blacked out before it is sent. */}
    <p>If you import a booking, the first-time notice is shown before anything is sent. Choosing Continue records your agreement per account on your device; choosing Cancel sends nothing. What you choose is then sent through our server to Anthropic to read its dates, places and references, and isn't stored. Text goes with its personal details replaced by labels, as described under Receipt scanning and AI. A booking photo goes with the personal details we found blacked out; some information may still be shared with Anthropic. A PDF with usable text goes as text; a PDF without it goes as a blacked-out picture of its first page, and if that cannot be done, nothing is sent. A booking you share into ClearList waits on your phone until you add it or discard it, and is removed after seven days at most. Calendar files you export are made on your device and go only where you share them.</p>
    </>) : null}
    {showDraftPolicy ? draft(<>
    {/* DRAFT (M8 balances, design docs/plans/designs/M8-balances.md §12.2): not yet approved by the owner. Remove this comment when it is. */}
    <p>Balances and payment links. ClearList works out who owes whom from the bills and payments on a list; it doesn't store a balance. When you mark a payment as made on a shared list, who paid whom, how much and when are stored on our servers and visible to the list's members, and, unless the person who received the money recorded it, it counts only once they confirm it. On your own lists they stay on your device and in your iCloud. Recurring bills on a shared list are made by our server on their dates for the list's members, and are stored like other shared bills. You can add your own Monzo, PayPal or Revolut username in Settings so people you share a list with can open your payment page; only they can see it, and you can remove it at any time. ClearList never sees, holds or moves money: a payment link opens the provider's own app or website, and whether you pay is between you and them. To show amounts in your currency, our server fetches the European Central Bank's daily reference rates through Frankfurter and keeps the latest ones for everyone, so the stored rates hold no information about you or your bills. Your requests to our server for rates are counted against your account to keep the service within its limits, and that count is kept for 90 days. If you delete your account, your payment usernames are deleted; payments others recorded with you stay without your name, so their balances still add up.</p>
    </>) : null}
    {showDraftPolicy ? draft(<>
    {/* DRAFT, NOT YET APPROVED */}
    <p>Each call our server makes for your account can add a usage record: the time, the endpoint (receipt or booking reading, a link preview, place search, weather, or an exchange-rate fetch), the model and token counts when the provider returns them, and whether the call succeeded. The record is linked to your account. It is kept for 90 days and then deleted. It is not used to advertise to you.</p>
    </>) : null}

    <h2 id="photos-camera">Camera and photos</h2>
    <ul>
      <li><strong>Camera:</strong> {appName} uses the camera, when you open a scanner, to scan barcodes, receipts, printed or handwritten lists, and recipes. Barcodes and text are read on the device. Only a receipt or bill you choose to read with AI, or a booking you choose to import, is uploaded, as an image and as described above; text read on the device stays on it.</li>
      {/* OWNER REVIEW (G-05, DEV-02): published sentence widened from "a receipt" to receipt, bill and booking, to match what the apps send. */}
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
      {showDraftPolicy ? draft(<>
    {/* DRAFT, NOT YET APPROVED */}
      <li><strong>Background location:</strong> arrival reminders are geofence reminders. They work even when {appName} is closed, so they need location access “all the time” (“Allow all the time” on Android, “Always” on iPhone). Before Android asks for “Allow all the time”, the app shows a prominent disclosure titled “Location in the Background”: “{appName} uses your location in the background, even when the app is closed, to notice when you arrive at a store you saved and remind you of its list.” Continue goes on to Android's request. Not Now asks for nothing. On Android the geofence runs in Google Play services, which watches for your arrival at up to 20 saved stores and wakes {appName} when you get there, including while the app is closed or not in use. That background check is processed on the device. With location allowed only while using the app, {appName} can still save stores, but arrival reminders stay off.</li>
    </>) : null}
      <li><strong>While you shop:</strong> with location allowed, {appName} checks where you are when you start shopping, to offer to save a store you haven't saved yet.</li>
      <li><strong>Where it goes:</strong> the position used for arrival reminders, and the stores you save for them, stay on your device and are not shared with other members. On Android those saved stores stay on the phone; on iPhone they may sync between your Apple devices through iCloud. A place you set on an event or trip is stored with that list and synced, including its latitude and longitude when you set them. Looking up a travel time sends those coordinates and the time you leave to our server and then to Apple Maps.</li>
    </ul>
    {showDraftPolicy ? draft(<>
    {/* DRAFT, NOT YET APPROVED */}
    <p>Location for arrival reminders is processed on your device. It is collected in the background only while those reminders are on and the phone is allowed to use location all the time: the system watches the saved stores and wakes {appName} when you arrive, even if you are not using the app. To turn it off, tap Not Now on the “Location in the Background” disclosure, turn arrival alerts off in Settings › Features › Store Locations, delete the saved stores, or set {appName}'s location permission to anything other than “Allow all the time” (Android) or “Always” (iPhone) in your phone's settings. You can also delete saved stores in the app.</p>
    </>) : null}

    {showDraftPolicy ? draft(<>
    {/* CLEARLIST V2, NOT IN THE APPS YET. The owner agreed on 22 Dec 2026 that this page must say it; publish it with the V2 apps, not before. Sources: AndroidPhotoPlaces.kt (the name, and the area within 500 m), the iPhone's ServicesPlaceSearch. */}
    <p><strong>Where a photo was taken.</strong> When you take a photo in {appName}, you can choose to keep where you were with the item. This is off until you turn it on for that photo, and you can remove it from the item at any time. It is your position when you took the photo, not the position of what is in it. If you then ask {appName} to find the place, the name you search for and the area around that position, within about 500 metres, go to a map service: Apple Maps on iPhone, and on Android your phone's own map service, which is normally Google's. They receive them under their own terms. Without that search, nothing goes to a map service. On your own lists the position is stored with the item and is backed up with it. On a shared list, other members can see it if you choose to include it.</p>
    </>) : null}

    {showDraftPolicy ? draft(<>
    {/* CLEARLIST V2, NOT IN THE APPS YET. OWNER REVIEW: these paragraphs are new (23 Dec 2026: "lists the AI may see", docs/clearlist-v2/AI_LISTS.md). Publish them with the setting, not before, and only once the review step after the notice is in both apps. They must say what the notice says (ios/Clearlist/ServicesListAbout.swift, ListAboutText). Sources: android/docs/API_CONTRACT.md §20; supabase/migrations/20270108100000_ai_lists.sql (what is kept, the 90 days, the export); supabase/functions/_shared/ai/lists.ts and menu.ts. */}
    <p><strong>Lists the AI may see.</strong> To help suggest where to save something, {appName} can work out a few general words for what each of your lists is for, and can let the AI see your lists. Both are optional.</p>
    <p>On an iPhone with Apple Intelligence turned on, in a language it supports, the iPhone works out those words itself, and nothing is sent to us or to anyone else for that. You can turn it off in Settings, which removes the words.</p>
    <p>Letting the AI see your lists is off until you turn it on in Settings › Smart Inbox and continue past its notice. While it is on:</p>
    <ul>
      <li>{appName} sends our server, for each of your lists that isn't private (up to 60 of them), its name, its kind, up to six words for what it is for, which can include what you wrote the list is for, and whether it is shared. Our server keeps this so that whatever you capture, from the app, the share sheet or a Shortcut, can be read with it.</li>
      <li>When something you capture is read, our server sends those names, kinds and words with it to Anthropic, our AI provider, whose AI answers with the list it fits. The answer only orders the lists {appName} suggests: nothing is saved to a list until you choose.</li>
      <li>On phones that can't work out what a list is for themselves, {appName} also sends a list's name and up to 12 of its item names through our server to Anthropic, once the list holds three items and again if you rename it, and the AI answers with a few general words. For a list you share, only its name is sent for this.</li>
    </ul>
    <p>This information may be shared with Anthropic, including any health or other sensitive details in it, and by continuing past the notice you consent to that. Anthropic processes it in the United States and may keep it for a limited time under its commercial terms.</p>
    <p><strong>Private lists.</strong> You can mark any list Private. A private list's name, words and items are left out of everything above. Lists you share, and lists in which we notice health, identity, bank or legal matters, start as Private until you choose otherwise. We may not notice every one, so after you turn the setting on, {appName} shows you your lists to check before any are sent. A shared list that someone else renames becomes Private again. Lists kept only on your phone are always left out. Something you capture is read before it is saved, so a capture you then save to a private list has been read as described under Smart Inbox.</p>
    <p>What we keep for this: when you agreed, which lists you marked Private or not, the names, kinds and words above, and a record of each use with its cost. Turning the setting off deletes the names, kinds and words from our server, removes the words learned through it from your phone and withdraws your consent. The names, kinds and words are also deleted 90 days after your phone last sent them, and when you use Delete Smart Inbox Data. Your Private marks are kept with your account, so they still apply if you turn the setting on again, and are deleted with it. Download My Data includes your Private marks and the names, kinds and words we hold.</p>
    </>) : null}

    <h2 id="calendar">Your calendar</h2>
    <p>Calendar Scanning (Settings › Travel) looks at your calendar's events for the next 60 days to spot upcoming trips and suggest packing lists. {appName} asks for calendar access when you turn it on. Events are read on your device and never sent to us; the trips it finds are kept on your device. A packing list you create is a list like any other.</p>
    <p>When you add something from the Smart Inbox to your calendar, you check and save the entry yourself. The first time, {appName} may ask for calendar access; turning that on doesn't turn on Calendar Scanning. With access, the app reads the events at the time of the thing you're adding, to say if it clashes or is already there, and Undo can remove the entry it added. This happens on your phone, and nothing from your calendar is sent. The app keeps that entry's identifier, name and times on your phone, and removes them when you sign out, delete your account, delete your Smart Inbox data or withdraw your Smart Inbox agreement.</p>

    <h2 id="open-food-facts">Product and nutrition information (Open Food Facts)</h2>
    <p>To show product details and nutrition, {appName} looks products up in <a href="https://world.openfoodfacts.org/">Open Food Facts</a>, an independent, open food database. It sends the barcode number when you scan a product, and product names from your saved receipts when you save a receipt, view nutrition in Analytics or export your data. No account identifier is sent, but Open Food Facts receives your device's IP address, as any website would. Open Food Facts is not our service provider: its own privacy policy applies.</p>

    <h2 id="notifications">Notifications</h2>
    <p>Reminders you set are scheduled on your device. For shared-list alerts, while you are signed in with notifications allowed, your device's push token (from Apple's push notification service on iPhone, or Google's Firebase Cloud Messaging on Android) is stored with your account, together with your alert preferences and the lists you've muted. The token is removed when you sign out.</p>
    <p>On Android, Firebase also creates an installation ID for the app and sends it to Google when the app starts, whether or not you are signed in, so that push notifications can work.</p>
    {/* Added on the app owner's instruction, 20 Dec 2026 (docs/widgets/OWNER_CHECKLIST.md item 7). Sources: migration
        20261220100000_live_activities (clearlist_live_activities: 12-hour CHECK, cascades from the device row and the account,
        export key live_activities without tokens) and list-notify kind progress (APNs content-state of two counts; sealed FCM
        "live" message on Android). API_CONTRACT §2.9, §3.4a, §3.12. */}
    <p id="live-updates">Live shopping updates. When you shop from a shared list with a Live Activity on iPhone, or with the shopping notification on Android, your device registers that trip with our server so that items other people tick off can update the counts on your Lock Screen. For this we keep your device's push token, the Live Activity's own push token on iPhone, and which lists the trip shows (up to 20), for at most 12 hours. The registration is removed when the trip ends, when you sign out or when you delete your account. These updates carry only how many items have been collected and how many there are in total, not item names: your phone fills in the names from its own copy of the list. On iPhone they pass through Apple's push notification service, which can see the two numbers. On Android they are encrypted before they reach Google. Download My Data lists these registrations, without the tokens.</p>

    {showDraftPolicy ? draft(<>
    {/* OWNER REVIEW (P-01, PC-01; 3P-04 to 3P-07): sealed alert text. New wording, not yet approved. Check the date the transition ends (PUSH_LEGACY_PLAINTEXT). */}
    <p>Alerts are sealed on their way to your phone. Your phone keeps a random key, registered with its push token, and our server encrypts the alert's title, its text and the details it needs to open the right list before it passes the alert to Apple or Google. Apple and Google see only a generic alert, “{appName}” with the words “New activity”, an encrypted message and the kind of alert it is. Your phone opens the message and shows the alert as it would have shown it before. Apple and Google can still see that an alert was sent, when, to which push token, roughly how large it was, and its kind. A phone on an older version of the app, which sends no key, still receives the alert's text in clear until that support ends (check: date).</p>
    </>) : null}

    <h2 id="google-services">Google services on Android</h2>
    <p>On Android, barcode and text recognition use Google's ML Kit, which reads images on the device. When you use a scanner, ML Kit sends Google information about the device and app, identifiers for this installation and performance figures, which Google uses for diagnostics and usage analytics. Signing in uses Google's own sign-in sheet.</p>

    <h2 id="recipes">Recipes</h2>
    <p>When you import a recipe from a link, your device fetches that page directly from the website; the address isn't sent to us. Recipes opened from a {appName} recipe code are fetched from our server, and importing one into a list records which recipe went into which list.</p>

    {showDraftPolicy ? draft(<>
    {/* DRAFT, NOT YET APPROVED */}
    <h2 id="device-backups">Your device's own backups</h2>
    <p>On iPhone, personal lists, receipts and history may sync between your Apple devices through iCloud, under Apple's terms. On Android, Android's backup (Auto Backup) is switched on (<code>android:allowBackup=true</code>). It can copy the on-device database, clearlist.db, and the backed-up settings to your Google Account on Android's own schedule, when backup is on for the phone. That database holds lists, receipts and saved stores; the settings file holds the backed-up settings. The backup may include names from lists shared with you. Those shared copies are discarded when a backup is restored. Your sign-in session and personal API key are not included. We can't read that backup. You can turn Android's backup off in your phone's settings.</p>
    </>) : null}

    {/* Smart Inbox section: approved by the app owner on 20 Dec 2026 ("refine and make sure the privacy policy for the
        smart inbox is full proof from a legal perspective and once you are happy consider it approved"). Every statement
        is sourced: docs/universal-inbox/PRIVACY_REVIEW.md, CONTRACT.md §13 and §16, docs/gdpr/PII_LAYER.md, the code
        (policy.ts, notify.ts, reconcile.ts, the retention purge) and Anthropic's own pages, checked on 20 Dec 2026:
        Commercial Terms (no training on Customer Content; the DPA is incorporated), the Data Processing Addendum
        (Anthropic is the processor; UK transfers use the UK Addendum to the EU SCCs) and the Privacy Center retention
        article (inputs and outputs deleted within 30 days; flagged content up to 2 years, safety scores up to 7). Not
        legal advice: a solicitor's review is still recommended. Keep it in step with the consent notice in the apps. */}
    <h2 id="smart-inbox">Smart Inbox</h2>
    <p>Smart Inbox is optional. It is off until you turn it on in Settings and agree to its notice. It reads what you send to {appName} and turns it into proposals, such as a trip plan, a receipt, a recipe or a bill split, which you accept, change or dismiss. {developerName} is responsible for this processing (the controller). For any question about it, contact <Email subject={`${appName} Smart Inbox privacy`} />.</p>
    <p><strong>What we collect.</strong> What you share with Smart Inbox or add to it: files (PDF, JPEG, PNG, HEIC or HEIF), text and web links, with the title and address of the page they came from. We also keep the original file, the text read from it, the facts read from it, the proposals and what you decided about them, the rules Smart Inbox learns from your own decisions, and your Smart Inbox settings, including when you agreed and when you withdrew. Your devices' capture keys are stored only as hashes, with the label you gave them. Reference numbers, such as booking references, are stored only as fingerprints made with a secret key that only our server holds, and are used only to match a later change to the same booking. Without that key a fingerprint can't be matched to a number.</p>
    <p><strong>What happens on your phone.</strong> For a PDF or a photo, your phone reads the text itself and sends that text with the file (up to 40 KB of text). On iPhone, a photo or scanned PDF shared from another app may wait until {appName} has read it before it is uploaded. If your phone can read no text from a file, such as a photo with no printed words, handwriting or an unreadable scan, the file itself is sent, and may be passed to Anthropic as it is, because nothing inside it can be replaced.</p>
    <p><strong>What is sent to Anthropic, and why.</strong> Only after you have agreed, and only for an item that simple rules could not read, our server sends that item to Anthropic, our AI provider, so that its model can read and sort it. Before the text leaves our server, personal details we can recognise are replaced with labels such as ⟦NAME_1⟧: names, e-mail addresses, phone numbers, postal addresses, booking and loyalty references, passport and national numbers, dates of birth, bank details, number plates, IP addresses, the query part of a link, and words about health. Card numbers are cut to their last four digits. The labels are swapped back when the reply arrives, so you still see your details. Recognising details relies on patterns and labels, so we can't promise to find every one, and some personal information may still be shared with Anthropic, as may anything in a file sent as it is. Only that one item is sent: not your other imports, lists, trips or receipts, and no account, device or import identifier. If you choose overnight processing, items go to Anthropic together in a batch.</p>
    <p><strong>What Anthropic does with it.</strong> Anthropic processes these items on our behalf, as our processor, under its commercial terms and its data processing addendum. Those terms don't allow Anthropic to train its models on what we send. Anthropic deletes what we send, and its replies, within 30 days. The exceptions are content its automated safety systems flag under its usage policies, which it may keep for up to 2 years (and the safety scores it gives that content for up to 7 years), and anything the law requires it to keep. Anthropic may process this information outside the UK, including in the United States. Its data processing addendum protects that transfer with the UK International Data Transfer Addendum to the EU Standard Contractual Clauses.</p>
    <p><strong>Shared links.</strong> When you share a link, our server may visit the page to read it, without your cookies or any login, and after removing tracking and e-mail parameters from the address. The website sees a visit from our server, labelled as {appName}, not from you or your device.</p>
    <p><strong>Why we are allowed to do this (UK GDPR).</strong> We store what you send and turn it into proposals to provide the feature you turned on (Article 6(1)(b), performing our agreement with you). We send items to Anthropic only with your consent (Article 6(1)(a)). If an item contains health information or other special category information, your agreement is your explicit consent to that information being handled in the same way (Article 9(2)(a)). If you would rather it wasn't, don't send that item. We keep records made of ids, codes and counts, limit spending and protect the service from misuse because we have a legitimate interest in keeping it secure, reliable and affordable (Article 6(1)(f)).</p>
    <p><strong>Other people's details.</strong> What you share may include details about other people, such as fellow travellers on a booking or the sender of an invoice. We use them only to provide Smart Inbox to you. They get the same protection as your own details and are deleted on the same schedule. Please share only what you are entitled to share.</p>
    <p><strong>Proposals are automatic; decisions are yours.</strong> Smart Inbox makes its proposals automatically, but nothing is added to your lists, trips or receipts until you confirm it, unless you turn on automatic filing in Settings. Even then, items that look sensitive always wait for you, and anything filed can be undone. Smart Inbox makes no decision about you that has legal or similarly significant effects.</p>
    {showDraftPolicy ? draft(<>
    {/* CLEARLIST V2, NOT IN THE APPS YET. OWNER REVIEW: new wording (25 Dec 2026). Publish it with the V2 apps, not before; the paragraph above must then lose "until you confirm it". The part about links is true only once `20270112100000_inbox_link_described` and its inbox-worker are live. Sources: UtilitiesInboxSelfFiling.swift, UtilitiesFilingPatterns.swift, supabase/functions/_shared/inbox/router.ts (describedLink). */}
    <p><strong>What is filed without asking.</strong> Receipts and recipes that Smart Inbox reads are saved in their own sections without a tap. You can choose Always Ask for either in Settings. Items that may repeat something you have, or that could not be checked, wait for you. {appName} also notices where you put things, such as clothes from one shop in one list, and may ask whether to put the next ones there by itself. It does so only after you say yes, and it asks again once you move one of them. What it notices is kept on your phone and is not sent to us. You can see it and remove it in Learned Rules, and undo anything that was filed.</p>
    <p><strong>What a shared link is about.</strong> When our server visits a page you shared, what the page says about itself, such as its title, description, brand, category and price, may be shared with Anthropic so that its model can say what the link is.</p>
    </>) : null}
    <p><strong>Consent and withdrawal.</strong> Without your agreement nothing is sent to Anthropic: what you share before you agree is held, and not sent, until you choose to organise it. You can withdraw in Settings at any time, as easily as you agreed. From then on no new content goes to Anthropic. A batch already sent for overnight processing can't be recalled, but when its result comes back it is held and nothing is filed. Withdrawing doesn't affect what was done before.</p>
    <p><strong>How long we keep it.</strong> You choose 0, 30 or 90 days in Settings, and 30 is the default. Once an item is filed, dismissed or undone and that time has passed, its original file is deleted and its text, link and source names are erased (with 0 days, at the next hourly clean-up). Items still waiting for you keep theirs. Items held for your agreement or for your monthly allowance are closed after 45 days. When the text is erased, the quotes read from it and other free text in the proposals are erased too. What stays is what Smart Inbox needs later: the facts read from the item (to match a later change to the same booking), the details needed to undo an action, the saved state of a trip or booking it changed, and a fingerprint of the content (to spot the same thing shared again). These stay until you choose Delete Smart Inbox Data or delete your account. Evidence behind learned rules is kept for 180 days. Records of what happened (ids, codes and counts, no content) are kept for 365 days, and alert records for 90 days. A record of each AI task (when it ran, which allowance it used and what it cost, with no content) is kept while you have an account. A capture key stops working after 90 days without use, and after a year in any case. Our hosting provider keeps daily backups of the database for 8 days, so deleted information can stay in a backup until that backup expires.</p>
    <p><strong>Your choices and rights.</strong> Download My Data (Settings, Account) gives you a copy: one file built on your phone with your Smart Inbox items, the facts read from them, proposals, rules, settings and the original files still kept, along with your other account data. Secrets and the keyed fingerprints are left out. You can correct a proposal before you accept it. Delete Smart Inbox Data, in the same place, removes everything Smart Inbox holds for you on our servers and on your phone, except records already filed into your lists and trips, your Smart Inbox settings and the labels of your capture keys. It can't be undone. Deleting your account removes all of it. To object to or restrict this processing, withdraw your consent, turn Smart Inbox off, or contact us. Under UK GDPR you also have the rights of access, correction, erasure, restriction, objection and data portability. Contact <Email subject={`${appName} Smart Inbox privacy`} /> to use them, and we will reply within one month. You can complain to the Information Commissioner's Office at <a href="https://ico.org.uk/make-a-complaint/">ico.org.uk</a> or on 0303 123 1113.</p>
    <p><strong>Who else is involved.</strong> Supabase hosts Smart Inbox's database, files and server functions in the European Union (Ireland), as our processor. Apple and Google deliver Smart Inbox alerts. An alert says only "Smart Inbox" and how many items need a look. You can turn alerts off in Settings.</p>
    <p><strong>Security.</strong> Smart Inbox files are kept in private storage that the app reaches only through short-lived links for your own account. Information travels encrypted. Our server's logs keep codes and counts, not what you sent.</p>
    <p><strong>Age.</strong> Smart Inbox, like {appName}, is for people aged 18 and over.</p>

    {showDraftPolicy ? draft(<>
    {/* DRAFT, NOT YET APPROVED */}
    <h2 id="who">Who receives information</h2>
    <ul>
      {/* OWNER REVIEW (DV-01 to DV-03, G-D1): the Anthropic entry below is new wording. */}
      <li><strong>Service providers that process it for us:</strong> Supabase, in the eu-west-1 region (our database, sign-in, live updates, storage and server functions); Anthropic in the United States (receipt and bill photos, blacked out on your phone where personal details were found, with the text your phone recognised; booking text, photos and PDFs in the same form; personal details replaced by labels; a photo read with your own key while signed out is sent as it is). On iPhone, place search stays on the device. On Android, place search sends the words you type to our server, and a search for a plan's place also sends that stop's coordinates; our server rounds that centre to about 11 km before the Apple Maps Server API. Weather sends a place's coordinates, rounded to two decimal places, about 1.1 km, to WeatherKit. A travel time sends the coordinates of those places, at the precision they were saved, and the time you leave, to the Apple Maps Server API. Frankfurter publishes the European Central Bank's reference rates and receives no personal data. A link preview fetches the URL you entered from that site; the site is not our processor, and the address is not stored in the usage record. Apple Push Notification service and Google Firebase deliver notifications.</li>
      <li><strong>Sign-in providers:</strong> Apple on iPhone, Google on Android.</li>
      <li><strong>Independent third party:</strong> Open Food Facts (product lookups, above).</li>
      <li><strong>People you choose:</strong> the members of lists you share or join, and anyone you send an invitation, list or export to with your phone's share sheet.</li>
      <li><strong>Platform services you control:</strong> iCloud, Android's backup, speech recognition and Google's ML Kit, under Apple's or Google's terms.</li>
    </ul>
    </>) : null}
    {showDraftPolicy ? draft(<>
    {/* DRAFT, not yet approved by the owner (M9a, docs/PLAY_DATA_SAFETY.md §7 item 16). Remove the comment markers only when approved. */}
    <p>On Android, the day map loads its map tiles from OpenFreeMap, which receives your device's IP address and the part of the map you view. ClearList stores none of it. On iPhone, Optimise Day sends the coordinates of a day's places, and the time you leave for drive and transit plans, to our server to look up travel times, as Android already does for travel between plans. Leave reminders, the Now and Next widget and the Live Activity or ongoing notification stay on your device.</p>
    </>) : null}
    {/* DRAFT FOR THE OWNER, NOT APPROVED (M9e link price check, design docs/plans/designs/M9e-link-price-check.md §12). Remove the comment markers only when approved. */}
    {/* <p>When you tap Check Price Now, our server fetches the item's page once to read its price, as it does for previews; we keep the price the link had when it was added, with the item. Nothing checks prices in the background.</p> */}

    {showDraftPolicy ? draft(<>
    {/* DRAFT, NOT YET APPROVED */}
    <h2 id="transfers">International transfers</h2>
    <p>Some of these providers store or access personal information outside the UK. The safeguard for each one is set out below, for Xavier to confirm before this section is published.</p>
    <ul>
      <li><strong>Supabase (eu-west-1).</strong> Account data, shared and backed-up lists, stored files and usage records are kept in Amazon Web Services' eu-west-1 region (Ireland). Supabase is a US entity. The safeguard is its data processing agreement, using Standard Contractual Clauses plus the UK Addendum, or the UK International Data Transfer Agreement.</li>
      {/* OWNER REVIEW (DV-01 to DV-03, G-D1): the sentences in this entry are new wording. */}
      <li><strong>Anthropic (United States).</strong> A receipt or bill you ask us to read sends a photo with the personal details we could find blacked out, with the text your phone recognised, where those details are replaced by labels; some information may still be shared. A booking you import sends its text, or its photo or PDF, in the same form. A photo read with your own key while signed out is sent as it is. The safeguard is Anthropic's data processing agreement, using Standard Contractual Clauses plus the UK Addendum, or the UK International Data Transfer Agreement.</li>
      <li><strong>Apple.</strong> Sign in with Apple, push notifications, the Apple Maps Server API and WeatherKit. The safeguard is Apple's data processing agreement and its Standard Contractual Clauses plus the UK Addendum. iCloud, including CloudKit, is your own iCloud under your Apple ID, not a transfer we make for our own purposes.</li>
      <li><strong>Google.</strong> Sign in with Google, Firebase Cloud Messaging, ML Kit diagnostics and Android's backup. The safeguard is Google's data processing agreement and its Standard Contractual Clauses plus the UK Addendum.</li>
      <li><strong>Frankfurter.</strong> Our server fetches reference rates from Frankfurter. That request carries no personal data about you.</li>
      <li><strong>Link previews.</strong> The URL you enter is fetched from that site. The site is not a processor of ours. The address is not stored on the usage record.</li>
    </ul>
    </>) : null}

    <h2 id="security">How we protect it</h2>
    <p>Every connection the apps make is encrypted (HTTPS). Our database lets each account read only its own data and the lists it belongs to. Invitation codes are stored only in hashed form. Your sign-in session and any personal Anthropic key are kept in the iOS Keychain on iPhone, and encrypted with an Android Keystore key on Android.</p>

    {showDraftPolicy ? draft(<>
    {/* DRAFT, NOT YET APPROVED */}
    <h2 id="retention">How long we keep it</h2>
    <ul>
      {/* OWNER REVIEW (DEV-05): the last sentence of this item is new. */}
      <li>Your account, profile, shared and backed-up lists, activity feed and alert settings: while your account exists, until you delete it. A personal list or item you delete is removed from its backup at the next backup run.</li>
      <li>Usage records linked to your account (the time, the endpoint, the model and token counts when present, and whether the call succeeded): 90 days, then a scheduled job deletes them.</li>
      <li>When a shared list or item is deleted, the server keeps a deleted marker on it so every member's device removes it too, until the list owner's account is deleted.</li>
      <li>Push tokens: until you sign out or delete your account. Invitation links: they expire after seven days, or when the owner revokes them.</li>
      <li>Receipt images and booking files: our server doesn't keep them. A booking you share into the app and have not added is removed from the phone after seven days at most.</li>
      <li><strong>Deletion receipt.</strong> After the account is deleted we keep a non-identifying receipt (a one-way code of the request, its status and the time, with no account id, name or email) so a repeated request can be confirmed. The database does not delete that receipt on a timer: it is kept so a retry still matches after an arbitrarily long time offline. [DELETION RECEIPT PERIOD — owner to confirm if a maximum is wanted. The repo does not set one.]</li>
      <li><strong>Host backups.</strong> If Supabase still holds a backup or a point-in-time recovery snapshot from before the deletion, the data leaves that copy when the snapshot expires. [SUPABASE BACKUP / PITR WINDOW — not stated in the repo. Owner to fill in the project's backup and point-in-time recovery window.]</li>
      <li>Data on your devices: until you delete it or the app.</li>
    </ul>
    </>) : null}

    <h2 id="deletion">Deleting your account and data</h2>
    <p>On iPhone or Android, open Settings in {appName} and choose Account › Delete Account. You can also ask us by email, without the app. <Link to="/delete-account">Delete your account</Link> has the steps, what is deleted, what is kept and how long it takes, and how to ask us to delete some of your data without deleting your account.</p>

    {showDraftPolicy ? draft(<>
    {/* DRAFT, NOT YET APPROVED */}
    <h2 id="rights">Your rights</h2>
    <p>Every permission is optional and asked for when you first use the feature that needs it; you can withdraw it in your phone's settings. Under the UK GDPR you can ask us for access, correction and deletion, and also to:</p>
    <ul>
      <li>restrict how we use your personal information;</li>
      <li>receive a portable copy of information you provided, where the basis is contract or consent and we process it by automated means;</li>
      <li>object to processing based on legitimate interests;</li>
      <li>withdraw consent, where we rely on consent, at any time. Withdrawing consent does not affect processing that was lawful before you withdrew it. You withdraw a phone permission in your phone's settings, turn the feature off in {appName}, or delete the optional information (for example a payment username).</li>
    </ul>
    <p>Email <Email /> from the address linked to your account. We'll confirm the account is yours before acting, and we aim to answer within one month. You can also complain to the Information Commissioner's Office at <a href="https://ico.org.uk/make-a-complaint/">https://ico.org.uk/make-a-complaint/</a>.</p>
    {/* OWNER REVIEW (DB-07, E-01, apps 956091b1, server 22994c68): "Download My Data" wording, and its place in Settings (Account section, owner decision 12-18). */}
    <p>You can also download a copy of your data yourself, without asking us. In Settings, open the Account section and choose Download My Data. The app makes one zip file on your phone. It holds your account data as a JSON file (your profile, lists and items, trips, plans, bills and settlements, recipes, and the usage records linked to your account), the Smart Inbox items and their original files if you use Smart Inbox, and a README that says what each file is. Secrets and keyed reference hashes are left out. The zip is made on your phone and is sent nowhere unless you share it.</p>
    </>) : null}

    {showDraftPolicy ? draft(<>
    {/* DRAFT, NOT YET APPROVED */}
    <h2 id="children">Children</h2>
    <p>{appName} is for people aged 18 and over. It is not directed at children, and the Play target audience is 18+. We do not knowingly collect personal information from children. If you believe we have, email <Email /> and we will delete it.</p>
    </>) : null}

    {showDraftPolicy ? draft(<>
    {/* DRAFT, NOT YET APPROVED */}
    <h2 id="website">This website</h2>
    <p>This website stores a signed-in browser session in localStorage, under the key for this Supabase project, so an older session can be signed out. That storage is strictly necessary under PECR regulation 6(4), so we do not show a cookie banner. It sets no cookies. The same sign-out also clears a display name kept in localStorage (`clearlist.displayName`) and a pending invitation kept in sessionStorage (`clearlist.pendingInvite`). Nothing else on this website writes to the device. It doesn't use advertising, analytics or tracking tools. An invitation link's code is passed to the {appName} app on your device; the website doesn't redeem invitations or show list contents.</p>
    </>) : null}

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
      <li>Tap <strong>Delete Account</strong> a second time.</li>
      <li>Tap <strong>Continue with Google</strong> and choose the Google Account you sign in to {appName} with.</li>
    </ol>

    <h2 id="iphone">On iPhone</h2>
    <ol>
      <li>Open {appName}.</li>
      <li>On the Lists screen, tap <strong>Settings</strong> (the sliders button at the top).</li>
      <li>Under <strong>Account</strong>, tap <strong>Delete Account</strong>.</li>
      <li>Tap <strong>Delete Account</strong> a second time.</li>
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
    <p>We'll reply after checking the account is yours, and before deleting anything. Never send passwords, sign-in codes or receipt photos by email. Older email accounts from this website can be deleted the same way.</p>

    <h2 id="deleted">What is deleted</h2>
    <ul>
      <li>Your {appName} account and its link to your Apple ID or Google Account (for Apple, {appName}'s Sign in with Apple authorization is revoked), and every signed-in session.</li>
      <li>Your profile: display name and email address.</li>
      <li>Lists you own, shared or backed up, with their items, members, invitations and activity. Members of your shared lists lose access to them.</li>
      <li>Your memberships in other people's lists, your event replies, your activity entries, your alert settings and muted lists, and your devices' push tokens.</li>
      <li>Your usage records, including AI receipt scans and other counted calls, and your recipe-import records.</li>
      <li>Payment usernames you saved (Monzo, PayPal or Revolut).</li>
      <li>Plan votes you cast on shared trips.</li>
    </ul>

    <h2 id="kept">What is kept</h2>
    <ul>
      <li><strong>Items you added to other people's shared lists</strong> stay in those lists and pass to the list's owner, so the other members keep them. Your display name stays on them as plain text (“added by” or “ticked by”), and in the activity entries other members made that name you. They remain until the list's owner deletes them or their own account.</li>
      {showDraftPolicy ? draft(<>
    {/* DRAFT, NOT YET APPROVED */}
      <li><strong>A deletion receipt</strong> with no account ID, name or email: a one-way code made from the request, its status and the time. It is kept so a repeated request is confirmed safely, and can't be linked back to you. The database does not delete it on a timer, so a retry still matches after an arbitrarily long time offline. [DELETION RECEIPT PERIOD — owner to confirm if a maximum is wanted. The repo does not set one.]</li>
    </>) : null}
      <li><strong>Data on your devices:</strong> personal lists, receipts and history stay on your phone (and in iCloud or your Android backup) until you delete them or the app. Deleting your account doesn't erase them.</li>
      <li><strong>Data held by others:</strong> Anthropic may keep a receipt image for a limited time under its terms; Open Food Facts lookups were never linked to your account; Apple and Google keep their own records of your sign-in under their policies.</li>
      {showDraftPolicy ? draft(<>
    {/* DRAFT, NOT YET APPROVED */}
      <li>If our database host holds a backup or point-in-time recovery snapshot taken before your deletion, your data is removed from it when that snapshot expires. [SUPABASE BACKUP / PITR WINDOW — not stated in the repo. Owner to fill in the project's backup and point-in-time recovery window.]</li>
    </>) : null}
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
