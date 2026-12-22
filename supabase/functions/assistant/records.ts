// The records a question names, as the person may see them now (docs/clearlist-v2/SECURITY_PRIVACY.md, "Ask ClearList").
//
// The device chooses what to send and shows it first. For anything other people can reach, its words are only a request:
// the record is read again as the person (clearlist_assistant_look_up), and what goes to the model is written here from
// the database, for the items and the kinds of detail the device named and no others. So nothing the person wasn't shown is
// added, and nothing they can no longer see, or that isn't so, is sent as a shared list's content. What lives only on the
// device is taken as sent and marked as not shared.
//
// The lines are written the way iOS and Android `AskContext` write them: "Milk", or "Milk [due 2026-06-01; for Sam]", or
// "[starts 2026-06-01]" for the record's own details. SDK-free; never logs.

import type { ContextItem } from "../_shared/ai/contract.ts";
import { REQUEST_LIMITS } from "../_shared/ai/contract.ts";
import type { Bound } from "../_shared/ai/proposals.ts";
import { cleanText } from "../_shared/notice-text.ts";

/** One of the person's own RPCs: its result, or a throw with the database's `hint`. */
export type PersonRpc = (fn: string, args: Record<string, unknown>) => Promise<unknown>;

type Row = {
  name: string; done: boolean; due: string | null; for: string | null; day: string | null; time: string | null; note: string | null;
  price: number | null; cost_minor: number | null; currency: string | null; ref: string | null; at: string | null;
};
export type Found = {
  title: string; revision: string;
  /** The person's own list that nobody else can reach: a backup of what is on their device. */
  personal: boolean;
  /** Its list is one the person chose for this question. */
  picked: boolean;
  starts?: string | null; ends?: string | null; place?: string | null;
  items: Row[];
};

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
export const isUuid = (v: unknown): v is string => typeof v === "string" && UUID.test(v);
/** What the server has records of. A recipe and a capture are only ever the device's here. */
const ON_SERVER: ReadonlySet<string> = new Set(["list", "item", "project", "group", "trip", "person"]);

// ---------------------------------------------------------------- lines

type Line = { name: string; kinds: ReadonlySet<string> };
/** A line's item name ("" for the record's own details) and the kinds of detail it carries. */
export function readLine(line: string): Line {
  const open = line.indexOf("["), name = (open < 0 ? line : line.slice(0, open)).trim();
  const details = open < 0 || !line.endsWith("]") ? "" : line.slice(open + 1, -1);
  return { name, kinds: new Set(details.split(";").map((d) => d.trim().split(" ", 1)[0]).filter((k) => k !== "")) };
}

const value = (text: string, max: number) => Array.from(cleanText(text).replaceAll("[", "(").replaceAll("]", ")").replaceAll(";", ",")).slice(0, max).join("").trim();

/** An amount as decimal text: "3.50", "12.00 GBP". */
function amount(r: Row): string | null {
  if (r.cost_minor !== null && r.currency !== null) {
    const digits = new Intl.NumberFormat("en", { style: "currency", currency: r.currency }).resolvedOptions().maximumFractionDigits ?? 2;
    const minor = String(r.cost_minor).padStart(digits + 1, "0");
    return `${digits === 0 ? minor : `${minor.slice(0, -digits)}.${minor.slice(-digits)}`} ${r.currency}`;
  }
  return r.price === null ? null : r.price.toFixed(2);
}

const details = (r: Row): [string, string | null][] => [
  ["done", r.done ? "" : null], ["due", r.due], ["for", r.for && value(r.for, 60)], ["day", r.day], ["time", r.time],
  ["ref", r.ref && value(r.ref, 60)], ["price", amount(r)], ["at", r.at && value(r.at, 100)], ["note", r.note && value(r.note, 120)],
];

/** The details of `kinds` that there are, while the line has room. */
function write(name: string, all: [string, string | null][], kinds: ReadonlySet<string>): string | null {
  const line = (shown: string[]) => [name, ...(shown.length > 0 ? [`[${shown.join("; ")}]`] : [])].filter((s) => s !== "").join(" ");
  const shown: string[] = [];
  for (const [kind, text] of all) {
    if (text === null || !kinds.has(kind)) continue;
    const next = [...shown, text === "" ? kind : `${kind} ${text}`];
    if (line(next).length <= REQUEST_LIMITS.line) shown.splice(0, shown.length, ...next);
  }
  return line(shown) || null;
}

