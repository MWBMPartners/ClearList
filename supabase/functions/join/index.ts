/**
 * join — Supabase Edge Function (public invite landing page)
 * ==========================================================
 * Makes ClearList shared-list invites tappable in iMessage / WhatsApp / any
 * channel that only linkifies https.
 *
 *   Invite link shared by the app:
 *     https://<project>.supabase.co/functions/v1/join?token=<token>
 *
 *   Tapping it (in Messages etc.) opens this page in the browser, which:
 *     1. Calls preview_invite(token) (service role) to show the list name.
 *     2. Offers an "Open in ClearList" button → clearlist://joinList?token=…
 *        which launches the app; ContentView redeems the token (accept_invite,
 *        which needs the recipient's auth context — so the actual join must
 *        happen in-app, not here).
 *     3. Falls back to the App Store if the app isn't installed.
 *
 * verify_jwt is DISABLED for this function: it is opened by a browser with no
 * Authorization header. It is read-only and only ever reveals what the holder
 * of the token (the invite secret itself) is already entitled to see; all
 * user-supplied strings are HTML-escaped.
 */

import { createClient } from "https://esm.sh/@supabase/supabase-js@2";

const SUPABASE_URL = Deno.env.get("SUPABASE_URL") ?? "";
const SERVICE_KEY  = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") ?? "";

// TODO: replace with the real App Store id once ClearList is published.
const APP_STORE_URL = "https://apps.apple.com/app/clearlist/id000000000";
const WEB_ORIGIN = "https://clearl1st.mwbm.io";

const CORS: Record<string, string> = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, content-type, apikey",
  "Access-Control-Allow-Methods": "GET, OPTIONS",
};

function esc(s: string): string {
  return s
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;")
    .replace(/'/g, "&#39;");
}

function html(title: string, inner: string, status = 200, extraHead = ""): Response {
  const doc = `<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">
<meta name="color-scheme" content="light dark">
<title>${esc(title)}</title>
${extraHead}
<style>
  :root { --accent:#34C759; }
  * { box-sizing:border-box; -webkit-tap-highlight-color:transparent; }
  body {
    margin:0; min-height:100vh; display:flex; align-items:center; justify-content:center;
    font:-apple-system,BlinkMacSystemFont,"SF Pro Text","Segoe UI",Roboto,sans-serif;
    background:linear-gradient(160deg,#e8fff1 0%,#eef3ff 60%,#f6f0ff 100%);
    color:#1c1c1e; padding:24px;
  }
  @media (prefers-color-scheme: dark) {
    body { background:linear-gradient(160deg,#06140c 0%,#0a0f1c 60%,#120a1c 100%); color:#f2f2f7; }
    .card { background:rgba(28,28,30,.72) !important; }
    .sub { color:#aeaeb2 !important; }
  }
  .card {
    width:100%; max-width:380px; background:rgba(255,255,255,.72);
    backdrop-filter:saturate(180%) blur(20px); -webkit-backdrop-filter:saturate(180%) blur(20px);
    border:1px solid rgba(255,255,255,.5); border-radius:28px; padding:36px 28px;
    text-align:center; box-shadow:0 20px 60px rgba(0,0,0,.12);
  }
  .emoji { font-size:64px; line-height:1; margin-bottom:8px; }
  h1 { font-size:24px; font-weight:700; margin:8px 0 4px; }
  .sub { font-size:15px; color:#636366; margin:0 0 24px; line-height:1.4; }
  .btn {
    display:block; width:100%; padding:16px; border-radius:16px; border:none;
    font-size:17px; font-weight:600; text-decoration:none; cursor:pointer;
    background:var(--accent); color:#fff; margin-bottom:12px;
  }
  .btn:active { opacity:.85; }
  .btn.secondary { background:transparent; color:inherit; border:1px solid rgba(120,120,128,.35); }
  .ghost { font-size:14px; color:#636366; text-decoration:none; }
  .pill { display:inline-block; font-size:13px; font-weight:600; padding:4px 12px;
          border-radius:999px; background:rgba(52,199,89,.15); color:#1f9d4d; margin-bottom:16px; }
</style>
</head>
<body><div class="card">${inner}</div></body>
</html>`;
  return new Response(doc, {
    status,
    headers: {
      "Content-Type": "text/html; charset=utf-8",
      "Cache-Control": "no-store",
      ...CORS,
    },
  });
}

function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json; charset=utf-8", "Cache-Control": "no-store", ...CORS },
  });
}

function errorPage(message: string, status: number): Response {
  return html(
    "ClearList invite",
    `<div class="emoji">🔗</div>
     <h1>Invite unavailable</h1>
     <p class="sub">${esc(message)}</p>
     <a class="ghost" href="${APP_STORE_URL}">Get ClearList</a>`,
    status,
  );
}

Deno.serve(async (req: Request) => {
  if (req.method === "OPTIONS") {
    return new Response(null, { status: 204, headers: CORS });
  }

  const url = new URL(req.url);
  const token = (url.searchParams.get("token") ?? "").trim();
  const wantsJSON = url.searchParams.get("format") === "json"
    || (req.headers.get("accept") ?? "").includes("application/json");

  if (!token) {
    if (wantsJSON) return json({ error: "This invite link is missing its code." }, 400);
    return errorPage("This invite link is missing its code.", 400);
  }

  let preview: Record<string, unknown> | null = null;
  try {
    const supabase = createClient(SUPABASE_URL, SERVICE_KEY, { auth: { persistSession: false } });
    const { data, error } = await supabase.rpc("preview_invite", { p_token: token });
    if (error) throw error;
    preview = data as Record<string, unknown> | null;
  } catch (_err) {
    if (wantsJSON) return json({ error: "We couldn't load this invite. Please try again." }, 502);
    return errorPage("We couldn't load this invite. Please try again.", 502);
  }

  if (!preview || typeof preview.error === "string") {
    const message = (preview?.error as string) ?? "This invite link is invalid or has expired.";
    if (wantsJSON) return json({ error: message }, 410);
    return errorPage(message, 410);
  }

  if (wantsJSON) return json(preview);

  const deepLink = `clearlist://joinList?token=${encodeURIComponent(token)}`;
  const webLink = `${WEB_ORIGIN}/join?token=${encodeURIComponent(token)}`;
  const listName = esc(String(preview.list_name ?? "a list"));
  const emoji    = esc(String(preview.list_emoji ?? "📝"));
  const inviter  = esc(String(preview.inviter_name ?? "Someone"));
  const count    = Number(preview.item_count ?? 0);
  const canEdit  = preview.role !== "viewer";

  const itemsLine = count > 0
    ? `${count} item${count === 1 ? "" : "s"} · you can ${canEdit ? "add &amp; check off items" : "view"}`
    : `You can ${canEdit ? "add &amp; check off items" : "view this list"}`;

  const og = `<meta property="og:title" content="Join ${listName} on ClearList">
<meta property="og:description" content="${inviter} invited you to a shared list.">`;

  return html(
    `Join ${listName}`,
    `<div class="emoji">${emoji}</div>
     <div class="pill">Shared list invite</div>
     <h1>${listName}</h1>
     <p class="sub"><strong>${inviter}</strong> invited you.<br>${itemsLine}.</p>
     <a class="btn" href="${deepLink}">Open in ClearList</a>
     <a class="btn secondary" href="${esc(webLink)}">Continue in the browser</a>
     <a class="ghost" href="${APP_STORE_URL}">Don't have the app? Get ClearList</a>`,
    200,
    og,
  );
});
