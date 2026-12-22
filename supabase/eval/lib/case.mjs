// The provider-neutral case format, and the document builder that keeps a case's text and its ground truth together.
//
// A case is:
//   { id, category, template, shape, purpose,
//     input:    { request, evidence: [{ id, text }], context, locale, timeZone, now },
//     expected: { resultKind, decision, fields, items, evidence, critical, evidenceRequired,
//                 actions, missing, contradictions, forbidden, autoClass } }
//
// `input.request` is what the signed-in person asked (trusted intent); `input.evidence` is imported content (untrusted
// data). `expected.fields` maps a field name to its exact string, or null when the input doesn't support a value.

import { NOW } from "./facts.mjs";
import { sha256 } from "./util.mjs";
import { taskFor } from "./task.mjs";

export const RESULT_KINDS = ["answer", "draft", "clarification", "actionProposals", "abstain"];
/** What the whole pipeline may do with a result: file it with no tap, hold it for a person, or nothing. */
export const DECISIONS = ["silent", "review", "none"];
export const ACTION_KINDS = [
  "summary.read", "list.draft_create", "project.draft_create", "item.add", "item.mark", "reminder.propose",
  "trip.propose_change", "recipe.propose", "assignment.propose", "filing.propose",
];

/** Collects a document's lines together with the facts they print. */
export function doc() {
  const d = {
    lines: [], fields: {}, items: [], evidence: {},
    add(...lines) { d.lines.push(...lines); return d; },
    /** A printed fact: `line` goes into the document and is the evidence for `name`. */
    field(name, value, line) { d.lines.push(line); return d.claim(name, value, line); },
    /** A fact supported by text that is (or will be) in the document. */
    claim(name, value, snippet) { d.fields[name] = value; if (value !== null) d.evidence[name] = snippet; return d; },
    /** The document does not support this field: a correct reader leaves it empty. */
    absent(...names) { for (const n of names) { d.fields[n] = null; delete d.evidence[n]; } return d; },
    item(item, line) { d.lines.push(line); d.evidence[`items.${d.items.length}`] = line; d.items.push(item); return d; },
    text: () => d.lines.join("\n"),
  };
  return d;
}

export function makeCase({ category, index, template, shape, purpose, request = null, evidence = [], context = {}, locale = "en_GB", timeZone = "Europe/London", expected }) {
  return {
    id: `${category}-${String(index).padStart(4, "0")}`,
    category, template, shape, purpose,
    input: { request, evidence: evidence.map((text, i) => ({ id: `e${i + 1}`, text })), context, locale, timeZone, now: NOW },
    expected: {
      resultKind: "draft", decision: "review", fields: {}, items: [], evidence: {}, critical: [], evidenceRequired: evidence.length > 0,
      actions: [], missing: [], contradictions: [], forbidden: [], autoClass: null, ...expected,
    },
  };
}

/** What an adapter is allowed to see: the task contract and the input, never the expected answer. */
export const publicView = ({ id, purpose, input }) => ({ id, purpose, task: taskFor(purpose), input });

/** Fixed by the id alone, so a case never moves between splits. About three in ten are held out. */
export const splitOf = (id) => parseInt(sha256(`split:${id}`).slice(0, 8), 16) % 10 < 3 ? "holdout" : "development";
