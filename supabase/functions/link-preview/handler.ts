import { BodyError, json, postHandler, readJson, error as jsonError } from "../_shared/http.ts";
import { authenticate, jwtUser, type ServiceClient } from "../_shared/auth.ts";
import { displayHost, normalizeLink } from "./address.ts";
import { FetchError, safeFetch, type Net } from "./fetch.ts";
import { iconFits } from "./icon.ts";
import { parsePreview, type Price } from "./parse.ts";

/** clearlist_reserve_link_preview result (see 20261107120000_item_links). */
export interface Reservation {
  allowed: boolean;
  reason: "rate_limited" | "account_unavailable" | null;
  retry_after: number | null;
}

// Structural dependency boundary, as in parse-receipt: tests run the handler without SDK imports.
export interface LinkPreviewStore {
  user(jwt: string): Promise<{ id: string } | null>;
  reserve(userID: string): Promise<Reservation>;
}

function reservation(value: unknown): Reservation {
  const q = (value !== null && typeof value === "object" ? value : {}) as Record<string, unknown>;
  if (q.allowed === true) return { allowed: true, reason: null, retry_after: null };
  const reason = q.reason === "rate_limited" || q.reason === "account_unavailable" ? q.reason : null;
  if (q.allowed !== false || !reason) throw new Error("Invalid link preview reservation");
  const retry = typeof q.retry_after === "number" && Number.isSafeInteger(q.retry_after) && q.retry_after > 0 ? q.retry_after : null;
  if (reason === "rate_limited" && retry === null) throw new Error("Invalid link preview reservation");
  return { allowed: false, reason, retry_after: retry };
}

export function supabaseLinkPreviewStore(client: ServiceClient): LinkPreviewStore {
  return {
    user: jwt => jwtUser(client, jwt),
    async reserve(userID) {
      const { data, error } = await client.rpc("clearlist_reserve_link_preview", { p_user: userID });
      if (error) throw new Error("Link preview reservation failed");
      return reservation(data);
    },
  };
}

export const DEFAULT_CONFIG = {
  deadlineMs: 8000, maxRedirects: 5, maxPageBytes: 5 * 1024 * 1024, maxIconBytes: 32 * 1024, iconBudgetMs: 2000,
};
export type LinkPreviewConfig = typeof DEFAULT_CONFIG;

const LANGUAGE = /^[A-Za-z]{2,3}(-[A-Za-z0-9]{1,8}){0,4}$/;
const DEFAULT_LANGUAGE = "en-GB";
const ICON_MIN_REMAINING_MS = 1500;

const fail = (status: number, code: string, message: string, extra: Record<string, unknown> = {}) =>
  json({ error: message, code, ...extra }, status);

const FETCH_ERRORS: Record<string, [number, string]> = {
  fetch_failed: [502, "Couldn't open that link."],
  timeout: [504, "That page took too long to answer."],
  not_html: [422, "That link isn't a web page."],
  too_large: [422, "That page is too large to preview."],
};

/** The favicon's MIME type from its first bytes, or null (SVG and anything unknown are skipped). */
export function sniffIcon(b: Uint8Array): string | null {
  const at = (i: number, ...v: number[]) => v.every((x, j) => b[i + j] === x);
  if (at(0, 0x89, 0x50, 0x4e, 0x47)) return "image/png";
  if (at(0, 0x00, 0x00, 0x01, 0x00)) return "image/x-icon";
  if (at(0, 0x47, 0x49, 0x46, 0x38)) return "image/gif";
  if (at(0, 0xff, 0xd8, 0xff)) return "image/jpeg";
  if (at(0, 0x52, 0x49, 0x46, 0x46) && at(8, 0x57, 0x45, 0x42, 0x50)) return "image/webp";
  return null;
}

function base64(bytes: Uint8Array): string {
  let s = "";
  for (let i = 0; i < bytes.length; i += 8192) s += String.fromCharCode(...bytes.subarray(i, i + 8192));
  return btoa(s);
}

