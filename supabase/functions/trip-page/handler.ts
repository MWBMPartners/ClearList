import { readJson } from "../_shared/http.ts";
import { cleanText, cutCodePoints } from "../_shared/notice-text.ts";
import { instant, nodeDays, validZone } from "./days.ts";

/** The one service-role RPC the page reads; [hash] is the token's SHA-256, never the token. */
export interface TripPageStore {
  page(hash: string): Promise<unknown>;
}

export interface TripPageOptions {
  /** The TRIP_PAGES kill switch, read per request. */
  enabled: () => boolean;
  /** The Origins that get CORS headers. */
  origins: () => string[];
}

export interface PagePlan { day: string; start: string | null; end: string | null; minutes: number | null; name: string; place: string | null }
export interface PageNode { depth: number; name: string; emoji: string | null; place: string | null; tz: string | null; days: string[]; plans: PagePlan[] }
export interface Page { v: 1; nodes: PageNode[]; truncated: boolean }

const TOKEN = /^[A-Za-z0-9_-]{43}$/;
const MAX_BODY = 512;
const MAX_NODES = 50;
const MAX_PLANS = 1000;
const MAX_MINUTES = 10080;

const BASE_HEADERS: Record<string, string> = {
  "Content-Type": "application/json; charset=utf-8",
  "Cache-Control": "no-store",
  "X-Content-Type-Options": "nosniff",
  "Referrer-Policy": "no-referrer",
  "X-Robots-Tag": "noindex, nofollow",
  "Vary": "Origin",
};

/** SHA-256 of the token's UTF-8 bytes, as lowercase hex. */
export async function tokenHash(token: string): Promise<string> {
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(token));
  return Array.from(new Uint8Array(digest), b => b.toString(16).padStart(2, "0")).join("");
}

const record = (value: unknown): Record<string, unknown> | null =>
  value !== null && typeof value === "object" && !Array.isArray(value) ? value as Record<string, unknown> : null;

function text(value: unknown, max: number): string {
  return typeof value === "string" ? cutCodePoints(cleanText(value), max) : "";
}

const orNull = (value: string): string | null => value === "" ? null : value;

/** The page from the RPC's reply, built from known keys only; null when the reply isn't the expected shape. */
export function shapePage(raw: unknown): Page | null {
  const source = record(raw);
  if (source === null || !Array.isArray(source.nodes) || source.nodes.length === 0) return null;
  let truncated = source.truncated === true || source.nodes.length > MAX_NODES;
  const nodes: PageNode[] = [];
  const zones: Array<string | null> = [null, null, null, null];
  let plans = 0;
  for (const entry of source.nodes.slice(0, MAX_NODES)) {
    const node = record(entry);
    if (node === null) return null;
    const depth = node.depth;
    if (depth !== 1 && depth !== 2 && depth !== 3) return null;
    if (nodes.length === 0 && depth !== 1) return null;
    if (nodes.length > 0 && depth === 1) return null;
    const zone = validZone(node.tz) ? node.tz : zones[depth - 1] ?? zones[1] ?? null;
    zones[depth] = zone;
    const days = nodeDays(node.start, node.end, zone);
    const dayset = new Set(days);
    const kept: PagePlan[] = [];
    for (const item of Array.isArray(node.plans) ? node.plans : []) {
      const plan = record(item);
      if (plan === null || typeof plan.day !== "string" || !dayset.has(plan.day)) continue;
      const name = text(plan.name, 200);
      if (name === "") continue;
      if (plans >= MAX_PLANS) { truncated = true; break; }
      const start = instant(plan.start) === null ? null : plan.start as string;
      const end = start !== null && instant(plan.end) !== null ? plan.end as string : null;
      const minutes = start !== null && end === null && Number.isInteger(plan.minutes) &&
          (plan.minutes as number) >= 1 && (plan.minutes as number) <= MAX_MINUTES
        ? plan.minutes as number : null;
      kept.push({ day: plan.day, start, end, minutes, name, place: orNull(text(plan.place, 200)) });
      plans++;
    }
    nodes.push({
      depth,
      name: text(node.name, 200) || (depth === 1 ? "Untitled trip" : "Untitled stop"),
      emoji: orNull(text(node.emoji, 16)),
      place: orNull(text(node.place, 200)),
      tz: zone,
      days,
      plans: kept,
    });
  }
  return { v: 1, nodes, truncated };
}

/** trip-page: the anonymous, read-only trip page. See supabase/functions/trip-page/index.ts for the contract. */
export function createTripPageHandler(store: TripPageStore, options: TripPageOptions): (req: Request) => Promise<Response> {
  return async req => {
    const headers = new Headers(BASE_HEADERS);
    const origin = req.headers.get("Origin");
    if (origin !== null && options.origins().includes(origin)) {
      headers.set("Access-Control-Allow-Origin", origin);
      headers.set("Access-Control-Allow-Methods", "POST, OPTIONS");
      headers.set("Access-Control-Allow-Headers", "content-type");
      headers.set("Access-Control-Max-Age", "600");
    }
    const reply = (body: unknown, status: number, extra: Record<string, string> = {}) => {
      const out = new Headers(headers);
      for (const [k, v] of Object.entries(extra)) out.set(k, v);
      return new Response(JSON.stringify(body), { status, headers: out });
    };
    const notFound = () => reply({ code: "not_found" }, 404);

    if (!options.enabled()) return notFound();
    if (req.method === "OPTIONS") return new Response(null, { status: 204, headers });
    if (req.method !== "POST") return reply({ code: "method" }, 405);

    let token: unknown;
    try {
      token = record(await readJson(req, MAX_BODY))?.token;
    } catch {
      return notFound();
    }
    if (typeof token !== "string" || !TOKEN.test(token)) return notFound();

    let result: unknown;
    try {
      result = await store.page(await tokenHash(token));
    } catch (err) {
      console.error("trip-page: store failed", err instanceof Error ? err.name : "unknown");
      return reply({ code: "unavailable" }, 503, { "Retry-After": "30" });
    }
    const unavailable = (why: string, err?: unknown) => {
      console.error(`trip-page: ${why}`, err instanceof Error ? err.name : "unknown");
      return reply({ code: "unavailable" }, 503, { "Retry-After": "30" });
    };
    const body = record(result);
    if (body?.status === "not_found") return notFound();
    if (body?.status === "busy") {
      const n = body.retry_after;
      if (typeof n !== "number" || !Number.isInteger(n) || n < 1 || n > 3600) return unavailable("bad reply");
      return reply({ code: "busy", retryAfter: n }, 429, { "Retry-After": String(n) });
    }
    if (body?.status !== "ok") return unavailable("bad reply");
    try {
      const page = shapePage(body);
      return page === null ? unavailable("bad reply") : reply(page, 200);
    } catch (err) {
      return unavailable("bad reply", err);
    }
  };
}
