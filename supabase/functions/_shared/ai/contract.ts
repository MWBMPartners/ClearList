// The typed, versioned request and result of the AI boundary (docs/clearlist-v2/BRIEF.md §4.3). A caller, in the end a
// device, says what is asked and chooses the content; it can't say who it is, which model answers, what may be spent or
// that something is approved. The person comes from the verified session, beside the request (`Scope`), and flags,
// consent and limits are read on the server. Pure TypeScript: no network, no logs.

import { epochDay, isObject } from "../json.ts";
import type { ResultKind } from "./assistant.ts";
import { type Proposal, TARGET_TYPES, type Target, type TargetType } from "./proposals.ts";
import type { Purpose } from "./purposes.ts";

export const SCHEMA_VERSION = 1;

/** Who is asking: the verified session's user, and the names the server knows (theirs and their members'), which are
 *  placeholdered wherever they appear. Set by the function that authenticated them, never read from a body. */
export type Scope = { userId: string; knownNames?: readonly string[] };

/** A record the person can see, chosen for this request: what an answer or a proposal may refer to, by `ref`. */
export type ContextItem = Target & { title: string; lines: string[] };
/** A document's text. `ref` is what a quote's source names. */
export type EvidenceItem = { ref: string; text: string };

export type IntelligenceRequest = {
  schemaVersion: typeof SCHEMA_VERSION;
  /** This attempt, for the logs. */
  requestId: string;
  /** The question itself. It is answered, and charged, at most once: a repeat with the same id never calls a model again. */
  commandId: string;
  purpose: Purpose;
  command: string;
  context: ContextItem[];
  evidence: EvidenceItem[];
  /** The person's local day, zone and locale. */
  day: string;
  timeZone: string;
  locale: string;
};

/** A fact and the words that show it, found in the document or record `source` names. */
export type SourcedField = { name: string; value: string; source: string; quote: string };

export type IntelligenceResult = {
  schemaVersion: typeof SCHEMA_VERSION;
  requestId: string;
  kind: ResultKind;
  text: string;
  fields: SourcedField[];
  proposals: Proposal[];
  missing: string[];
  contradictions: string[];
  /** The labels the fields and proposals rest on. */
  sources: string[];
};

export const REQUEST_LIMITS = { command: 2_000, context: 30, title: 200, lines: 100, line: 300, evidence: 4, evidenceChars: 30_000 } as const;

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const only = (v: unknown, keys: readonly string[]): v is Record<string, unknown> => isObject(v) && Object.keys(v).length === keys.length && keys.every((k) => Object.hasOwn(v, k));
const text = (v: unknown, min: number, max: number): v is string => typeof v === "string" && v.length <= max && v.trim().length >= min;

/** Whether [name] is a real time zone: it is written into the instruction, so it can't be a word of the caller's. */
function zone(name: string): boolean {
  try { return new Intl.DateTimeFormat("en-GB", { timeZone: name }) !== null; } catch { return false; }
}

function contextItem(v: unknown): ContextItem | null {
  if (!only(v, ["ref", "type", "id", "revision", "shared", "title", "lines"])) return null;
  if (typeof v.ref !== "string" || !/^[A-DF-Z][1-9]\d?$/.test(v.ref) || !TARGET_TYPES.includes(v.type as TargetType)) return null;
  if (typeof v.id !== "string" || !/^[A-Za-z0-9._:-]{1,100}$/.test(v.id) || typeof v.revision !== "string" || !/^[A-Za-z0-9._:+-]{1,64}$/.test(v.revision)) return null;
  if (typeof v.shared !== "boolean" || !text(v.title, 1, REQUEST_LIMITS.title)) return null;
  if (!Array.isArray(v.lines) || v.lines.length > REQUEST_LIMITS.lines || !v.lines.every((l) => text(l, 1, REQUEST_LIMITS.line))) return null;
  return v as ContextItem;
}
const evidenceItem = (v: unknown): EvidenceItem | null =>
  only(v, ["ref", "text"]) && typeof v.ref === "string" && /^E[1-9]$/.test(v.ref) && text(v.text, 1, REQUEST_LIMITS.evidenceChars) ? v as EvidenceItem : null;

/** A request read strictly: every field present, none unknown, all within bounds. Null otherwise. Whether its purpose is
 *  allowed is the gateway's question. */
export function readRequest(raw: unknown): (Omit<IntelligenceRequest, "purpose"> & { purpose: string }) | null {
  if (!only(raw, ["schemaVersion", "requestId", "commandId", "purpose", "command", "context", "evidence", "day", "timeZone", "locale"])) return null;
  if (raw.schemaVersion !== SCHEMA_VERSION || typeof raw.purpose !== "string") return null;
  if (typeof raw.requestId !== "string" || !UUID.test(raw.requestId) || typeof raw.commandId !== "string" || !UUID.test(raw.commandId)) return null;
  if (!text(raw.command, 1, REQUEST_LIMITS.command) || epochDay(raw.day, 2000) === null) return null;
  if (typeof raw.timeZone !== "string" || !/^[A-Za-z][A-Za-z0-9_+/-]{0,63}$/.test(raw.timeZone) || !zone(raw.timeZone)) return null;
  if (typeof raw.locale !== "string" || !/^[A-Za-z]{2,3}(?:[_-][A-Za-z0-9]{2,8}){0,3}$/.test(raw.locale)) return null;
  if (!Array.isArray(raw.context) || raw.context.length > REQUEST_LIMITS.context || !Array.isArray(raw.evidence) || raw.evidence.length > REQUEST_LIMITS.evidence) return null;
  const context = raw.context.map(contextItem), evidence = raw.evidence.map(evidenceItem);
  if (context.includes(null) || evidence.includes(null)) return null;
  const refs = [...raw.context, ...raw.evidence].map((v) => (v as { ref: string }).ref);
  if (new Set(refs).size !== refs.length) return null;
  return raw as unknown as Omit<IntelligenceRequest, "purpose"> & { purpose: string };
}
