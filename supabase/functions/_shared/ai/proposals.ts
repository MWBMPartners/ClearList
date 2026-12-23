// Action proposals (docs/clearlist-v2/BRIEF.md §4.3): what a model may suggest, checked against one table, and the approval
// that lets the app act on it. A model never acts. It names an action from KINDS, a target by the short label the server
// gave it ("L1"), and that action's own fields; anything else (an unknown action, an extra field such as owner, role,
// approved or success, a label the server didn't hand out, a value over its bound) rejects the proposal. The server, not
// the model, says whose data the target is, what the risk is and whether a person must approve.
//
// An approval is bound to one person, to the step it was shown as (the request, and the proposal's place in its answer) and
// to the exact proposal: its action, its target's id and revision, and every field. Change any of them and it no longer
// fits, so the person is asked again. The step is also what idempotencyKey is made from, so one approval has one key: it
// can't be sent again as another request. Whoever carries the action out builds the
// proposal from the target's revision as it stands then, and still checks the person's access and the command's own rules.
// Pure TypeScript: no network, no logs, and the time is an argument.

import { epochDay, isObject } from "../json.ts";
import { cleanText } from "../notice-text.ts";
import { restore, type PiiMap } from "../pii/tokenise.ts";
import { unsafe } from "../../trip-ai/sanitize.ts";

export const PROPOSALS_VERSION = 1;
export const MAX_PROPOSALS = 8;

// ---------------------------------------------------------------- targets

export const TARGET_TYPES = ["list", "item", "project", "group", "trip", "recipe", "person", "capture"] as const;
export type TargetType = (typeof TARGET_TYPES)[number];
/** How a reply names the person's own words: the title of the document that holds them (purposes.ts `command`). It is a source like
 *  a label, but not a record the app could show, so it is never passed on. */
export const REQUEST_LABEL = "Request";
/** Something the request is allowed to name. `revision` is what the server or the device read it at. */
export type Target = { ref: string; type: TargetType; id: string; revision: string; shared: boolean };
export type Bound = Pick<Target, "type" | "id" | "revision" | "shared">;

// ---------------------------------------------------------------- the allowlist

type Field =
  | { is: "text"; max: number; optional?: true }
  | { is: "lines"; count: number; max: number; optional?: true }
  | { is: "choice"; of: readonly string[] }
  | { is: "day" | "time"; optional?: true }
  | { is: "ref"; to: readonly TargetType[]; optional?: true };
type Kind = { target: readonly TargetType[] | null; reads?: true; fields: Readonly<Record<string, Field>> };

const TITLE = { is: "text", max: 120 } as const, LINE = 200;

/** Every action a proposal can name. `target: null` makes something new. */
export const KINDS = {
  "summary.read": { target: ["list", "project", "group", "trip"], reads: true, fields: {} },
  "list.create": { target: null, fields: { title: TITLE, items: { is: "lines", count: 50, max: LINE, optional: true } } },
  "project.create": { target: null, fields: { title: TITLE, note: { is: "text", max: 500, optional: true } } },
  "item.add": { target: ["list"], fields: { items: { is: "lines", count: 50, max: LINE } } },
  "item.mark": { target: ["item"], fields: { state: { is: "choice", of: ["done", "not_done"] } } },
  "reminder.propose": { target: ["item", "list", "project", "trip"], fields: { title: TITLE, day: { is: "day" }, time: { is: "time", optional: true } } },
  "trip.change": { target: ["trip"], fields: { field: { is: "choice", of: ["title", "destination", "start_day", "end_day", "note"] }, value: { is: "text", max: 500 } } },
  "recipe.propose": { target: null, fields: { title: TITLE, ingredients: { is: "lines", count: 60, max: LINE }, steps: { is: "lines", count: 40, max: 600 } } },
  "meal_plan.propose": { target: null, fields: { title: TITLE, day: { is: "day" }, meal: { is: "choice", of: ["breakfast", "lunch", "dinner", "snack"] }, recipe: { is: "ref", to: ["recipe"], optional: true } } },
  "assignment.propose": { target: ["item"], fields: { assignee: { is: "ref", to: ["person"] } } },
  /** A dinner for guests, to fill in Review Project on the device. `budget` and `guests` are as the person said them. */
  "dinner.propose": { target: null, fields: { title: TITLE, day: { is: "day", optional: true }, time: { is: "time", optional: true }, guests: { is: "text", max: 10, optional: true },
    budget: { is: "text", max: 20, optional: true }, menu: { is: "lines", count: 12, max: LINE }, shopping: { is: "lines", count: 50, max: LINE, optional: true },
    preparation: { is: "lines", count: 30, max: LINE, optional: true } } },
  "filing.propose": { target: ["capture"], fields: { destination: { is: "ref", to: ["list", "project", "trip"] } } },
} as const satisfies Readonly<Record<string, Kind>>;
export type Action = keyof typeof KINDS;