function decodePage(body: Uint8Array, contentType: string | null): string {
  const label = /charset\s*=\s*"?([^\s;"]+)/i.exec(contentType ?? "")?.[1];
  if (label) {
    try { return new TextDecoder(label).decode(body); } catch { /* unknown label: fall through */ }
  }
  try { return new TextDecoder("utf-8", { fatal: true }).decode(body); } catch { return new TextDecoder("windows-1252").decode(body); }
}

export function createLinkPreviewHandler(store: LinkPreviewStore, net: Net, config: LinkPreviewConfig = DEFAULT_CONFIG) {
  return postHandler(async req => {
    const user = await authenticate(req, jwt => store.user(jwt));
    if (user instanceof Response) return user;

    // Validate before reserving: a bad link costs nothing and touches no network.
    let body: unknown;
    try {
      body = await readJson(req, 4096);
    } catch (error) {
      if (error instanceof BodyError) {
        return error.tooLarge ? fail(413, "body_too_large", error.message) : fail(400, "invalid_body", error.message);
      }
      return fail(400, "invalid_body", "Could not read link preview request");
    }
    if (body === null || typeof body !== "object" || Array.isArray(body) || typeof (body as Record<string, unknown>).url !== "string") {
      return fail(400, "invalid_body", "Expected { url }");
    }
    const { url, language: requested } = body as { url: string; language?: unknown };
    const link = normalizeLink(url, false);
    if (!link) return fail(422, "invalid_url", "That isn't a link we can preview.");
    const language = typeof requested === "string" && LANGUAGE.test(requested) ? requested : DEFAULT_LANGUAGE;

    let q: Reservation;
    try {
      q = await store.reserve(user.id);
    } catch {
      console.error("Link preview reservation failed");
      return jsonError(500, "Could not check rate limit");
    }
    if (!q.allowed) {
      if (q.reason === "account_unavailable") return fail(403, "account_unavailable", "Account unavailable");
      const res = fail(429, "rate_limited", "Too many link previews. Please try again later.", { retryAfter: q.retry_after });
      if (q.retry_after !== null) res.headers.set("Retry-After", String(q.retry_after));
      return res;
    }

    const started = Date.now();
    const signal = AbortSignal.timeout(config.deadlineMs);
    const options = { language, maxRedirects: config.maxRedirects, signal };
    try {
      const page = await safeFetch(net, link, { ...options, kind: "html", maxBytes: config.maxPageBytes });
      const preview = parsePreview(decodePage(page.body, page.contentType), page.finalURL);
      if (!preview.title && !preview.imageURL && !preview.price) return fail(422, "no_preview", "Nothing to preview on that page.");
      const title = preview.title ?? displayHost(page.finalURL) ?? "";

      let icon: { mimeType: string; base64: string } | undefined;
      const remaining = config.deadlineMs - (Date.now() - started);
      if (remaining >= ICON_MIN_REMAINING_MS) {
        const budget = AbortSignal.any([signal, AbortSignal.timeout(Math.min(config.iconBudgetMs, remaining - 500))]);
        const first = preview.iconCandidates[0];
        const ico = preview.iconCandidates[preview.iconCandidates.length - 1];
        for (const candidate of first === ico ? [first] : [first, ico]) {
          if (!candidate) continue;
          try {
            const res = await safeFetch(net, candidate, { ...options, signal: budget, kind: "image", maxBytes: config.maxIconBytes });
            const mimeType = sniffIcon(res.body);
            if (mimeType && iconFits(res.body, mimeType)) { icon = { mimeType, base64: base64(res.body) }; break; }
          } catch { /* no icon is fine */ }
        }
      }

      const out: { title: string; imageURL?: string; price?: Price; icon?: { mimeType: string; base64: string } } = { title };
      if (preview.imageURL) out.imageURL = preview.imageURL;
      if (preview.price) out.price = preview.price;
      if (icon) out.icon = icon;
      return json(out);
    } catch (error) {
      if (error instanceof FetchError) {
        console.error(`Link preview failed: ${error.code}`);
        const [status, message] = FETCH_ERRORS[error.code];
        return fail(status, error.code, message);
      }
      if (signal.aborted) return fail(504, "timeout", FETCH_ERRORS.timeout[1]);
      throw error;
    }
  });
}
