/**
 * join — legacy invite links: https://<project>.supabase.co/functions/v1/join?token=…
 *
 * The app now shares https://clearl1st.mwbm.io/join?token=… directly. This
 * endpoint only forwards old links to that page, which opens the native app.
 * It reads no secrets, database rows or request body. verify_jwt is disabled
 * because browsers open it without an Authorization header.
 */

const SITE_JOIN = "https://clearl1st.mwbm.io/join";
// Same bound the website enforces before handing a token to the app.
const TOKEN = /^[A-Za-z0-9_-]{1,200}$/;

Deno.serve((req: Request) => {
  const raw = new URL(req.url).searchParams.get("token") ?? "";
  const token = raw.trim();
  const target = new URL(SITE_JOIN);
  // trim() would hide a trailing newline, and `$` matches before one. A newline is not a token.
  if (!/[\r\n]/.test(raw) && TOKEN.test(token)) target.searchParams.set("token", token);
  return new Response(null, {
    status: 302,
    headers: { Location: target.href, "Cache-Control": "no-store", "Referrer-Policy": "no-referrer" },
  });
});