/** `sent`'s lines as the database has them now. A line whose item has gone, or was renamed, is left out. */
export function currentLines(sent: ContextItem, found: Found): string[] {
  const left = [...found.items];
  return sent.lines.map((line) => {
    const { name, kinds } = readLine(line);
    if (sent.type === "item") return found.items[0] ? write("", details(found.items[0]), kinds) : null;
    if (name === "") return write("", [["starts", found.starts ?? null], ["ends", found.ends ?? null], ["place", found.place ? value(found.place, 100) : null]], kinds);
    // Two items of one name take a line each, in the list's order.
    const at = left.findIndex((i) => i.name === name);
    return at < 0 ? null : write(name, details(left.splice(at, 1)[0]), kinds);
  }).filter((l) => l !== null);
}

// ---------------------------------------------------------------- looking up

export async function lookUp(rpc: PersonRpc, records: readonly Pick<ContextItem, "type" | "id">[], names: readonly string[][], picked: readonly string[], zone: string): Promise<(Found | null)[]> {
  const asked = records.map((r, i) => ({ r, i })).filter(({ r }) => ON_SERVER.has(r.type) && isUuid(r.id));
  const out: (Found | null)[] = records.map(() => null);
  if (asked.length === 0) return out;
  const found = await rpc("clearlist_assistant_look_up", { p_records: asked.map(({ r, i }) => ({ type: r.type, id: r.id, names: names[i] ?? [] })), p_picked: picked, p_zone: zone });
  if (!Array.isArray(found) || found.length !== asked.length) throw new Error("Invalid look up");
  asked.forEach(({ i }, n) => { out[i] = found[n] as Found | null; });
  return out;
}

/** Whether other people can reach it. */
const shared = (f: Found | null): f is Found => f !== null && !f.personal;

/** The context as the person may send it now, or why not. `not_found` is one answer for a shared record that isn't theirs,
 *  was taken away, was deleted or never existed. A record sent as private that the server knows nothing of stays private:
 *  that says nothing about whether it exists for somebody else, and nothing on the server is read or changed for it. */
export async function resolve(rpc: PersonRpc, context: readonly ContextItem[], picked: readonly string[], zone: string): Promise<{ ok: true; context: ContextItem[] } | { ok: false; error: "not_found" | "list_not_picked" }> {
  const found = await lookUp(rpc, context, context.map((c) => c.lines.map((l) => readLine(l).name).filter((n) => n !== "")), picked, zone);
  const out: ContextItem[] = [];
  for (const [i, c] of context.entries()) {
    const f = found[i];
    if (!shared(f)) {
      if (c.shared) return { ok: false, error: "not_found" };
      out.push(c);
    } else if (!f.picked) return { ok: false, error: "list_not_picked" };
    else out.push({ ...c, shared: true, revision: f.revision, title: Array.from(cleanText(f.title)).slice(0, 100).join("").trim() || "Untitled", lines: currentLines(c, f) });
  }
  return { ok: true, context: out };
}

/** What the records a proposal names are now: null when a shared one can't be seen. */
export async function current(rpc: PersonRpc, bounds: readonly Bound[], zone: string): Promise<(Bound | null)[]> {
  const found = await lookUp(rpc, bounds, [], [], zone);
  return bounds.map((b, i) => {
    const f = found[i];
    return shared(f) ? { ...b, shared: true, revision: f.revision } : b.shared ? null : b;
  });
}

/** The names to placeholder that are really there: only 20 are looked for (pii/detect.ts), so the rest are dropped here. A
 *  name counts when any word of it does. Null when more than 20 are: then the question can't be sent safely. */
export function namesIn(names: readonly string[], context: readonly ContextItem[], other: readonly string[]): string[] | null {
  const assigned = context.flatMap((c) => c.lines).flatMap((l) => [...l.matchAll(/[[;] ?for ([^;\]]+)/g)].map((m) => m[1].trim()));
  const text = [...other, ...context.flatMap((c) => [c.title, ...c.lines])].join("\n").normalize("NFKC").toLowerCase();
  const there = [...new Set([...names, ...assigned])].filter((n) => n.normalize("NFKC").toLowerCase().split(/[\s@.,'’-]+/u).some((w) => w.length > 1 && text.includes(w)));
  return there.length > 20 ? null : there;
}
