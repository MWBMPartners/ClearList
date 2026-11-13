/** The Frankfurter (ECB reference rates) call and its parser. No SDK imports. */

export const FRANKFURTER_URL = "https://api.frankfurter.dev/v1/latest";
/** The most upstream body read (bytes). */
export const MAX_BODY = 64 * 1024;

export interface Latest {
  /** YYYY-MM-DD, the ECB's publication date (a working day). */
  date: string;
  /** Currency code -> decimal string against the euro, "EUR" included as "1". */
  rates: Record<string, string>;
}

/** Why the upstream gave nothing: `quota` is its 429 (with Retry-After seconds, or null), `failed` is anything else. */
export class FxError extends Error {
  kind: "quota" | "failed";
  retryAfter: number | null;
  constructor(kind: "quota" | "failed", retryAfter: number | null = null) {
    super(`Frankfurter ${kind}`);
    this.kind = kind;
    this.retryAfter = retryAfter;
  }
}

const DATE = /^(\d{4})-(\d{2})-(\d{2})$/;
const CODE = /^[A-Z]{3}$/;

/** A real calendar date from 1999-01-04 to [now]'s UTC date + 1 day. */
function validDate(value: unknown, now: number): value is string {
  if (typeof value !== "string") return false;
  const m = DATE.exec(value);
  if (!m) return false;
  const t = Date.UTC(+m[1], +m[2] - 1, +m[3]);
  if (new Date(t).toISOString().slice(0, 10) !== value) return false;
  return value >= "1999-01-04" && t <= now - (now % 86400000) + 86400000;
}

/** The most a rate is written as: the apps' pattern allows nine whole digits (design §2.5). */
const MAX_RATE = "999999999.999999";
/** The fewest valid rates a reply must carry (the ECB publishes about 30). */
const MIN_RATES = 10;

/**
 * v with at most six decimals, trailing zeros (and a trailing dot) removed. A v just under 10⁹ that rounds up to
 * 1000000000 is written as [MAX_RATE] instead, so every rate fits the apps' `^[0-9]{1,9}(\.[0-9]{1,6})?$`.
 */
const decimal = (v: number) => {
  const fixed = v.toFixed(6);
  return (Number(fixed) >= 1e9 ? MAX_RATE : fixed).replace(/0+$/, "").replace(/\.$/, "");
};

/**
 * The ECB-shaped reply, or null for anything else. Entries that fail are dropped; fewer than [MIN_RATES] valid ones
 * left (EUR not counted) is a failure, so a reply whose rates changed shape never replaces the last good ones.
 */
export function parseLatest(body: unknown, now: number): Latest | null {
  if (body === null || typeof body !== "object" || Array.isArray(body)) return null;
  const b = body as Record<string, unknown>;
  if (b.base !== "EUR" || !validDate(b.date, now)) return null;
  const raw = b.rates;
  if (raw === null || typeof raw !== "object" || Array.isArray(raw)) return null;
  const rates: Record<string, string> = {};
  for (const [code, v] of Object.entries(raw as Record<string, unknown>)) {
    if (!CODE.test(code) || code === "EUR") continue;
    if (typeof v !== "number" || !Number.isFinite(v) || v < 1e-6 || v >= 1e9) continue;
    const text = decimal(v);
    if (text === "0" || text === "") continue;
    rates[code] = text;
  }
  if (Object.keys(rates).length < MIN_RATES) return null;
  rates.EUR = "1";
  return { date: b.date, rates };
}

/** Reads at most [MAX_BODY] bytes of [res]; null when it is larger. */
async function readCapped(res: Response): Promise<string | null> {
  if (!res.body) return "";
  const reader = res.body.getReader();
  const chunks: Uint8Array[] = [];
  let bytes = 0;
  while (true) {
    const chunk = await reader.read();
    if (chunk.done) break;
    bytes += chunk.value.byteLength;
    if (bytes > MAX_BODY) { await reader.cancel().catch(() => {}); return null; }
    chunks.push(chunk.value);
  }
  const all = new Uint8Array(bytes);
  let at = 0;
  for (const c of chunks) { all.set(c, at); at += c.byteLength; }
  return new TextDecoder().decode(all);
}

/** Fetches and parses the latest rates. Throws FxError. Logs carry no values. */
export async function fetchLatest(fetcher: typeof fetch, now: number, signal: AbortSignal): Promise<Latest> {
  let res: Response;
  try {
    res = await fetcher(FRANKFURTER_URL, { headers: { Accept: "application/json" }, redirect: "error", signal });
  } catch {
    console.error(`FX upstream failed: ${signal.aborted ? "timeout" : "network"}`);
    throw new FxError("failed");
  }
  if (res.status === 429) {
    const n = Number(res.headers.get("Retry-After"));
    await res.body?.cancel().catch(() => {});
    console.error("FX upstream failed: http 429");
    throw new FxError("quota", Number.isFinite(n) && n > 0 ? n : null);
  }
  if (!res.ok) {
    await res.body?.cancel().catch(() => {});
    console.error(`FX upstream failed: http ${res.status}`);
    throw new FxError("failed");
  }
  let latest: Latest | null = null;
  try {
    const text = await readCapped(res);
    latest = text === null ? null : parseLatest(JSON.parse(text), now);
  } catch {
    latest = null;
    if (signal.aborted) { console.error("FX upstream failed: timeout"); throw new FxError("failed"); }
  }
  if (!latest) {
    console.error("FX upstream failed: invalid");
    throw new FxError("failed");
  }
  return latest;
}