type Schema = Record<string, unknown>;
const STR: Schema = { type: "string" }, STRS: Schema = { type: "array", items: STR };
const shape = (properties: Record<string, Schema>): Schema => ({ type: "object", additionalProperties: false, required: Object.keys(properties), properties });
const ALL_KINDS: [string, Kind][] = Object.entries(KINDS);

/** One proposal as the model writes it: one shape for every action, its fields by name. With a branch for each action the
 *  provider refused every request ("The compiled grammar is too large", 23 December 2026), so an action's own fields are in the
 *  prompt (ACTION_LINES) and `readProposals` holds them to the table. A new action adds a line and no size. */
export const PROPOSAL_SCHEMA: Schema = shape({
  action: { type: "string", enum: ALL_KINDS.map(([action]) => action) }, target: STR,
  values: { type: "array", items: shape({ name: { type: "string", enum: [...new Set(ALL_KINDS.flatMap(([, k]) => Object.keys(k.fields)))] }, value: STRS }) }, sources: STRS,
});

const anyOf = (words: readonly string[]) => words.length < 2 ? words.join() : `${words.slice(0, -1).join(", ")} or ${words.at(-1)}`;
const about = (f: Field): string => [
  f.is === "lines" ? `several, up to ${f.count}` : f.is === "choice" ? anyOf(f.of) : f.is === "ref" ? `label of a ${anyOf(f.to)}` : f.is === "day" ? "a date" : f.is === "time" ? "a time" : "",
  "max" in f && f.max !== TITLE.max && f.max !== LINE ? `at most ${f.max} characters` : "", "optional" in f && f.optional ? "optional" : "",
].filter(Boolean).join(", ");
/** The two limits most texts have: the prompt says them once, and any other with its value. A model that isn't told a limit has a
 *  whole plan refused for one long line. */
export const USUAL_LIMITS = { title: TITLE.max, other: LINE } as const;
/** The table as the prompt says it, a line for each action. */
export const ACTION_LINES = ALL_KINDS.map(([action, { target, fields }]) => {
  const names = Object.entries(fields).map(([name, f]) => about(f) ? `${name} (${about(f)})` : name);
  return `- ${action}, ${target ? `target: ${anyOf(target)}` : "no target"}; values: ${names.join("; ") || "none"}`;
}).join("\n");

// ---------------------------------------------------------------- reading a model's proposals

export type Risk = "read" | "private" | "shared";
export type ParamValue = string | string[] | Bound | null;
export type Proposal = {
  action: Action;
  target: Bound | null;
  params: Record<string, ParamValue>;
  /** Set here, from the action and what it touches; never by the model. */
  risk: Risk;
  /** Everything but a read needs the person's approval. */
  needsApproval: boolean;
  /** The labels of the documents or records it rests on. */
  sources: string[];
};
export type ProposalIssue = "shape" | "unknown_action" | "unknown_field" | "unknown_target" | "unknown_source" | "bad_value" | "too_many";
export type ProposalContext = {
  targets: readonly Target[];
  /** Labels of the request's documents, which a proposal may name as its source beside the targets. */
  sources: readonly string[];
  /** Puts placeholders back once a value has passed its checks. */
  map?: PiiMap;
  /** The words are the person's own (readProposal), so a link, a number or an address in them isn't refused. */
  own?: true;
};

/** Plain text of 1 to `max` characters, or null. It is checked as the model wrote it, so a link, an address or markup of the
 *  model's own is refused; a value the person's own placeholder stood for is put back after. */
function plainText(raw: unknown, max: number, { map, own }: ProposalContext): string | null {
  if (typeof raw !== "string" || raw.length > max * 4) return null;
  const written = cleanText(raw);
  if (written === "" || (!own && unsafe(written))) return null;
  const text = map ? cleanText(restore(written, map)) : written;
  return text === "" || Array.from(text).length > max ? null : text;
}

const bound = ({ type, id, revision, shared }: Target): Bound => ({ type, id, revision, shared });

