/** A non-null, non-array object. */
export const isObject = (v: unknown): v is Record<string, unknown> => v !== null && typeof v === "object" && !Array.isArray(v);

/** The same value always gives the same text: keys sorted, nothing left out. Stored idempotency keys and approval hashes
 *  are made from this text, so it must not change. */
export function canonicalJson(v: unknown): string {
  if (Array.isArray(v)) return `[${v.map(canonicalJson).join(",")}]`;
  if (isObject(v)) return `{${Object.keys(v).sort().map((k) => `${JSON.stringify(k)}:${canonicalJson(v[k])}`).join(",")}}`;
  return JSON.stringify(v) ?? "null";
}

/** The SHA-256 of `text` (as UTF-8), lowercase hex. */
export async function sha256Hex(text: string): Promise<string> {
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(text));
  return Array.from(new Uint8Array(digest), (b) => b.toString(16).padStart(2, "0")).join("");
}

/** A model reply's JSON: at most [max] characters, a ```json fence stripped. Throws [message] when it isn't text or is too long, SyntaxError when it isn't JSON.
 *  The closing fence is cut with `endsWith` and `trimEnd`, the same as `/\s*```$/` (whose `\s` is `trimEnd`'s white space)
 *  but linear: the regex retried every run of white space in the reply (S2-18, P1-L10). */
export function modelJson(raw: unknown, max: number, message: string): unknown {
  if (typeof raw !== "string" || raw.length > max) throw new Error(message);
  const open = raw.trim().replace(/^```(?:json)?\s*/i, "");
  return JSON.parse(open.endsWith("```") ? open.slice(0, -3).trimEnd() : open);
}

/** Padded standard base64 that starts with [magic] ("/9j/" is a JPEG, "JVBERi0" a PDF). */
export const base64Of = (value: string, magic: string): boolean =>
  value.startsWith(magic) && value.length % 4 === 0 && /^[A-Za-z0-9+/]+={0,2}$/.test(value);

/** A real Gregorian YYYY-MM-DD as epoch days, else null. [minYear] rejects earlier years. */
export function epochDay(value: unknown, minYear = 0): number | null {
  if (typeof value !== "string" || !/^\d{4}-\d{2}-\d{2}$/.test(value) || Number(value.slice(0, 4)) < minYear) return null;
  const parsed = new Date(`${value}T00:00:00Z`);
  return Number.isFinite(parsed.getTime()) && parsed.toISOString().slice(0, 10) === value ? parsed.getTime() / 86_400_000 : null;
}
