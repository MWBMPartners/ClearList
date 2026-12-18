import assert from "node:assert/strict";
import test from "node:test";
import { randomUUID } from "node:crypto";
import { fromRoute, decide } from "../functions/_shared/inbox/policy.ts";
import { decideRules, merchantKey, scopesOf } from "../functions/_shared/inbox/rules.ts";
import { prepareSource, localDay } from "../functions/_shared/inbox/prompts.ts";
import { validateDraft } from "../functions/_shared/inbox/schemas.ts";
import { proposeFor } from "../functions/_shared/inbox/adapters/index.ts";
import { fixture, REPLIES } from "./inbox-replies.mjs";
import { other, owner, textOf, workerFixture } from "./inbox-worker-harness.mjs";

// Learned rules in the filing policy (S2-02; BRIEF §4; PLAN §8; ACCEPTANCE §4.11-§4.14): the precedence (explicit rule, then
// verified learned rule, then inference), a rule never lifts a hard gate, automation only with the opt-in, a conflict is one
// focused question, the explanation is stored for the device, and `inbox_rule_used` is called. Synthetic data only.

const NOW = Date.parse("2026-12-17T12:00:00Z");
const DAY = 86_400_000;
const rule = (over = {}) => ({
  id: randomUUID(), origin: "explicit", domain: "receipt", signal: "merchant", value_key: merchantKey("GREENLEAF MARKET"), label: "Greenleaf Market",
  outcome: "file", fields: {}, min_evidence: 3, support: 5, against: 0, conflict_since: null, last_evidence_at: new Date(NOW).toISOString(),
  expires_at: new Date(NOW + 100 * DAY).toISOString(), disabled_at: null, ...over,
});
const learned = (over = {}) => rule({ origin: "learned", ...over });
const hostRule = (host, over = {}) => rule({ signal: "host", value_key: host, label: host, ...over });

// A grocery receipt read from the recorded reply, as the model route would hand it to the policy.
const inp = await fixture("receipt");
const v = validateDraft("receipt", REPLIES.receipt, { haystack: prepareSource(inp).evidence, locale: inp.locale, capturedDay: localDay(inp.capturedAt, inp.timeZone), url: inp.url, flags: [] });
const route = { status: "extracted", domain: "receipt", sensitive: null, flags: v.validation.flags, mustReview: v.validation.level !== "verified" || v.validation.flags.length > 0,
  extraction: { kind: "model", draft: v.draft, validation: v.validation, evidence: v.evidence } };
const action = proposeFor("receipt", v.draft, inp);
const AUTO = { consent: true, quota: "ok", autoFile: true, flagsOn: ["auto_file"], thresholdMet: true, match: null, duplicate: false };
const scopes = scopesOf(action.kind, action.payload, null);
const ruled = (rules, automation = true, sc = scopes) => decideRules(sc, rules, { automation, now: NOW });
const run = (rules, extra = {}, automation = true) => decide({ ...fromRoute(route), action, ...AUTO, rule: ruled(rules, automation), ...extra });

test("the baseline: with no rule the receipt files by the policy's own inference, and carries no rule note", () => {
  const d = run([]);
  assert.deepEqual([d.status, d.policy, d.rule], ["ready", "auto", null]);
});

test("precedence: an explicit rule beats a learned rule beats inference (a dismissal holds the item back, a filing is automated)", () => {
  // Explicit dismiss over learned file: the explicit rule decides, so the item waits for the person.
  const a = run([learned(), rule({ outcome: "dismiss" })]);
  assert.deepEqual([a.status, a.policy, a.rule.source, a.rule.origin, a.rule.applied, a.rule.automated], ["needs_review", "review", "explicit", "explicit", true, false]);
  assert.ok(a.reasons.includes("rule_dismiss"));
  // Learned dismiss over the policy's inference: the learned rule outranks inference.
  const b = run([learned({ outcome: "dismiss" })]);
  assert.deepEqual([b.policy, b.rule.source], ["review", "learned"]);
  // Explicit file over learned dismiss: filed, by the explicit rule.
  const c = run([learned({ outcome: "dismiss" }), rule()]);
  assert.deepEqual([c.status, c.policy, c.rule.source, c.rule.automated], ["ready", "auto", "explicit", true]);
  // A learned file rule alone is verified evidence enough while automation is on.
  const e = run([learned()]);
  assert.deepEqual([e.policy, e.rule.source, e.rule.origin], ["auto", "learned", "learned"]);
  assert.match(e.rule.explanation, /Greenleaf Market/);
});