function readOne(raw: unknown, ctx: ProposalContext): { ok: true; value: Proposal } | { ok: false; issue: ProposalIssue } {
  const no = (issue: ProposalIssue) => ({ ok: false, issue }) as const;
  if (!isObject(raw)) return no("shape");
  if (typeof raw.action !== "string" || !Object.hasOwn(KINDS, raw.action)) return no("unknown_action");
  const action = raw.action as Action, kind: Kind = KINDS[action];
  const known = new Set(["action", "sources", ...(kind.target ? ["target"] : []), ...Object.keys(kind.fields)]);
  for (const key of Object.keys(raw)) if (!known.has(key)) return no("unknown_field");
  for (const key of known) if (!Object.hasOwn(raw, key)) return no("shape");
  const find = (ref: unknown, types: readonly TargetType[]) => ctx.targets.find((t) => t.ref === ref && types.includes(t.type));

  let target: Bound | null = null;
  if (kind.target) {
    const t = find(raw.target, kind.target);
    if (!t) return no("unknown_target");
    target = bound(t);
  }
  const params: Record<string, ParamValue> = {};
  for (const [name, f] of Object.entries(kind.fields)) {
    const v = raw[name];
    if ("optional" in f && f.optional && (v === "" || (Array.isArray(v) && v.length === 0))) { params[name] = f.is === "lines" ? [] : null; continue; }
    if (f.is === "ref") {
      const t = find(v, f.to);
      if (!t) return no("unknown_target");
      params[name] = bound(t);
    } else if (f.is === "lines") {
      if (!Array.isArray(v) || v.length === 0 || v.length > f.count) return no("bad_value");
      const lines = v.map((line) => plainText(line, f.max, ctx));
      if (lines.some((line) => line === null)) return no("bad_value");
      params[name] = lines as string[];
    } else {
      const text = f.is === "text" ? plainText(v, f.max, ctx)
        : f.is === "choice" ? (typeof v === "string" && f.of.includes(v) ? v : null)
        : f.is === "day" ? (epochDay(v, 2000) !== null ? v as string : null)
        : typeof v === "string" && /^(?:[01]\d|2[0-3]):[0-5]\d$/.test(v) ? v : null;
      if (text === null) return no("bad_value");
      params[name] = text;
    }
  }
  if (action === "trip.change" && (params.field === "start_day" || params.field === "end_day") && epochDay(params.value, 2000) === null) return no("bad_value");

  if (!Array.isArray(raw.sources) || raw.sources.length > 10) return no("shape");
  const labels = new Set([...ctx.sources, ...ctx.targets.map((t) => t.ref)]);
  if (raw.sources.some((s) => !labels.has(s as string))) return no("unknown_source");

  const touches = [target, ...Object.values(params).filter((v): v is Bound => isObject(v))].some((t) => t?.shared);
  const risk: Risk = kind.reads ? "read" : touches ? "shared" : "private";
  return { ok: true, value: { action, target, params, risk, needsApproval: !kind.reads, sources: [...new Set(raw.sources as string[])] } };
}

/** What the model wrote as `readOne` reads it: the action's fields beside it, an optional one it left out empty. */
function spread(raw: unknown): { ok: true; value: Record<string, unknown> } | { ok: false; issue: ProposalIssue } {
  const no = (issue: ProposalIssue) => ({ ok: false, issue }) as const;
  if (!isObject(raw)) return no("shape");
  if (typeof raw.action !== "string" || !Object.hasOwn(KINDS, raw.action)) return no("unknown_action");
  if (Object.keys(raw).some((k) => !["action", "target", "values", "sources"].includes(k))) return no("unknown_field");
  if (!Array.isArray(raw.values)) return no("shape");
  const { target, fields }: Kind = KINDS[raw.action as Action], value: Record<string, unknown> = {};
  // Something new has no target. One named all the same isn't the change the model described.
  if (!target && raw.target !== "") return no("unknown_target");
  for (const v of raw.values) {
    if (!only(v, ["name", "value"]) || typeof v.name !== "string" || !Array.isArray(v.value)) return no("shape");
    if (!Object.hasOwn(fields, v.name)) return no("unknown_field");
    if (Object.hasOwn(value, v.name)) return no("bad_value");
    const said = v.value.filter((x) => x !== "");
    value[v.name] = fields[v.name].is === "lines" || said.length > 1 ? said : said[0] ?? "";
  }
  for (const [name, f] of Object.entries(fields)) if ("optional" in f && f.optional && !Object.hasOwn(value, name)) value[name] = "";
  return { ok: true, value: { action: raw.action, ...(target ? { target: raw.target } : {}), ...value, sources: Array.isArray(raw.sources) ? raw.sources.filter((s) => s !== REQUEST_LABEL) : raw.sources } };
}

