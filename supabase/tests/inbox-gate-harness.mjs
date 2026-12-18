// The slice gate's shared world (batch S1-13): the ingest handlers, the trusted entry, the worker and a simulated device over ONE
// PGlite database and its Storage stand-in. A capture goes in through the real submit core, the worker organises it on recorded
// model replies, and the "device" drives inbox_state, inbox_decide, inbox_claim_apply, inbox_ack_applied and inbox_undo as the
// iOS applier does. No network, no secrets. Not a test file itself.
import { randomUUID } from "node:crypto";
import { submitTrusted } from "../functions/_shared/inbox/trusted.ts";
import { fileOf, ingestFixture, PDF } from "./inbox-ingest-harness.mjs";
import { envelope, textItem, urlItem, workerFixture } from "./inbox-worker-harness.mjs";

export { envelope, fileOf, PDF, textItem, urlItem };
export { captured, flightLd, handlerFor, other, owner, pageWith, textOf } from "./inbox-worker-harness.mjs";

/** The ingest world and the worker world over one database: [w] has the ingest helpers (post, keyFor, kicks) and the worker's. */
export async function gateFixture(options = {}) {
  const ing = await ingestFixture();
  const w = await workerFixture({ base: ing, ...options });
  return Object.assign(w, { post: ing.post, apiCall: ing.apiCall, keyFor: ing.keyFor, kicks: ing.kicks, uploads: ing.uploads, count: ing.count,
    run_: ing.run, ingestDeps: ing.deps });
}

/** A second adapter in the shape Part 2's email adapter will have: it authenticates its own source, resolves the owner and builds the envelope. */
export function syntheticAdapter(w, resolveOwner) {
  const deps = { client: w.ingestDeps.client, storage: w.ingestDeps.storage, kick: w.ingestDeps.kick, background: w.ingestDeps.background };
  return {
    channel: "test_synthetic", resolveOwner,
    build: (items, row = {}) => envelope(items, { channel: "test_synthetic", ...row }),
    /** Submits [items] (and [files] by part) for the owner it resolves; the outcome {ok, status, body}. */
    submit: (items, { files = {}, row = {} } = {}) => w.run_(() => submitTrusted("test_synthetic", resolveOwner(), envelope(items, { channel: "test_synthetic", ...row }), files, deps)),
  };
}

/** What the iOS applier does for [uid] on device [id], as RPC calls: {ok, data} or the refusal. */
export function deviceOf(w, uid, id = randomUUID()) {
  const call = (fn, args = {}) => w.call(uid, fn, args);
  return {
    id,
    state: async (since = null) => { const r = await call("inbox_state", { p_since: since }); if (!r.ok) throw new Error(r.message); return r.data; },
    decide: (action, decision, version, payload) => call("inbox_decide", { p_action: action, p_decision: decision, p_version: version,
      ...(payload === undefined ? {} : { p_payload: JSON.stringify(payload) }) }),
    claim: (action) => call("inbox_claim_apply", { p_action: action, p_device: id }),
    ack: (action, applied = {}) => call("inbox_ack_applied", { p_action: action, p_device: id, p_applied: JSON.stringify(applied) }),
    undo: (action, version) => call("inbox_undo", { p_action: action, p_version: version }),
    /** The unresolved action of import [importId] as the device reads it. */
    actionOf: async function (importId) { return (await this.state()).actions.find((a) => a.import_id === importId && a.state !== "superseded"); },
  };
}

/** Confirm, claim and acknowledge [action] on [device] (the user taps Confirm; the device inserts the records under the server's ids); the ack. */
export async function confirmAndApply(device, action, applied) {
  const decided = await device.decide(action.id, "confirm", action.version);
  if (!decided.ok) throw new Error(`decide: ${decided.message}`);
  const claimed = await device.claim(action.id);
  if (!claimed.ok) throw new Error(`claim: ${claimed.message}`);
  const ids = Object.values(action.payload?.new_ids ?? {}).flat().filter((v) => typeof v === "string");
  const acked = await device.ack(action.id, applied ?? Object.fromEntries(ids.map((i) => [i, "fp"])));
  if (!acked.ok) throw new Error(`ack: ${acked.message}`);
  return acked.data;
}