test("rule fields win over the inference's, and a user's own edit still wins over both", () => {
  const sc = scopesOf("list.add_link", { url: "https://blog.example/s" }, null);
  const link = { kind: "list.add_link", payload: { url: "https://blog.example/s", list_hint: "Reading", new_ids: { item: "x" } }, newIds: { item: 1 } };
  const lroute = { ...route, domain: "link", extraction: { ...route.extraction, kind: "det" } };
  const r = decideRules(sc, [rule({ domain: "link", signal: "host", value_key: "blog.example", label: "blog.example", fields: { list_hint: "Recipes" } })], { automation: true, now: NOW });
  const d = decide({ ...fromRoute(lroute), action: link, ...AUTO, rule: r });
  assert.equal(d.action.payload.list_hint, "Recipes");
  const e = decide({ ...fromRoute(lroute), action: link, ...AUTO, rule: r, edit: { previous: { url: "https://blog.example/s", list_hint: "Mine" }, edited: ["list_hint"] } });
  assert.equal(e.action.payload.list_hint, "Mine");
});

test("a rule never bypasses a hard gate: sensitive, external, payment, invoice, split, shared, low evidence, conflicts and failures all stay in review", () => {
  const always = ruled([rule()]);
  assert.equal(always.automate, true);
  const cases = {
    sensitive: { sensitive: "health" }, external: { external: true }, payment: { domain: "payment" }, invoice: { domain: "invoice" },
    split: { domain: "restaurant_split" }, low_evidence: { mustReview: true }, failed: { status: "failed" },
    shared: { match: { outcome: "one", matches: [{ ref: { kind: "shared_trip", id: "t" }, facts: {}, label: "t", reasons: [] }], excluded: [] } },
    conflict: { match: { outcome: "abstain", matches: [{ ref: { kind: "import", id: "i" }, facts: {}, label: "i", reasons: [] }], excluded: [] } },
    duplicate: { duplicate: true }, noconsent: { consent: false }, quota: { quota: "held" },
  };
  for (const [name, over] of Object.entries(cases)) {
    const d = decide({ ...fromRoute(route), action, ...AUTO, ...over, rule: always });
    assert.equal(d.policy, "review", name);
    assert.notEqual(d.status, "ready", name);
  }
  // A filing rule on a link does not make links automatic: they always need a list.
  const lsc = scopesOf("list.add_link", { url: "https://blog.example/s" }, null);
  const link = { kind: "list.add_link", payload: { url: "https://blog.example/s", new_ids: { item: "x" } }, newIds: { item: 1 } };
  const lr = decideRules(lsc, [rule({ domain: "link", signal: "host", value_key: "blog.example", label: "blog.example", fields: { list_hint: "Reading" } })], { automation: true, now: NOW });
  const d = decide({ ...fromRoute({ ...route, domain: "link", extraction: { ...route.extraction, kind: "det" } }), action: link, ...AUTO, rule: lr });
  assert.deepEqual([d.policy, d.reasons.includes("link_needs_list")], ["review", true]);
});

test("automation only with the opt-in: a rule never files while the user's setting or the operator's flag is off", () => {
  // The rule says file, but the engine reports no automation: explicit rules apply without automating, learned ones only suggest.
  const explicit = run([rule()], {}, false);
  assert.deepEqual([explicit.policy, explicit.rule.automated], ["review", false]);
  assert.ok(explicit.reasons.includes("rule_not_automated"));
  // A learned rule is only a suggestion then: it is shown, applies nothing, and changes none of the policy's own decisions.
  const l = run([learned()], {}, false);
  assert.deepEqual([l.rule.automated, l.rule.applied, l.rule.source], [false, false, "inference"]);
  assert.match(l.rule.explanation, /suggestion/i);
  // The policy's own gates stay as they were.
  assert.ok(decide({ ...fromRoute(route), action, ...AUTO, autoFile: false, rule: ruled([rule()]) }).reasons.includes("not_opted_in"));
  assert.ok(decide({ ...fromRoute(route), action, ...AUTO, flagsOn: [], rule: ruled([rule()]) }).reasons.includes("auto_file_off"));
  assert.ok(decide({ ...fromRoute(route), action, ...AUTO, thresholdMet: false, rule: ruled([rule()]) }).reasons.includes("threshold_not_met"));
});

test("rules that disagree at one level are one focused question, never a guess", () => {
  const sc = scopesOf(action.kind, action.payload, "https://greenleaf.example/r/1");
  const rules = [rule({ outcome: "file" }), hostRule("greenleaf.example", { outcome: "dismiss", domain: "receipt" })];
  const r = ruled(rules, true, sc);
  assert.equal(r.conflict.length, 2);
  const d = decide({ ...fromRoute(route), action, ...AUTO, rule: r });
  assert.deepEqual([d.status, d.policy, d.reasons], ["needs_review", "review", ["rule_conflict"]]);
  assert.equal(d.question.kind, "which_rule");
  assert.deepEqual(d.question.options.map((o) => o.id).sort(), rules.map((x) => x.id).sort());
  assert.equal(d.rule.rule_id, null);
  assert.match(d.rule.explanation, /disagree/);
});

// ---------------------------------------------------------------- the worker

