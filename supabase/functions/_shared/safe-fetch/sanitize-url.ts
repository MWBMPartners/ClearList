// Strips a user-shared link before the server fetches it (GDPR 3P-01): the fragment and the tracking or token
// parameters go, so an e-mail address, newsletter id or login token in it never reaches the site from our address.
// Same rules and vectors as the apps (supabase/tests/url-sanitize-vectors.json; iOS InboxURLSanitizer, Android
// InboxUrlSanitizer). Only the outgoing request is stripped; the stored or displayed link stays as the person shared it.

const WEB = /^https?:\/\//i;
const EXACT = new Set(["email", "e", "token", "access_token", "auth", "session", "sid", "key", "code", "password", "reset"]);
const TRACKING = new Set(["fbclid", "gclid", "dclid", "msclkid", "mc_eid", "mc_cid", "_hsenc", "_hsmi", "igshid", "yclid", "ref_src"]);

/** The parameter name with %XX of ASCII decoded, lower-cased. */
function nameOf(param: string): string {
  const eq = param.indexOf("=");
  const raw = eq < 0 ? param : param.slice(0, eq);
  return raw.replace(/%([0-9a-fA-F]{2})/g, (m, h) => {
    const code = parseInt(h, 16);
    return code < 128 ? String.fromCharCode(code) : m;
  }).toLowerCase();
}

const isStripped = (name: string) => name.startsWith("utm_") || TRACKING.has(name) || EXACT.has(name);

/** [link] without its fragment and tracking/token parameters; anything that is not an http(s) link is returned unchanged. */
export function sanitizeFetchUrl(link: string): string {
  if (!WEB.test(link)) return link;
  const hash = link.indexOf("#");
  const noFragment = hash < 0 ? link : link.slice(0, hash);
  const q = noFragment.indexOf("?");
  if (q < 0) return noFragment;
  const kept = noFragment.slice(q + 1).split("&").filter(p => p !== "" && !isStripped(nameOf(p)));
  return noFragment.slice(0, q) + (kept.length ? "?" + kept.join("&") : "");
}