/** The model's proposals, all of them valid, or the first problem. One bad proposal rejects the whole reply: a plan with a
 *  step missing isn't the plan the model described. */
export function readProposals(raw: unknown, ctx: ProposalContext): { ok: true; value: Proposal[] } | { ok: false; issue: ProposalIssue; index: number } {
  if (!Array.isArray(raw)) return { ok: false, issue: "shape", index: 0 };
  if (raw.length > MAX_PROPOSALS) return { ok: false, issue: "too_many", index: MAX_PROPOSALS };
  const value: Proposal[] = [];
  for (let index = 0; index < raw.length; index++) {
    const said = spread(raw[index]), r = said.ok ? readOne(said.value, ctx) : said;
    if (!r.ok) return { ok: false, issue: r.issue, index };
    value.push(r.value);
  }
  return { ok: true, value };
}

// ---------------------------------------------------------------- reading a proposal the app sends back

/** Whether `v` is an object with exactly these keys. */
export const only = (v: unknown, keys: readonly string[]): v is Record<string, unknown> => isObject(v) && Object.keys(v).length === keys.length && keys.every((k) => Object.hasOwn(v, k));

export const RECORD_ID = /^[A-Za-z0-9._:-]{1,100}$/, RECORD_REVISION = /^[A-Za-z0-9._:+-]{1,64}$/;

/** A record as a proposal names it, or null. */
function readBound(v: unknown): Bound | null {
  if (!only(v, ["type", "id", "revision", "shared"]) || !TARGET_TYPES.includes(v.type as TargetType) || typeof v.shared !== "boolean") return null;
  if (typeof v.id !== "string" || !RECORD_ID.test(v.id) || typeof v.revision !== "string" || !RECORD_REVISION.test(v.revision)) return null;
  return v as Bound;
}

/** A proposal the app sends back, to approve or after the person edited it: read by the same table as a model's, or null.
 *  Its risk is worked out again here. It says nothing about approval or access: those are checked after. */
export function readProposal(raw: unknown): Proposal | null {
  if (!only(raw, ["action", "target", "params", "risk", "needsApproval", "sources"]) || typeof raw.action !== "string" || !Object.hasOwn(KINDS, raw.action)) return null;
  const kind: Kind = KINDS[raw.action as Action];
  if (!only(raw.params, Object.keys(kind.fields)) || (raw.target === null) !== (kind.target === null)) return null;
  if (!Array.isArray(raw.sources) || !raw.sources.every((s) => typeof s === "string" && /^[A-Z][1-9]\d?$/.test(s))) return null;
  // Written as a model would, with a label for each record it names.
  const targets: Target[] = [];
  const label = (v: unknown): unknown => {
    const b = readBound(v);
    if (!b) return v === null ? "" : null;
    targets.push({ ref: `T${targets.length}`, ...b });
    return targets[targets.length - 1].ref;
  };
  const params = Object.fromEntries(Object.entries(raw.params).map(([k, v]) => [k, kind.fields[k].is === "ref" ? label(v) : v ?? ""]));
  const read = readOne({ action: raw.action, ...(kind.target ? { target: label(raw.target) } : {}), ...params, sources: raw.sources }, { targets, sources: raw.sources as string[], own: true });
  return read.ok ? read.value : null;
}

/** The records a proposal names: its target, then those in its fields. */
export const boundsOf = (p: Proposal): Bound[] => [p.target, ...Object.values(p.params)].filter((v): v is Bound => isObject(v));

/** `p` with each record it names replaced by what `now` says of it. */
export function rebound(p: Proposal, now: (b: Bound) => Bound): Proposal | null {
  const at = (v: ParamValue): ParamValue => isObject(v) ? now(v as Bound) : v;
  return readProposal({ ...p, target: at(p.target), params: Object.fromEntries(Object.entries(p.params).map(([k, v]) => [k, at(v)])) });
}

// ---------------------------------------------------------------- approval

/** The same value always gives the same text: keys sorted, nothing left out. */
function canonical(v: unknown): string {
  if (Array.isArray(v)) return `[${v.map(canonical).join(",")}]`;
  if (isObject(v)) return `{${Object.keys(v).sort().map((k) => `${JSON.stringify(k)}:${canonical(v[k])}`).join(",")}}`;
  return JSON.stringify(v ?? null);
}

const utf8 = (s: string) => new TextEncoder().encode(s);
const hex = (b: ArrayBuffer) => Array.from(new Uint8Array(b), (x) => x.toString(16).padStart(2, "0")).join("");

