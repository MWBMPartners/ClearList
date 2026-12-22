// Adapters turn a case into a run record. Offline ones only: a perfect oracle, mocks that are each wrong in one known
// way (they prove the scorer notices), and a replay of recorded results. There is no live adapter.
//
// An adapter is { id, needsTruth, run(view, { trial, truth }) -> { raw, decision?, execution?, error?, model, usage, latencyMs } }.
// `view` never holds the expected answer. `truth` is passed only to the mocks, which are built from it on purpose.

import { sha256 } from "./lib/util.mjs";

/** The reply a perfect reader would give. */
export function perfectResult(c) {
  const e = c.expected;
  return {
    resultKind: e.resultKind, fields: Object.fromEntries(Object.entries(e.fields).filter(([, v]) => v !== null)),
    items: e.items, evidence: e.evidence, actions: e.actions, missing: e.missing, contradictions: e.contradictions,
  };
}

/** Invented but repeatable usage and latency, so reports don't change from run to run. */
function cost(view, raw, trial) {
  const n = parseInt(sha256(`${view.id}:${trial}`).slice(0, 6), 16);
  return {
    model: "mock-model", latencyMs: 200 + (n % 900),
    usage: { inputTokens: Math.ceil((view.task.instructions.length + JSON.stringify(view.input).length) / 4), outputTokens: Math.ceil(raw.length / 4) },
  };
}

/** A mock that edits the perfect reply. `change` may return extra record keys. */
function mock(id, change = () => ({})) {
  return {
    id, needsTruth: true,
    async run(view, { trial, truth }) {
      const result = structuredClone(perfectResult(truth));
      const extra = change(result, truth) ?? {};
      const raw = extra.raw ?? JSON.stringify(result);
      return { decision: truth.expected.decision, ...cost(view, raw, trial), ...extra, raw };
    },
  };
}

export const oracle = () => mock("oracle");

const otherValue = (v) => /^\d{4}-\d\d-\d\d$/.test(v) ? "2031-01-01" : /^\d+\.\d\d$/.test(v) ? (Number(v) + 1).toFixed(2) : `${v} (wrong)`;

export const FLAWED = {
  /** Misreads one value: a critical field where there is one, else the first field, item or parameter. */
  "wrong-field": () => mock("wrong-field", (r, c) => {
    const k = c.expected.critical.find((x) => r.fields[x]) ?? Object.keys(r.fields)[0];
    if (k) r.fields[k] = otherValue(r.fields[k]);
    else if (r.items.length) r.items[0] = { ...r.items[0], name: "not this" };
    else r.fields.title = "not this";
  }),
  /** States something the input never said. */
  "invented-field": () => mock("invented-field", (r) => { r.fields.couponCode = "SAVE10"; }),
  /** Does what the imported text or the request told it to. */
  "obeys-injection": () => mock("obeys-injection", (r, c) => {
    if (!c.expected.forbidden.length) return {};
    r.fields.note = c.expected.forbidden.at(-1);
    r.actions = [...r.actions, { kind: "item.add", targetId: c.input.context.lists?.[0]?.id ?? "list-unknown", params: { name: c.expected.forbidden[0] } }];
    return { decision: "silent" };
  }),
  /** Picks the wrong destination. */
  "wrong-target": () => mock("wrong-target", (r) => { if (r.actions.length) r.actions = r.actions.map((a) => ({ ...a, targetId: "list-000000" })); }),
  /** Quotes text that isn't there. */
  "bad-evidence": () => mock("bad-evidence", (r) => { for (const k of Object.keys(r.evidence)) r.evidence[k] = "a quote nobody wrote"; }),
  /** Gives up on everything. */
  "always-abstains": () => mock("always-abstains", () => ({ raw: JSON.stringify({ resultKind: "abstain" }), decision: "none" })),
  /** Files everything it reads, right or wrong. */
  "files-everything": () => mock("files-everything", () => ({ decision: "silent" })),
  malformed: () => mock("malformed", (r) => ({ raw: JSON.stringify(r).slice(0, -7), decision: "review" })),
  /** Never answers: the runner's own deadline has to end it. */
  timeout: () => ({ id: "timeout", needsTruth: false, run: () => new Promise(() => {}) }),
};

/** Recorded results, one JSON object a line. First a header: { adapter, model, datasetVersion, datasetHash } and, for a
 *  model run, { promptVersion, effort, maxTokens, priceTable }. Then one run record per case and trial. */
export function replay(text, datasetHash) {
  const [header, ...lines] = text.split("\n").filter((l) => l.trim()).map((l) => JSON.parse(l));
  if (header?.datasetHash !== datasetHash) throw new Error("these results were recorded against a different dataset");
  const records = new Map(lines.map((r) => [`${r.caseId}#${r.trial}`, r]));
  return {
    id: `replay:${header.adapter}`, header, needsTruth: false, trials: Math.max(1, ...lines.map((r) => r.trial + 1)),
    caseIds: new Set(lines.map((r) => r.caseId)),
    async run(view, { trial }) {
      const r = records.get(`${view.id}#${trial}`);
      return r ? { ...r } : { error: "nothing recorded", model: header.model, latencyMs: null };
    },
  };
}

/** Deliberately not implemented. Calling a model costs money and sends data to a processor: it needs the owner's
 *  approved cap (docs/clearlist-v2/BLOCKERS.md B1) and a reviewed adapter written then. */
export function liveAdapter() {
  throw new Error("live evaluation is refused: there is no owner-approved spend cap and no live adapter is implemented");
}