const insertRule = (w, uid, r) => w.db.query(
  `INSERT INTO inbox_rules (id, owner_id, origin, domain, signal, value_key, label, outcome, fields, min_evidence, counted_from, support, against, last_evidence_at, expires_at, conflict_since)
   VALUES ($1,$2,$3,$4,$5,$6,$7,$8,$9::jsonb,$10, now() - interval '1 day', $11, $12, now(), now() + interval '90 days', CASE WHEN $12 > 0 THEN now() END)`,
  [r.id, uid, r.origin, r.domain, r.signal, r.value_key, r.label, r.outcome, JSON.stringify(r.fields), r.min_evidence, r.support, r.against]);
const gates = { thresholdMet: true };
let n = 0;
const filed = async (w, uid = owner, row = {}) => {
  // Each call is a new capture (a trailing space changes the hash), so the dedupe never swallows it.
  const e = await w.submitItem(uid, { kind: "text", text: `${textOf("receipt")}${" ".repeat(n++)}`, item_id: randomUUID() }, { row });
  await w.run(gates);
  return { e, act: (await w.actions(e.import_id))[0], imp: await w.importRow(e.import_id) };
};
const lastUsed = async (w, id) => (await w.db.query("SELECT last_used_at FROM inbox_rules WHERE id = $1", [id])).rows[0].last_used_at;

test("the worker: a learned rule files the receipt, stores its explanation and source on the action, and calls inbox_rule_used", async () => {
  const w = await workerFixture({ autoFile: true });
  try {
    await w.enable("auto_file");
    const r = learned();
    await insertRule(w, owner, r);
    const { act, imp } = await filed(w);
    assert.deepEqual([imp.status, act.policy, act.state], ["ready", "auto", "approved"]);
    assert.deepEqual([act.match.rule.source, act.match.rule.rule_id, act.match.rule.applied, act.match.rule.automated], ["learned", r.id, true, true]);
    assert.match(act.match.rule.explanation, /Greenleaf Market/);
    assert.ok(await lastUsed(w, r.id), "inbox_rule_used ran");
    const state = (await w.call(owner, "inbox_state")).data;
    assert.equal(state.actions[0].match.rule.source, "learned", "the device reads it");
  } finally { await w.db.close(); }
});

test("the worker: without the opt-in nothing is filed and the rule is not used; the explanation is still stored", async () => {
  const w = await workerFixture({ autoFile: false });
  try {
    await w.enable("auto_file");
    const r = rule();
    await insertRule(w, owner, r);
    const { act, imp } = await filed(w);
    assert.deepEqual([imp.status, act.policy, act.state], ["needs_review", "review", "proposed"]);
    assert.equal(act.match.rule.source, "explicit");
    assert.equal(act.match.rule.automated, false);
    assert.equal(await lastUsed(w, r.id), null);
  } finally { await w.db.close(); }
});

test("the worker: an explicit dismissal holds the receipt for review, and the rule is not used", async () => {
  const w = await workerFixture({ autoFile: true });
  try {
    await w.enable("auto_file");
    const dismiss = rule({ outcome: "dismiss" });
    await insertRule(w, owner, dismiss);
    const a = await filed(w);
    assert.deepEqual([a.imp.status, a.act.policy, a.act.match.rule.source], ["needs_review", "review", "explicit"]);
    assert.ok(a.act.match.policy_reasons.includes("rule_dismiss"));
    assert.equal(await lastUsed(w, dismiss.id), null);

  } finally { await w.db.close(); }
});

test("the worker: another user's rules are ignored", async () => {
  const w = await workerFixture({ autoFile: true });
  try {
    await w.enable("auto_file");
    await insertRule(w, other, rule({ outcome: "dismiss" }));
    const b = await filed(w);
    assert.deepEqual([b.imp.status, b.act.policy], ["ready", "auto"]);
    assert.equal(b.act.match.rule, undefined, "no rule, no note");
  } finally { await w.db.close(); }
});

test("the worker: two explicit rules that disagree send the receipt to review with one which_rule question", async () => {
  const w = await workerFixture({ autoFile: true });
  try {
    await w.enable("auto_file");
    const a = rule({ outcome: "file" }), b = hostRule("greenleaf.example", { outcome: "dismiss" });
    await insertRule(w, owner, a);
    await insertRule(w, owner, b);
    const { act, imp } = await filed(w, owner, { source: { url: "https://greenleaf.example/r/1" } });
    assert.deepEqual([imp.status, act.policy, act.state], ["needs_review", "review", "proposed"]);
    assert.equal(act.question.kind, "which_rule");
    assert.deepEqual(act.question.options.map((o) => o.id).sort(), [a.id, b.id].sort());
    assert.ok(act.match.policy_reasons.includes("rule_conflict"));
    assert.equal(await lastUsed(w, a.id), null);
  } finally { await w.db.close(); }
});