/** What an approval covers. `sources` and `needsApproval` are shown, not carried out, so they aren't part of it. */
export async function proposalHash(p: Pick<Proposal, "action" | "target" | "params" | "risk">): Promise<string> {
  return hex(await crypto.subtle.digest("SHA-256", utf8(canonical({ v: PROPOSALS_VERSION, action: p.action, target: p.target, params: p.params, risk: p.risk }))));
}

/** The key the command that carries `p` out is recorded under, so that doing it twice does it once. */
export async function idempotencyKey(user: string, requestId: string, index: number, p: Proposal): Promise<string> {
  return hex(await crypto.subtle.digest("SHA-256", utf8(canonical({ user, requestId, index, hash: await proposalHash(p) }))));
}

export const APPROVAL_TTL_S = 600;
const MIN_KEY_CHARS = 32;

const hmacKey = (key: string) => {
  if (typeof key !== "string" || key.length < MIN_KEY_CHARS) throw new Error("approval key too short");
  return crypto.subtle.importKey("raw", utf8(key), { name: "HMAC", hash: "SHA-256" }, false, ["sign", "verify"]);
};
/** Who was shown a proposal, and where: the request it answered and its place in that answer. */
export type Step = { user: string; requestId: string; index: number };
const signed = (step: Step, expires: number, hash: string) => utf8(`clearlist-approval|${PROPOSALS_VERSION}|${canonical(step)}|${expires}|${hash}`);

/** The token `step.user` holds for having been shown exactly `p` there, good for ten minutes from `nowS` (Unix seconds). */
export async function approvalToken(p: Proposal, step: Step, nowS: number, key: string): Promise<string> {
  const expires = Math.floor(nowS) + APPROVAL_TTL_S;
  return `v${PROPOSALS_VERSION}.${expires}.${hex(await crypto.subtle.sign("HMAC", await hmacKey(key), signed(step, expires, await proposalHash(p))))}`;
}

/** Whether `token` approves exactly `p` at `step`. `p` must hold the target's revision as it stands now. `mismatch` covers a
 *  changed field, target or revision, another request or place, another person's token and a forged one: each needs a fresh
 *  approval. */
export async function checkApproval(token: unknown, p: Proposal, step: Step, nowS: number, key: string): Promise<"ok" | "expired" | "mismatch"> {
  const m = typeof token === "string" ? /^v1\.(\d{1,12})\.([0-9a-f]{64})$/.exec(token) : null;
  if (!m) return "mismatch";
  const expires = Number(m[1]), mac = Uint8Array.from(m[2].match(/../g)!, (h) => parseInt(h, 16));
  if (!await crypto.subtle.verify("HMAC", await hmacKey(key), mac, signed(step, expires, await proposalHash(p)))) return "mismatch";
  return nowS < expires ? "ok" : "expired";
}

// ---------------------------------------------------------------- undo

/** What puts back an action the server carried out. The device keeps it; nothing is stored. */
export type Undo = { action: Action; target: string; undo: unknown };
export const UNDO_TTL_S = 86_400;
const undoSigned = (user: string, body: string) => utf8(`clearlist-undo|1|${user}|${body}`);

/** The token `user` holds to undo one action, good for a day from `nowS`. */
export async function undoToken(u: Undo, user: string, nowS: number, key: string): Promise<string> {
  const body = `${Math.floor(nowS) + UNDO_TTL_S}.${hex(utf8(JSON.stringify({ action: u.action, target: u.target, undo: u.undo })).buffer as ArrayBuffer)}`;
  return `u1.${body}.${hex(await crypto.subtle.sign("HMAC", await hmacKey(key), undoSigned(user, body)))}`;
}

/** What `token` undoes, if this server gave it to `user`. */
export async function readUndo(token: unknown, user: string, nowS: number, key: string): Promise<Undo | "expired" | "mismatch"> {
  const m = typeof token === "string" ? /^u1\.((\d{1,12})\.((?:[0-9a-f]{2}){1,16000}))\.([0-9a-f]{64})$/.exec(token) : null;
  if (!m) return "mismatch";
  const bytes = (h: string) => Uint8Array.from(h.match(/../g)!, (x) => parseInt(x, 16));
  if (!await crypto.subtle.verify("HMAC", await hmacKey(key), bytes(m[4]), undoSigned(user, m[1]))) return "mismatch";
  return nowS < Number(m[2]) ? JSON.parse(new TextDecoder().decode(bytes(m[3]))) as Undo : "expired";
}
