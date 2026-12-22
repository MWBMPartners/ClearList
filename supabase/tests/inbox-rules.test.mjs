// Smart Inbox learned rules (20261218110000_inbox_rules; supabase/functions/_shared/inbox/rules.ts; docs/universal-inbox/
// BRIEF.md §4 "Learning", PLAN.md §8, batch S2-01; ACCEPTANCE §3.17, §4.11-§4.14, §5.12): tenant-scoped evidence from
// the owner's own decisions, the suggest and activate thresholds, opt-in automation, conflicts, expiry, reset,
// precedence, explanations (SQL and TypeScript word for word), cross-tenant isolation and account deletion. The callers
// are trip-ai-fixture.mjs's 9 ACTORS; Olive (owner) and Xavi (other) have inboxes, and Pat's (deleting) account
// deletion has started.
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import test from "node:test";
import {
  decideRules, evidenceFor, explainRule, fieldsOf, hostKey, learn, merchantKey, RULE_LIMITS, ruleLabel, ruleState, scopesOf, summarise,
  withRuleFields,
} from "../functions/_shared/inbox/rules.ts";
import { patch } from "./schema-fixture.mjs";
import { ACTORS, catalog, DESTINATIONS_VERSION, other, owner, pending, REVIEWED_VERSION, UNIVERSAL_VERSION, UNIVERSAL_WIDENED, RULE_INTERNAL, RULE_RPCS, RULE_SERVICE_RPCS, RULE_TABLES, RULE_TRIGGER_FUNCTIONS, RULES_VERSION,
  rulesFixture, stranger, tripAiFixture } from "./inbox-fixture.mjs";

async function withFixture(fn) {
  const f = await rulesFixture();
  try { await fn(f); } finally { await f.db.close(); }
}

const DAY = 86400000;
const MONTHS = ["January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December"];
/** "18 June 2027" (UTC), as the explanations write a day. */
const dayOf = t => { const d = new Date(t); return `${d.getUTCDate()} ${MONTHS[d.getUTCMonth()]} ${d.getUTCFullYear()}`; };
/** Asserts [r] succeeded; its data. */
const ok = (r, label) => {
  assert.equal(r.ok, true, `${label ?? ""}: ${r.message} ${r.hint} ${r.detail ?? ""}`);
  return r.data;
};
/** Asserts [r] is a refusal with SQLSTATE [code] and HINT [hint]; its DETAIL, parsed when it is JSON. */
const refused = (r, code, hint, label) => {
  assert.equal(r.ok, false, `${label ?? ""} should be refused (${hint}), got ${JSON.stringify(r.data)?.slice(0, 200)}`);
  assert.deepEqual([r.code, r.hint], [code, hint], `${label ?? ""}: ${r.message}`);
  try { return JSON.parse(r.detail); } catch { return r.detail; }
};
const notFound = (r, label) => refused(r, "P0002", "not_found", label);
const invalid = (r, label) => refused(r, "22023", "invalid_request", label);
const count = async (f, table, where = "true", params = []) => (await f.db.query(`SELECT count(*)::int AS n FROM ${table} WHERE ${where}`, params)).rows[0].n;
/** A fresh YouTube link of [uid], into [list]. */
const yt = (f, uid, list = "Watch later") => () => f.link(uid, `https://www.youtube.com/watch?v=${randomUUID()}`, list);
/** [uid] confirms [n] fresh proposals made by [make]. */
const confirmMany = async (f, uid, make, n) => { for (let i = 0; i < n; i++) await f.choose(uid, make); };
/** The one rule of [uid] (asserts there is exactly one). */
const onlyRule = async (f, uid) => {
  const rules = await f.rulesOf(uid);
  assert.equal(rules.length, 1, JSON.stringify(rules.map(r => [r.label, r.state])));
  return rules[0];
};
/** The scope of a YouTube link, as the policy step computes it. */
const ytScopes = () => scopesOf("list.add_link", { url: "https://youtube.com/watch?v=x" });

// ── Schema ──────────────────────────────────────────────────────────────────────────────────────────────────────

test("catalog: the rule tables are owner-read only behind the active-account policy; every rule function is pinned, with exact EXECUTE, and compiles", () => withFixture(async f => {
  const { db } = f;
  const rls = (await db.query("SELECT relname FROM pg_class WHERE relnamespace = 'public'::regnamespace AND relname = ANY($1) AND relrowsecurity ORDER BY 1",
    [RULE_TABLES])).rows.map(r => r.relname);
  assert.deepEqual(rls, [...RULE_TABLES].sort());
  const policies = (await db.query(`SELECT tablename || ': ' || policyname || ' ' || permissive || ' ' || roles::text || ' ' || cmd AS p, qual, with_check
    FROM pg_policies WHERE schemaname = 'public' AND tablename = ANY($1) ORDER BY 1`, [RULE_TABLES])).rows;
  assert.deepEqual(policies.map(p => p.p), [
    ...RULE_TABLES.map(t => `${t}: clearlist: active account RESTRICTIVE {authenticated} ALL`),
    ...RULE_TABLES.map(t => `${t}: ${t}: owner read PERMISSIVE {authenticated} SELECT`),
  ].sort());
  for (const p of policies.filter(p => p.p.includes("owner read"))) assert.deepEqual([p.qual, p.with_check], ["(owner_id = ( SELECT auth.uid() AS uid))", null], p.p);
  for (const table of RULE_TABLES) {
    for (const priv of ["SELECT", "INSERT", "UPDATE", "DELETE", "TRUNCATE", "REFERENCES", "TRIGGER"]) {
      const has = async role => (await db.query("SELECT has_table_privilege($1, $2, $3) AS ok", [role, `public.${table}`, priv])).rows[0].ok;
      assert.equal(await has("anon"), false, `anon ${priv} ${table}`);
      assert.equal(await has("authenticated"), priv === "SELECT", `authenticated ${priv} ${table}`);
      assert.equal(await has("service_role"), ["SELECT", "INSERT", "UPDATE", "DELETE"].includes(priv), `service_role ${priv} ${table}`);
    }
  }
  assert.equal((await db.query("SELECT has_sequence_privilege('authenticated', 'public.inbox_rule_evidence_id_seq', 'USAGE') AS ok")).rows[0].ok, false);

  // Every function the file adds, and nothing else: the RPCs are SECURITY DEFINER and callable by exactly one role, the
  // hook and the internal helpers by nobody; all have an empty search_path, and every body compiles (the bootstrap
  // snapshot turns that check off).
  const fns = [...RULE_RPCS, ...RULE_SERVICE_RPCS, ...RULE_TRIGGER_FUNCTIONS, ...RULE_INTERNAL];
  const rows = (await db.query(`SELECT replace(p.oid::regprocedure::text, 'public.', '') AS fn, p.prosecdef, p.proconfig, l.lanname, p.oid
    FROM pg_proc p JOIN pg_language l ON l.oid = p.prolang
    WHERE p.pronamespace = 'public'::regnamespace AND (p.proname LIKE 'clearlist\\_inbox\\_rule\\_%' OR p.proname LIKE 'inbox\\_rule%'
      OR p.proname = 'inbox_record_rule_evidence')`)).rows;
  assert.deepEqual(rows.map(r => r.fn.replace(/, /g, ",")).sort(), fns.map(fn => fn.replace(/, /g, ",")).sort());
  await db.exec("SET check_function_bodies = on");
  const execute = async (role, oid) => (await db.query("SELECT has_function_privilege($1, $2::oid, 'EXECUTE') AS ok", [role, oid])).rows[0].ok;
  for (const r of rows) {
    const fn = r.fn.replace(/, /g, ",");
    const client = RULE_RPCS.includes(fn), service = RULE_SERVICE_RPCS.includes(fn);
    assert.deepEqual([r.prosecdef, r.proconfig], [client || service, ['search_path=""']], fn);
    assert.deepEqual([await execute("anon", r.oid), await execute("authenticated", r.oid), await execute("service_role", r.oid)], [false, client, service], fn);
    await db.query(`SELECT ${r.lanname === "plpgsql" ? "plpgsql_validator" : "fmgr_sql_validator"}($1)`, [r.oid]);
  }
  await db.exec("SET check_function_bodies = off");

  // The hook fires after a change of an action's state or payload; both tables cascade from auth.users and point at no
  // inbox row (evidence keeps its own retention, so S1-01's "nothing outside points into the inbox" still holds).
  const [trigger] = (await db.query("SELECT pg_get_triggerdef(oid) AS d FROM pg_trigger WHERE tgname = 'inbox_actions_rule_evidence'")).rows;
  assert.match(trigger.d, /AFTER UPDATE OF state, payload ON public\.inbox_actions FOR EACH ROW WHEN \(\(\(old\.state IS DISTINCT FROM new\.state\) OR \(old\.payload IS DISTINCT FROM new\.payload\)\)\) EXECUTE FUNCTION inbox_rule_evidence_hook\(\)/);
  const fks = (await db.query(`SELECT conrelid::regclass::text AS tbl, confrelid::regclass::text AS ref, confdeltype AS action FROM pg_constraint
    WHERE contype = 'f' AND conrelid::regclass::text = ANY($1) ORDER BY 1`, [RULE_TABLES])).rows;
  assert.deepEqual(fks, RULE_TABLES.map(tbl => ({ tbl, ref: "auth.users", action: "c" })).sort((a, b) => a.tbl.localeCompare(b.tbl)));
  // The daily sweep is scheduled where pg_cron exists (PGlite has the stand-in), outside the inbox-* names S1-02 owns.
  assert.deepEqual((await db.query("SELECT schedule, command FROM cron.job WHERE jobname = 'clearlist-inbox-rules-sweep'")).rows,
    [{ schedule: "17 3 * * *", command: "SELECT public.inbox_rules_sweep()" }]);
}));

test("non-destructive: the file only adds (every existing object, definition, policy and grant is unchanged)", async () => {
  const before = await tripAiFixture({ skip: [RULES_VERSION, DESTINATIONS_VERSION, REVIEWED_VERSION, UNIVERSAL_VERSION] });
  const after = await tripAiFixture();
  try {
    const [b, a] = [await catalog(before.db), await catalog(after.db)];
    assert.deepEqual([...b].filter(k => !a.has(k) && !UNIVERSAL_WIDENED.test(k)), []);
    // It replaces, drops and truncates nothing, creates no extension, and alters no existing table (inbox_actions only
    // gains a trigger).
    const sql = patch(RULES_VERSION);
    assert.doesNotMatch(sql, /CREATE EXTENSION|\bDROP\b|CREATE OR REPLACE|\bTRUNCATE\b/i);
    assert.deepEqual([...sql.matchAll(/ALTER TABLE ([\w.%]+)/g)].map(m => m[1]), ["public.%I"]);
  } finally { await before.db.close(); await after.db.close(); }
});

// ── Keys and scopes ─────────────────────────────────────────────────────────────────────────────────────────────

test("keys and scopes: SQL and rules.ts give the same host, merchant, label, scopes and learnable fields on every vector", () => withFixture(async f => {
  const sql = async (fn, ...args) => (await f.db.query(`SELECT public.${fn}(${args.map((_, i) => `$${i + 1}`).join(", ")}) AS r`, args)).rows[0].r;
  const urls = ["https://www.YouTube.com/watch?v=1", "http://user:pw@Example.COM:8080/x", "https://bbcgoodfood.com.", "https://sub.domain.co.uk/path",
    "HTTPS://WWW.EXAMPLE.TEST", "ftp://example.com", "https://bücher.de/", "https://xn--bcher-kva.de/a", "https://192.168.0.1/", "https://-bad-.com/",
    "https://a_b.com/", "https:/example.com", "https://", "not a url", "https://www./", "https://example.com#frag", "https://example.com?q=1",
    "https://a@b@c.com", "https://exa mple.com", "https://İstanbul.com", "javascript:alert(1)", "", `https://${"a".repeat(250)}.com`,
    "https://www.www.example.com", "https://EXAMPLE.com:443", "https://example.com\\@evil.test/"];
  for (const url of urls) assert.equal(hostKey(url), await sql("clearlist_inbox_rule_host", url), url);
  assert.equal(hostKey("https://www.YouTube.com/watch?v=1"), "youtube.com");
  assert.equal(hostKey("https://bücher.de/"), null);
  const names = ["Tesco", "TESCO STORES 3245", "M&S", "Café Nero", "CAFÉ NERO", "Müller", "ＴＥＳＣＯ", "ﬁsh & chips", "7", "  ", "", "Sainsbury’s",
    "日本食品", "İstanbul Kebab", "Straße", "a".repeat(150), "Tab\tShop", " Tesco  ", "\u0007Bell", `${" ".repeat(5)}${"x".repeat(120)}`, "Déjà Vu 2²",
    "Pret A Manger (Kings X)", "café", "CAFÉ"];
  for (const name of names) {
    assert.equal(merchantKey(name), await sql("clearlist_inbox_rule_merchant", name), `key ${JSON.stringify(name)}`);
    assert.equal(ruleLabel(name), await sql("clearlist_inbox_rule_label", name), `label ${JSON.stringify(name)}`);
  }
  assert.deepEqual([merchantKey("TESCO STORES 3245"), merchantKey("M&S"), merchantKey("ＴＥＳＣＯ"), merchantKey("7")], ["tescostores3245", "ms", "tesco", null]);

  const scopes = async (kind, payload, importUrl) => (await f.db.query("SELECT * FROM public.clearlist_inbox_rule_scopes($1, $2, $3)",
    [kind, payload === undefined ? null : JSON.stringify(payload), importUrl])).rows.map(r => ({ domain: r.domain, signal: r.signal, key: r.value_key, label: r.label }));
  const cases = [
    ["list.add_link", { url: "https://www.youtube.com/watch?v=1", list_hint: "Watch later" }, null],
    ["list.add_link", { url: "mailto:x@y.z" }, "https://example.test/"],
    ["receipt.create", { merchant: "Tesco Express", total_minor: 1 }, "https://shop.tesco.com/orders/1"],
    ["receipt.create", { merchant: "7" }, null],
    ["receipt.create", { merchant: 7 }, "https://shop.tesco.com/"],
    ["recipe.create", { title: "Ragu", source_url: "https://www.bbcgoodfood.com/recipes/ragu" }, "https://pinterest.com/pin/1"],
    ["recipe.create", { title: "Ragu" }, "https://pinterest.com/pin/1"],
    ["trip.add_plans", { plans: [] }, "https://www.easyjet.com/en/booking"],
    ["trip.add_plans", { plans: [] }, null],
    ["expense.create", { merchant: "Tesco" }, "https://example.test/"],
    ["list.add_link", null, null],
  ];
  for (const [kind, payload, url] of cases) assert.deepEqual(scopesOf(kind, payload, url), await scopes(kind, payload, url), `${kind} ${JSON.stringify(payload)}`);
  assert.deepEqual(scopesOf("receipt.create", { merchant: "Tesco Express" }, "https://shop.tesco.com/x"), [
    { domain: "receipt", signal: "merchant", key: "tescoexpress", label: "Tesco Express" },
    { domain: "receipt", signal: "host", key: "shop.tesco.com", label: "shop.tesco.com" }]);

  for (const [kind, payload] of [["list.add_link", { list_hint: "Watch later" }], ["list.add_link", { list_hint: "" }], ["list.add_link", { list_hint: "x".repeat(200) }],
    ["list.add_link", { list_hint: "x".repeat(201) }], ["list.add_link", { list_hint: "a\u0001b" }], ["list.add_link", { list_hint: 5 }], ["list.add_link", {}],
    ["receipt.create", { list_hint: "Watch later" }], ["list.add_link", { list_hint: "🎬".repeat(200) }]]) {
    assert.deepEqual(fieldsOf(kind, payload), await sql("clearlist_inbox_rule_fields", kind, JSON.stringify(payload)), `${kind} ${JSON.stringify(payload).slice(0, 40)}`);
  }
}));

// ── Learning from decisions ─────────────────────────────────────────────────────────────────────────────────────

test("thresholds: two choices learn nothing, the third suggests a rule, and it files by itself only from its minimum evidence with automation on", () => withFixture(async f => {
  await f.automation(owner, true);
  const make = yt(f, owner);
  await confirmMany(f, owner, make, 2);
  assert.deepEqual(await f.rulesOf(owner), []);
  const evidence = await f.evidenceOf(owner);
  assert.deepEqual(evidence.map(e => [e.kind, e.domain, e.signal, e.value_key, e.label, e.outcome, e.fields, e.supports]),
    Array(2).fill(["confirmed", "link", "host", "youtube.com", "youtube.com", "file", { list_hint: "Watch later" }, true]));

  // The third consistent choice: a learned suggestion, which needs two more before it acts.
  await f.choose(owner, make);
  let rule = await onlyRule(f, owner);
  const expires = evidence[0].decided_at.getTime() + RULE_LIMITS.windowDays * DAY;
  assert.deepEqual([rule.origin, rule.state, rule.support, rule.against, rule.needed, rule.min_evidence, rule.version, rule.outcome, rule.fields],
    ["learned", "suggested", 3, 0, 2, 5, 1, "file", { list_hint: "Watch later" }]);
  assert.equal(Date.parse(rule.expires_at), expires);
  assert.equal(rule.explanation, "Learned from 3 matching choices for links from youtube.com: file them in “Watch later”. Only a suggestion until you make "
    + `this choice twice more. It expires on ${dayOf(expires)} unless you make this choice again.`);
  // The policy step sees it as a suggestion only: the inference decides.
  const now = new Date();
  let decision = decideRules(ytScopes(), f.rulesFor ? (await f.rulesFor(owner)).rules : [], { automation: true, now });
  assert.deepEqual([decision.source, decision.automate, decision.suggestion?.state], ["inference", false, "suggested"]);

  await f.choose(owner, make);
  rule = await onlyRule(f, owner);
  assert.deepEqual([rule.state, rule.support, rule.needed], ["suggested", 4, 1]);
  assert.match(rule.explanation, /Only a suggestion until you make this choice once more\./);

  // A correction to the same target counts too (the user approved the values).
  const { action } = await f.link(owner, "https://youtube.com/shorts/1", "Music");
  ok(await f.decide(owner, action.id, "correct", 1, { ...action.payload, list_hint: "Watch later" }));
  rule = await onlyRule(f, owner);
  assert.deepEqual([rule.state, rule.support, rule.needed, rule.version], ["active", 5, 0, 1]);
  assert.equal((await f.evidenceOf(owner)).at(-1).kind, "corrected");
  assert.match(rule.explanation, /^Learned from 5 matching choices for links from youtube\.com: file them in “Watch later”\. Filed without asking while automatic filing is on\. It expires on /);
  decision = decideRules(ytScopes(), (await f.rulesFor(owner)).rules, { automation: true, now: new Date() });
  assert.deepEqual([decision.source, decision.rule.id, decision.outcome, decision.fields, decision.automate], ["learned", rule.id, "file", { list_hint: "Watch later" }, true]);
  assert.deepEqual(withRuleFields("list.add_link", { url: "https://youtube.com/x", list_hint: "Reading" }, decision), { url: "https://youtube.com/x", list_hint: "Watch later" });

  // The minimum is per rule: a rule that asks for 7 is a suggestion again until two more.
  await f.db.query("UPDATE inbox_rules SET min_evidence = 7 WHERE id = $1", [rule.id]);
  rule = await onlyRule(f, owner);
  assert.deepEqual([rule.state, rule.needed], ["suggested", 2]);
  // Other hosts learn nothing from YouTube choices, and the policy step can mark the rule used.
  assert.deepEqual(decideRules(scopesOf("list.add_link", { url: "https://vimeo.com/1" }), (await f.rulesFor(owner)).rules, { automation: true, now: new Date() }).source, "inference");
  assert.equal(await f.serviceCall("inbox_rule_used", { p_owner: owner, p_rule: rule.id }), true);
  assert.notEqual((await f.ruleRow(rule.id)).last_used_at, null);
}));

test("opt-out: without automation (the user's setting or the operator's flag) a well-evidenced learned rule stays a suggestion; an explicit one still asks", () => withFixture(async f => {
  const make = yt(f, owner);
  await confirmMany(f, owner, make, 8);
  let rule = await onlyRule(f, owner);
  assert.deepEqual([rule.state, rule.support, rule.needed], ["suggested", 8, 0]);
  assert.match(rule.explanation, /: file them in “Watch later”\. Only a suggestion while automatic filing is off\. It expires on /);
  let read = await f.rulesFor(owner);
  assert.equal(read.automation, false);
  let decision = decideRules(ytScopes(), read.rules, { automation: read.automation, now: new Date() });
  assert.deepEqual([decision.source, decision.automate, decision.rule, decision.suggestion.rule.id], ["inference", false, null, rule.id]);
  // The inference's own target stands: a suggestion changes nothing.
  assert.deepEqual(withRuleFields("list.add_link", { list_hint: "Reading" }, decision), { list_hint: "Reading" });

  // The user's opt-in alone isn't enough while the operator's flag is off, nor the flag alone.
  await f.automation(owner, true, { flag: false });
  assert.equal((await onlyRule(f, owner)).state, "suggested");
  await f.automation(owner, false, { flag: true });
  assert.equal((await onlyRule(f, owner)).state, "suggested");
  // Both on: it acts. Off again: back to a suggestion, without losing any evidence.
  await f.automation(owner, true);
  assert.equal((await onlyRule(f, owner)).state, "active");
  assert.equal(decideRules(ytScopes(), (await f.rulesFor(owner)).rules, { automation: true, now: new Date() }).source, "learned");
  await f.automation(owner, false);
  rule = await onlyRule(f, owner);
  assert.deepEqual([rule.state, rule.support], ["suggested", 8]);

  // An explicit rule applies its target without automation, but never files by itself.
  rule = ok(await f.edit(owner, rule.id, rule.version, {})).rule;
  assert.deepEqual([rule.origin, rule.state], ["explicit", "active"]);
  assert.match(rule.explanation, /^Your rule for links from youtube\.com: file them in “Watch later”\. You still confirm each one while automatic filing is off\. It expires on /);
  decision = decideRules(ytScopes(), (await f.rulesFor(owner)).rules, { automation: false, now: new Date() });
  assert.deepEqual([decision.source, decision.automate, decision.fields], ["explicit", false, { list_hint: "Watch later" }]);
  assert.deepEqual(withRuleFields("list.add_link", { list_hint: "Reading" }, decision), { list_hint: "Watch later" });
}));

test("an unconfirmed inference is never a preference: auto-filed, undecided and worker-changed actions record nothing, and a decision on a model's reading never supports a rule", () => withFixture(async f => {
  const device = randomUUID();
  // Filed by the policy, then applied by a device: nobody chose it.
  for (let i = 0; i < 4; i++) {
    const { action } = await f.propose(owner, { url: `https://www.youtube.com/watch?v=${i}`, payload: { url: `https://www.youtube.com/watch?v=${i}`, list_hint: "Watch later" },
      state: "approved", policy: "auto" });
    ok(await f.claim(owner, action.id, device));
    ok(await f.ack(owner, action.id, device, {}));
  }
  // Proposals nobody decided, and the worker (the service role) or an operator changing actions.
  const undecided = [];
  for (let i = 0; i < 4; i++) undecided.push((await yt(f, owner)()).action);
  await f.service("UPDATE inbox_actions SET state = 'approved', version = version + 1 WHERE id = $1", [undecided[0].id]);
  await f.service("UPDATE inbox_actions SET state = 'superseded', version = version + 1 WHERE id = $1", [undecided[1].id]);
  await f.db.query("UPDATE inbox_actions SET state = 'dismissed', version = version + 1 WHERE id = $1", [undecided[2].id]);
  assert.equal(await count(f, "inbox_rule_evidence"), 0);
  assert.deepEqual(await f.rulesOf(owner), []);

  // Dismissing a receipt the model read: the merchant is the model's unconfirmed reading, so it only ever counts against.
  for (let i = 0; i < 6; i++) await f.choose(owner, () => f.receipt(owner, "Tesco"), "dismiss");
  let evidence = await f.evidenceOf(owner);
  assert.deepEqual(evidence.map(e => [e.kind, e.signal, e.value_key, e.outcome, e.supports]), Array(6).fill(["dismissed", "merchant", "tesco", "dismiss", false]));
  assert.deepEqual(await f.rulesOf(owner), []);
  // The same dismissals of a deterministic reading are facts, and teach.
  for (let i = 0; i < 3; i++) await f.choose(owner, () => f.receipt(owner, "Lidl", { extraction: "det" }), "dismiss");
  let rule = await onlyRule(f, owner);
  assert.deepEqual([rule.label, rule.outcome, rule.state, rule.support], ["Lidl", "dismiss", "suggested", 3]);
  // Confirming a model-read receipt is the user approving the values: it supports.
  for (let i = 0; i < 3; i++) await f.choose(owner, () => f.receipt(owner, "Aldi"));
  assert.deepEqual((await f.rulesOf(owner)).map(r => [r.label, r.outcome, r.support]).sort(), [["Aldi", "file", 3], ["Lidl", "dismiss", 3]]);

  // rules.ts records the same.
  const aldi = await f.receipt(owner, "Aldi");
  assert.deepEqual(evidenceFor("dismissed", aldi.action, { extraction: "model" }).map(e => e.supports), [false]);
  assert.deepEqual(evidenceFor("dismissed", aldi.action, { extraction: "det" }).map(e => e.supports), [true]);
  assert.deepEqual(evidenceFor("confirmed", aldi.action, { extraction: "model" }).map(e => [e.outcome, e.supports]), [["file", true]]);
  assert.deepEqual(evidenceFor("undone", aldi.action, { extraction: "det" }).map(e => [e.outcome, e.supports]), [["undo", false]]);

  // Sending an approval back to review withdraws it: its evidence goes.
  const { action } = await f.receipt(owner, "Aldi");
  const confirmed = ok(await f.decide(owner, action.id, "confirm", 1)).action;
  assert.equal(await count(f, "inbox_rule_evidence", "action_id = $1", [action.id]), 1);
  ok(await f.decide(owner, action.id, "needs_review", confirmed.version));
  assert.equal(await count(f, "inbox_rule_evidence", "action_id = $1", [action.id]), 0);
  // And a decision on the same action replaces the earlier one: it counts once.
  const again = ok(await f.decide(owner, action.id, "dismiss", confirmed.version + 1)).action;
  evidence = await f.evidenceOf(owner);
  assert.deepEqual(evidence.filter(e => e.action_id === action.id).map(e => e.kind), ["dismissed"]);
  assert.equal(again.state, "dismissed");
}));

test("learning never blocks a decision: if recording fails, the decision still lands and nothing half-written is kept", () => withFixture(async f => {
  await f.db.query("ALTER TABLE inbox_rule_evidence ADD CONSTRAINT test_refuse_all CHECK (false) NOT VALID");
  try {
    const { action } = await yt(f, owner)();
    const r = ok(await f.decide(owner, action.id, "confirm", 1));
    assert.equal(r.action.state, "approved");
    assert.equal(await count(f, "inbox_rule_evidence"), 0);
  } finally {
    await f.db.query("ALTER TABLE inbox_rule_evidence DROP CONSTRAINT test_refuse_all");
  }
  // The service function itself refuses nonsense, and records nothing for an unknown action.
  await assert.rejects(f.serviceCall("inbox_record_rule_evidence", { p_action: randomUUID(), p_kind: "liked" }), e => e.hint === "invalid_request");
  assert.equal(await f.serviceCall("inbox_record_rule_evidence", { p_action: randomUUID(), p_kind: "confirmed" }), 0);
}));

test("conflict: a choice against a rule pauses it, three consistent new choices re-learn a learned rule, an undo counts against, and an explicit rule never changes by itself", () => withFixture(async f => {
  await f.automation(owner, true);
  await confirmMany(f, owner, yt(f, owner), 5);
  let rule = await onlyRule(f, owner);
  assert.equal(rule.state, "active");

  // One correction to another list pauses it.
  const correctTo = async list => {
    const { action } = await yt(f, owner)();
    ok(await f.decide(owner, action.id, "correct", 1, { ...action.payload, list_hint: list }));
  };
  await correctTo("Music");
  rule = await onlyRule(f, owner);
  assert.deepEqual([rule.state, rule.support, rule.against, rule.version], ["conflict", 5, 1, 1]);
  assert.notEqual(rule.conflict_since, null);
  assert.equal(rule.explanation, "Learned from 5 matching choices for links from youtube.com: file them in “Watch later”. "
    + "Paused: 1 choice went against it. Edit or reset it to use it again.");
  let decision = decideRules(ytScopes(), (await f.rulesFor(owner)).rules, { automation: true, now: new Date() });
  assert.deepEqual([decision.source, decision.automate, decision.suggestion.state], ["inference", false, "conflict"]);

  // Two in a row isn't a run yet; the third re-learns: the new target, counted from the run, a suggestion again.
  await correctTo("Music");
  assert.deepEqual([(await onlyRule(f, owner)).state, (await onlyRule(f, owner)).against], ["conflict", 2]);
  await correctTo("Music");
  rule = await onlyRule(f, owner);
  assert.deepEqual([rule.origin, rule.state, rule.fields, rule.support, rule.against, rule.version], ["learned", "suggested", { list_hint: "Music" }, 3, 0, 2]);

  // An undo of something filed counts against it, even when the policy filed it.
  const device = randomUUID();
  const { action } = await f.propose(owner, { url: "https://youtube.com/watch?v=u", payload: { url: "https://youtube.com/watch?v=u", list_hint: "Music" },
    state: "approved", policy: "auto" });
  ok(await f.claim(owner, action.id, device));
  const applied = ok(await f.ack(owner, action.id, device, {})).action;
  ok(await f.undo(owner, action.id, applied.version));
  rule = await onlyRule(f, owner);
  assert.deepEqual([rule.state, rule.against], ["conflict", 1]);
  assert.deepEqual((await f.evidenceOf(owner)).at(-1), { ...(await f.evidenceOf(owner)).at(-1), kind: "undone", outcome: "undo", supports: false });

  // Stated by the user, it holds: three choices for another list pause it but never change it.
  rule = ok(await f.edit(owner, rule.id, rule.version, {})).rule;
  assert.deepEqual([rule.origin, rule.state, rule.against, rule.fields], ["explicit", "active", 0, { list_hint: "Music" }]);
  for (let i = 0; i < 3; i++) await correctTo("Reading");
  const after = await onlyRule(f, owner);
  assert.deepEqual([after.origin, after.state, after.fields, after.against, after.version], ["explicit", "conflict", { list_hint: "Music" }, 3, rule.version]);
  assert.match(after.explanation, /^Your rule for links from youtube\.com: file them in “Music”\. Paused: 3 choices went against it\./);
  // Confirming it again (the user resolves the conflict) counts from now.
  assert.equal(ok(await f.edit(owner, after.id, after.version, {})).rule.state, "active");
}));

test("precedence: an active explicit rule beats a verified learned rule, which beats the inference; rules that disagree at one level abstain", () => withFixture(async f => {
  await f.automation(owner, true);
  // Receipts from Tesco's online shop, read deterministically, dismissed five times: learned dismissals for the
  // merchant and for the host.
  const tesco = () => f.receipt(owner, "Tesco", { extraction: "det", sourceUrl: "https://shop.tesco.com/orders/1" });
  for (let i = 0; i < 5; i++) await f.choose(owner, tesco, "dismiss");
  assert.deepEqual((await f.rulesOf(owner)).map(r => [r.signal, r.origin, r.outcome, r.state]).sort(),
    [["host", "learned", "dismiss", "active"], ["merchant", "learned", "dismiss", "active"]]);
  const scopes = scopesOf("receipt.create", { merchant: "TESCO" }, "https://www.shop.tesco.com/orders/2");
  let decision = decideRules(scopes, (await f.rulesFor(owner)).rules, { automation: true, now: new Date() });
  // A learned dismissal decides the target but is never done for the user.
  assert.deepEqual([decision.source, decision.outcome, decision.automate, decision.rule.signal], ["learned", "dismiss", false, "merchant"]);

  // The user says otherwise for Tesco: an explicit rule from one of the receipts beats both learned rules.
  const { action } = await tesco();
  const stated = ok(await f.fromAction(owner, action.id, "file", {})).rule;
  assert.deepEqual([stated.origin, stated.signal, stated.value_key, stated.label, stated.state], ["explicit", "merchant", "tesco", "Tesco", "active"]);
  decision = decideRules(scopes, (await f.rulesFor(owner)).rules, { automation: true, now: new Date() });
  assert.deepEqual([decision.source, decision.rule.id, decision.outcome, decision.automate], ["explicit", stated.id, "file", true]);
  assert.equal(decision.explanation, "Your rule for receipts from Tesco: file them. Filed without asking while automatic filing is on.");

  // Its own rule turned off, the learned host rule decides again; without automation it is only a suggestion.
  ok(await f.disable(owner, stated.id, stated.version));
  decision = decideRules(scopes, (await f.rulesFor(owner)).rules, { automation: true, now: new Date() });
  assert.deepEqual([decision.source, decision.rule.signal, decision.outcome], ["learned", "host", "dismiss"]);
  await f.automation(owner, false);
  decision = decideRules(scopes, (await f.rulesFor(owner)).rules, { automation: false, now: new Date() });
  assert.deepEqual([decision.source, decision.suggestion.rule.signal], ["inference", "host"]);
  // A receipt no rule covers is the inference's alone.
  decision = decideRules(scopesOf("receipt.create", { merchant: "Lidl" }, null), (await f.rulesFor(owner)).rules, { automation: true, now: new Date() });
  assert.deepEqual([decision.source, decision.suggestion, decision.explanation], ["inference", null, "No rule applies, so this was proposed from the item itself."]);

  // The engine alone, every level: explicit > learned > inference, specific before broad, disagreement abstains.
  const now = new Date();
  const later = new Date(now.getTime() + 30 * DAY).toISOString();
  const base = { domain: "receipt", label: "x", fields: {}, min_evidence: 5, support: 5, against: 0, conflict_since: null, last_evidence_at: null,
    expires_at: later, disabled_at: null };
  const rule = (id, over) => ({ ...base, id, ...over });
  const s = scopesOf("receipt.create", { merchant: "Tesco" }, "https://tesco.com/");
  const explicitHost = rule("a", { origin: "explicit", signal: "host", value_key: "tesco.com", outcome: "file" });
  const learnedMerchant = rule("b", { origin: "learned", signal: "merchant", value_key: "tesco", outcome: "dismiss" });
  assert.equal(decideRules(s, [learnedMerchant, explicitHost], { automation: true, now }).rule.id, "a");
  assert.equal(decideRules(s, [learnedMerchant, { ...explicitHost, against: 1 }], { automation: true, now }).rule.id, "b");
  assert.equal(decideRules(s, [learnedMerchant, { ...explicitHost, expires_at: now.toISOString() }], { automation: true, now }).rule.id, "b");
  assert.equal(decideRules(s, [learnedMerchant, explicitHost], { automation: false, now }).rule.id, "a");
  assert.equal(decideRules(s, [learnedMerchant], { automation: false, now }).source, "inference");
  const explicitMerchant = rule("c", { origin: "explicit", signal: "merchant", value_key: "tesco", outcome: "file" });
  assert.equal(decideRules(s, [explicitHost, explicitMerchant], { automation: true, now }).rule.id, "c", "the more specific signal first");
  const clash = decideRules(s, [explicitHost, { ...explicitMerchant, outcome: "dismiss" }], { automation: true, now });
  assert.deepEqual([clash.source, clash.rule, clash.automate, clash.conflict.map(r => r.id)], ["inference", null, false, ["c", "a"]]);
  assert.equal(clash.explanation, "Your rules for receipts from x and receipts from x disagree, so this needs you.");
  assert.deepEqual(withRuleFields("receipt.create", { merchant: "Tesco" }, clash), { merchant: "Tesco" });
  // Another account's rule for the same key is never passed in; a rule of another domain never matches.
  assert.equal(decideRules(s, [{ ...explicitHost, domain: "link" }], { automation: true, now }).source, "inference");
}));

// ── Expiry, retention, reset ────────────────────────────────────────────────────────────────────────────────────

test("expiry: a learned rule lapses 180 days after its third most recent supporting choice, an explicit one 180 days after it was stated; the sweep keeps retention", () => withFixture(async f => {
  await confirmMany(f, owner, yt(f, owner), 3);
  let rule = await onlyRule(f, owner);
  await f.travel(owner, 179);
  assert.equal((await onlyRule(f, owner)).state, "suggested");
  await f.travel(owner, 2);
  rule = await onlyRule(f, owner);
  assert.equal(rule.state, "expired");
  assert.equal(rule.explanation, "Learned from 3 matching choices for links from youtube.com: file them in “Watch later”. "
    + "Expired: fewer than 3 matching choices in the last 180 days.");
  assert.equal(decideRules(ytScopes(), (await f.rulesFor(owner)).rules, { automation: true, now: new Date() }).suggestion, null);

  // One new choice doesn't revive it (the old ones are outside the window); three do.
  await f.choose(owner, yt(f, owner));
  assert.deepEqual([(await onlyRule(f, owner)).state, (await onlyRule(f, owner)).support], ["expired", 1]);
  await confirmMany(f, owner, yt(f, owner), 2);
  assert.deepEqual([(await onlyRule(f, owner)).state, (await onlyRule(f, owner)).support, (await onlyRule(f, owner)).id], ["suggested", 3, rule.id]);

  // The sweep deletes evidence outside the window and the learned rules nothing supports any more.
  await f.travel(owner, 200);
  await confirmMany(f, owner, () => f.link(owner, `https://vimeo.com/${randomUUID()}`, "Films"), 1);
  assert.deepEqual(await f.serviceCall("inbox_rules_sweep"), { evidence: 6, refreshed: 1, rules: 1 });
  assert.deepEqual(await f.rulesOf(owner), []);
  assert.equal(await count(f, "inbox_rule_evidence", "owner_id = $1", [owner]), 1);

  // Explicit: 180 days after it was stated, then confirmed again.
  await confirmMany(f, owner, yt(f, owner), 3);
  rule = ok(await f.edit(owner, (await onlyRule(f, owner)).id, 1, { fields: { list_hint: "Later" } })).rule;
  const stated = Date.parse(rule.expires_at) - RULE_LIMITS.windowDays * DAY;
  assert.ok(Math.abs(stated - Date.now()) < 60000);
  await f.travel(owner, 181);
  rule = await onlyRule(f, owner);
  assert.equal(rule.state, "expired");
  assert.equal(rule.explanation, `Your rule for links from youtube.com: file them in “Later”. Expired on ${dayOf(rule.expires_at)}: confirm it to use it again.`);
  rule = ok(await f.edit(owner, rule.id, rule.version, {})).rule;
  assert.equal(rule.state, "active");

  // Retention: a rule turned off is kept a year (it stops the scope being suggested again), then deleted, as is an
  // explicit rule a year past its expiry.
  const off = ok(await f.disable(owner, rule.id, rule.version)).rule;
  await f.travel(owner, 364);
  assert.equal((await f.serviceCall("inbox_rules_sweep")).rules, 0);
  assert.equal((await onlyRule(f, owner)).id, off.id);
  await f.travel(owner, 2);
  assert.equal((await f.serviceCall("inbox_rules_sweep")).rules, 1);
  assert.deepEqual(await f.rulesOf(owner), []);
  await confirmMany(f, owner, () => f.receipt(owner, "Lidl"), 3);
  const lidl = await onlyRule(f, owner);
  ok(await f.edit(owner, lidl.id, lidl.version, {}));
  await f.travel(owner, 180 + 364);
  assert.equal((await f.serviceCall("inbox_rules_sweep")).rules, 0);
  await f.travel(owner, 2);
  assert.equal((await f.serviceCall("inbox_rules_sweep")).rules, 1);
}));

test("reset and disable: a reset forgets a rule and its evidence so learning starts over; reset-all forgets everything; a disabled rule isn't used or suggested again", () => withFixture(async f => {
  await confirmMany(f, owner, yt(f, owner), 3);
  await confirmMany(f, owner, () => f.receipt(owner, "Tesco"), 3);
  let rule = (await f.rulesOf(owner)).find(r => r.signal === "host");

  // Disable: kept, not used, not re-suggested however often the choice is made; asking again changes nothing.
  refused(await f.disable(owner, rule.id, rule.version + 1), "P0001", "stale_version");
  rule = ok(await f.disable(owner, rule.id, rule.version)).rule;
  assert.deepEqual([rule.state, rule.version, rule.explanation.endsWith("Turned off: it isn't used or suggested.")], ["disabled", 2, true]);
  assert.equal(ok(await f.disable(owner, rule.id, rule.version)).rule.version, 2);
  await confirmMany(f, owner, yt(f, owner, "Music"), 3);
  rule = (await f.rulesOf(owner)).find(r => r.signal === "host");
  assert.deepEqual([rule.state, rule.fields, rule.origin, rule.version], ["disabled", { list_hint: "Watch later" }, "learned", 2]);
  assert.equal(decideRules(ytScopes(), (await f.rulesFor(owner)).rules, { automation: true, now: new Date() }).suggestion, null);
  rule = ok(await f.disable(owner, rule.id, rule.version, false)).rule;
  assert.deepEqual([rule.state, rule.version], ["conflict", 3]);

  // Reset one: the rule and its scope's evidence go (the receipt's stay); two new choices learn nothing, the third does.
  refused(await f.reset(owner, rule.id, 1), "P0001", "stale_version");
  const evidenceBefore = await count(f, "inbox_rule_evidence", "owner_id = $1", [owner]);
  assert.deepEqual(ok(await f.reset(owner, rule.id, rule.version)), { rule_id: rule.id, evidence: 6 });
  assert.equal(await count(f, "inbox_rule_evidence", "owner_id = $1", [owner]), evidenceBefore - 6);
  assert.deepEqual((await f.rulesOf(owner)).map(r => r.label), ["Tesco"]);
  notFound(await f.reset(owner, rule.id, rule.version), "a repeat");
  await confirmMany(f, owner, yt(f, owner, "Music"), 2);
  assert.deepEqual((await f.rulesOf(owner)).map(r => r.label), ["Tesco"]);
  await f.choose(owner, yt(f, owner, "Music"));
  const fresh = (await f.rulesOf(owner)).find(r => r.signal === "host");
  assert.notEqual(fresh.id, rule.id);
  assert.deepEqual([fresh.state, fresh.support, fresh.fields], ["suggested", 3, { list_hint: "Music" }]);

  // Reset all: nothing of hers is left; Xavi's are untouched.
  await confirmMany(f, other, yt(f, other), 3);
  assert.deepEqual(ok(await f.resetAll(owner)), { rules: 2, evidence: 6 });
  assert.deepEqual([await count(f, "inbox_rules", "owner_id = $1", [owner]), await count(f, "inbox_rule_evidence", "owner_id = $1", [owner])], [0, 0]);
  assert.deepEqual([await count(f, "inbox_rules", "owner_id = $1", [other]), await count(f, "inbox_rule_evidence", "owner_id = $1", [other])], [1, 3]);
  // Every change the user made is in the audit trail, with ids and counts only.
  const events = (await f.db.query("SELECT event, detail FROM inbox_events WHERE owner_id = $1 AND event LIKE 'rule%' ORDER BY id", [owner])).rows;
  assert.deepEqual(events.map(e => e.event), ["rule.disabled", "rule.enabled", "rule.reset", "rules.reset"]);
  assert.deepEqual(events.map(e => Object.keys(e.detail).sort()), [["rule_id", "version"], ["rule_id", "version"], ["evidence", "rule_id"], ["evidence", "rules"]]);
  assert.equal(JSON.stringify(events).includes("youtube"), false);
}));

test("edit and from-action: the user's statement makes a rule explicit; changes are checked per domain and versions are optimistic", () => withFixture(async f => {
  await confirmMany(f, owner, yt(f, owner), 3);
  const rule = await onlyRule(f, owner);
  for (const [changes, label] of [[null, "null"], [[], "array"], [{ colour: "red" }, "unknown key"], [{ outcome: "maybe" }, "outcome"],
    [{ outcome: 1 }, "outcome type"], [{ fields: [] }, "fields array"], [{ fields: { list: "x" } }, "unknown field"], [{ fields: { list_hint: "" } }, "empty"],
    [{ fields: { list_hint: "x".repeat(201) } }, "long"], [{ fields: { list_hint: "a\nb" } }, "control"], [{ outcome: "dismiss", fields: { list_hint: "x" } }, "dismiss with fields"]]) {
    invalid(await f.edit(owner, rule.id, rule.version, changes), label);
  }
  invalid(await f.edit(owner, null, 1, {}), "no rule");
  notFound(await f.edit(owner, randomUUID(), 1, {}), "ghost");
  assert.deepEqual(refused(await f.edit(owner, rule.id, 9, {}), "P0001", "stale_version"), { version: 1, state: "suggested" });
  assert.equal((await f.ruleRow(rule.id)).version, 1);

  let edited = ok(await f.edit(owner, rule.id, 1, { fields: { list_hint: "Later" } })).rule;
  assert.deepEqual([edited.origin, edited.state, edited.fields, edited.version, edited.support, edited.needed], ["explicit", "active", { list_hint: "Later" }, 2, 0, 0]);
  edited = ok(await f.edit(owner, rule.id, 2, { outcome: "dismiss" })).rule;
  assert.deepEqual([edited.outcome, edited.fields], ["dismiss", {}]);
  assert.match(edited.explanation, /^Your rule for links from youtube\.com: dismiss them\. Shown as a suggestion: nothing is dismissed for you\. It expires on /);
  edited = ok(await f.edit(owner, rule.id, 3, { outcome: "file", fields: { list_hint: "Watch later" } })).rule;
  assert.deepEqual([edited.outcome, edited.fields, edited.version], ["file", { list_hint: "Watch later" }, 4]);
  // A receipt's rule can learn no field.
  await confirmMany(f, owner, () => f.receipt(owner, "Tesco"), 3);
  const tescoRule = (await f.rulesOf(owner)).find(r => r.signal === "merchant");
  invalid(await f.edit(owner, tescoRule.id, 1, { fields: { list_hint: "x" } }), "receipt fields");

  // From an action: the server derives the scope; an action with nothing to match, another's, or bad fields is refused.
  const { action: tesco } = await f.receipt(owner, "TESCO", { sourceUrl: "https://shop.tesco.com/" });
  let made = ok(await f.fromAction(owner, tesco.id, "dismiss")).rule;
  assert.deepEqual([made.id, made.origin, made.signal, made.label, made.outcome, made.version], [tescoRule.id, "explicit", "merchant", "TESCO", "dismiss", 2]);
  ok(await f.disable(owner, made.id, made.version));
  made = ok(await f.fromAction(owner, tesco.id, "file", {})).rule;
  assert.deepEqual([made.state, made.disabled_at], ["active", null], "stating it again turns it back on");
  const { action: trip } = await f.propose(owner, { kind: "trip.add_plans", payload: { plans: [{ kind: "flight", title: "LHR to FCO" }] } });
  refused(await f.fromAction(owner, trip.id, "file"), "P0001", "no_scope");
  const { action: easyjet } = await f.propose(owner, { kind: "trip.add_plans", sourceUrl: "https://www.easyjet.com/booking/1",
    payload: { plans: [{ kind: "flight", title: "LGW to BCN" }] } });
  const flights = ok(await f.fromAction(owner, easyjet.id, "file")).rule;
  assert.deepEqual([flights.domain, flights.signal, flights.label], ["booking", "host", "easyjet.com"]);
  invalid(await f.fromAction(owner, easyjet.id, "file", { list_hint: "x" }), "booking fields");
  invalid(await f.fromAction(owner, easyjet.id, "archive"), "outcome");
  const { action: xavis } = await yt(f, other)();
  notFound(await f.fromAction(owner, xavis.id, "file"), "another's action");
  assert.deepEqual((await f.db.query("SELECT event FROM inbox_events WHERE owner_id = $1 AND event LIKE 'rule%' ORDER BY id", [owner])).rows.map(r => r.event),
    ["rule.edited", "rule.edited", "rule.edited", "rule.stated", "rule.disabled", "rule.stated", "rule.stated"]);
}));

// ── SQL and rules.ts agree ──────────────────────────────────────────────────────────────────────────────────────

test("explanations: SQL and rules.ts give every state, need and explanation word for word", () => withFixture(async f => {
  const now = new Date(Date.UTC(2027, 2, 14, 12, 0, 0));
  const at = days => new Date(now.getTime() + days * DAY).toISOString();
  const kinds = [
    { origin: "learned", support: 3, min_evidence: 5, expires_at: at(30) },
    { origin: "learned", support: 4, min_evidence: 5, expires_at: at(1) },
    { origin: "learned", support: 1, min_evidence: 5, expires_at: at(2) },
    { origin: "learned", support: 3, min_evidence: 9, expires_at: at(2) },
    { origin: "learned", support: 5, min_evidence: 5, expires_at: at(100) },
    { origin: "learned", support: 12, min_evidence: 5, expires_at: at(0.5) },
    { origin: "learned", support: 2, min_evidence: 5, expires_at: null },
    { origin: "learned", support: 0, min_evidence: 5, expires_at: at(-3) },
    { origin: "learned", support: 6, against: 1, conflict_since: at(-1), min_evidence: 5, expires_at: at(40) },
    { origin: "learned", support: 6, against: 4, conflict_since: at(-1), min_evidence: 5, expires_at: at(40) },
    { origin: "learned", support: 6, min_evidence: 5, expires_at: at(40), disabled_at: at(-2) },
    { origin: "explicit", support: 0, min_evidence: 5, expires_at: at(179) },
    { origin: "explicit", support: 2, min_evidence: 5, expires_at: at(-1) },
    { origin: "explicit", support: 0, min_evidence: 5, expires_at: null },
    { origin: "explicit", support: 1, against: 1, conflict_since: at(-1), min_evidence: 5, expires_at: at(10) },
    { origin: "explicit", support: 1, min_evidence: 5, expires_at: at(10), disabled_at: at(-1) },
  ];
  const targets = [["link", "host", "youtube.com", "youtube.com", "file", { list_hint: "Watch “later”" }], ["link", "host", "vimeo.com", "vimeo.com", "dismiss", {}],
    ["receipt", "merchant", "cafénero", "Café Nero", "file", {}], ["recipe", "host", "bbcgoodfood.com", "bbcgoodfood.com", "file", {}],
    ["booking", "host", "easyjet.com", "easyjet.com", "dismiss", {}]];
  let n = 0;
  for (const k of kinds) {
    for (const [domain, signal, key, label, outcome, fields] of targets) {
      await f.db.query(`INSERT INTO inbox_rules (owner_id, origin, domain, signal, value_key, label, outcome, fields, min_evidence, counted_from, support,
        against, conflict_since, expires_at, disabled_at) VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10, $11, $12, $13, $14, $15)`,
        [owner, k.origin, domain, signal, `${key}${n++}`.replace(/(\d+)$/, m => signal === "host" ? `.x${m}` : m), label, outcome, JSON.stringify(fields), k.min_evidence,
          at(-10), k.support, k.against ?? 0, k.conflict_since ?? null, k.expires_at, k.disabled_at ?? null]);
    }
  }
  const states = new Set();
  for (const automation of [true, false]) {
    const { rows } = await f.db.query("SELECT public.clearlist_inbox_rule_view(r, $1, $2) AS v FROM inbox_rules r WHERE owner_id = $3 ORDER BY r.id",
      [automation, now.toISOString(), owner]);
    assert.equal(rows.length, kinds.length * targets.length);
    for (const { v } of rows) {
      const ctx = { automation, now };
      assert.equal(v.state, ruleState(v, ctx), `${v.origin} ${v.support}/${v.min_evidence} ${automation}`);
      assert.equal(v.explanation, explainRule(v, ctx));
      assert.equal(v.needed, v.origin === "learned" ? Math.max(v.min_evidence - v.support, 0) : 0);
      states.add(`${v.origin}:${v.state}`);
    }
  }
  assert.deepEqual([...states].sort(), ["explicit:active", "explicit:conflict", "explicit:disabled", "explicit:expired", "learned:active",
    "learned:conflict", "learned:disabled", "learned:expired", "learned:suggested"]);
}));

test("learning: on random decision histories SQL and rules.ts learn the same rule, with the same counts, conflict and expiry", () => withFixture(async f => {
  // A seeded generator, so a failure replays.
  let seed = 20261218;
  const rand = () => { seed = (seed + 0x6D2B79F5) | 0; let t = Math.imul(seed ^ (seed >>> 15), 1 | seed); t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t; return ((t ^ (t >>> 14)) >>> 0) / 4294967296; };
  const pick = list => list[Math.floor(rand() * list.length)];
  const now = new Date(Date.UTC(2027, 5, 1, 9, 30, 0, 123));
  const TARGETS = [["file", { list_hint: "Watch later" }], ["file", { list_hint: "Music" }], ["file", {}], ["dismiss", {}]];
  const counts = { create: 0, relearn: 0, none: 0, rule: 0, conflict: 0 };
  for (let scenario = 0; scenario < 240; scenario++) {
    const key = `s${scenario}.test`;
    // Decisions spread over the last 400 days, distinct milliseconds, mostly one target so runs form.
    const favourite = pick(TARGETS);
    const times = new Set();
    while (times.size < 1 + Math.floor(rand() * 11)) times.add(now.getTime() - Math.floor(rand() * (rand() < 0.7 ? 200 : 400) * DAY));
    for (const t of [...times].sort((a, b) => a - b)) {
      const roll = rand();
      const [outcome, fields] = roll < 0.12 ? ["undo", {}] : roll < 0.7 ? favourite : pick(TARGETS);
      const supports = outcome !== "undo" && rand() < 0.85;
      const kind = outcome === "undo" ? "undone" : outcome === "dismiss" ? "dismissed" : "confirmed";
      await f.db.query(`INSERT INTO inbox_rule_evidence (owner_id, action_id, kind, domain, signal, value_key, label, outcome, fields, supports, decided_at)
        VALUES ($1, $2, $3, 'link', 'host', $4, $5, $6, $7, $8, $9)`, [owner, randomUUID(), kind, key, `${key} ${t}`, outcome, JSON.stringify(fields), supports, new Date(t).toISOString()]);
    }
    // Sometimes a rule already exists: learned, learned but turned off, or explicit, counting from some point.
    const shape = rand();
    let rule = null;
    if (shape > 0.4) {
      const [outcome, fields] = pick(TARGETS);
      rule = { origin: shape > 0.8 ? "explicit" : "learned", outcome, fields, disabled_at: shape > 0.7 && shape <= 0.8 ? new Date(now.getTime() - DAY).toISOString() : null,
        counted_from: new Date(now.getTime() - Math.floor(rand() * 300) * DAY).toISOString() };
      await f.db.query(`INSERT INTO inbox_rules (owner_id, origin, domain, signal, value_key, label, outcome, fields, counted_from, disabled_at)
        VALUES ($1, $2, 'link', 'host', $3, $3, $4, $5, $6, $7)`, [owner, rule.origin, key, rule.outcome, JSON.stringify(rule.fields), rule.counted_from, rule.disabled_at]);
    }
    const evidence = (await f.db.query("SELECT id::int, kind, domain, signal, value_key, label, outcome, fields, supports, decided_at FROM inbox_rule_evidence WHERE value_key = $1",
      [key])).rows.map(e => ({ ...e, decided_at: e.decided_at.toISOString() }));
    await f.db.query("SELECT public.clearlist_inbox_rule_learn($1, 'link', 'host', $2, $3)", [owner, key, now.toISOString()]);
    const [row] = (await f.db.query("SELECT * FROM inbox_rules WHERE owner_id = $1 AND value_key = $2", [owner, key])).rows;

    const learned = learn(evidence, rule, now);
    counts[learned.change]++;
    const label = `scenario ${scenario}: ${JSON.stringify({ rule, learned, evidence: evidence.map(e => [e.outcome, e.fields.list_hint ?? "", e.supports, e.decided_at]) })}`;
    let expected = rule;
    if (learned.change !== "none") expected = { origin: rule?.origin ?? "learned", disabled_at: rule?.disabled_at ?? null, outcome: learned.outcome, fields: learned.fields, counted_from: learned.counted_from };
    if (!expected) { assert.equal(row, undefined, label); continue; }
    counts.rule++;
    const summary = summarise(expected, evidence, now);
    if (summary.against > 0) counts.conflict++;
    const ms = v => v === null ? null : new Date(v).getTime();
    assert.deepEqual({
      origin: row.origin, outcome: row.outcome, fields: row.fields, counted_from: ms(row.counted_from), version: row.version,
      support: row.support, against: row.against, conflict_since: ms(row.conflict_since), last_evidence_at: ms(row.last_evidence_at), expires_at: ms(row.expires_at),
    }, {
      origin: expected.origin, outcome: expected.outcome, fields: expected.fields, counted_from: ms(expected.counted_from), version: learned.change === "relearn" ? 2 : 1,
      support: summary.support, against: summary.against, conflict_since: ms(summary.conflict_since), last_evidence_at: ms(summary.last_evidence_at), expires_at: ms(summary.expires_at),
    }, label);
  }
  // The histories exercised every branch.
  for (const [k, n] of Object.entries(counts)) assert.ok(n >= 5, `${k}: ${n} ${JSON.stringify(counts)}`);
}));

// ── Tenancy and deletion ────────────────────────────────────────────────────────────────────────────────────────

test("cross-tenant: each of the 9 callers sees and changes only their own rules and evidence, and one account's choices never teach another's", () => withFixture(async f => {
  await confirmMany(f, owner, yt(f, owner), 3);
  // Xavi makes the opposite choice for the same host: his rule is his, and Olive's is unchanged.
  await confirmMany(f, other, yt(f, other, "Music"), 3);
  const olive = await onlyRule(f, owner), xavi = await onlyRule(f, other);
  assert.deepEqual([olive.fields, olive.support, olive.against, xavi.fields, xavi.support, xavi.against],
    [{ list_hint: "Watch later" }, 3, 0, { list_hint: "Music" }, 3, 0]);
  const { action: olivesAction } = await yt(f, owner)();
  const mine = { owner: { rules: [olive.id], evidence: 3 }, other: { rules: [xavi.id], evidence: 3 } };

  for (const [name, uid] of ACTORS) {
    for (const table of ["inbox_rules", "inbox_rule_evidence"]) {
      if (uid === null) { await assert.rejects(f.as(null, `SELECT * FROM public.${table}`), e => e.code === "42501", `anon ${table}`); continue; }
      const seen = await f.as(uid, `SELECT owner_id FROM public.${table}`);
      const expected = mine[name] ? (table === "inbox_rules" ? mine[name].rules.length : mine[name].evidence) : 0;
      assert.equal(seen.length, expected, `${name} ${table}`);
      assert.ok(seen.every(r => r.owner_id === uid), `${name} ${table}`);
      for (const sql of [`INSERT INTO public.${table} (owner_id) VALUES ('${uid}')`, `UPDATE public.${table} SET owner_id = owner_id`, `DELETE FROM public.${table}`]) {
        await assert.rejects(f.as(uid, sql), e => e.code === "42501", `${name}: ${sql}`);
      }
    }
    if (name === "owner") continue;
    const expect = (r, label) => {
      if (uid === null) { refused(r, "42501", null, `${name} ${label}`); assert.match(r.message, /permission denied/); }
      else if (name === "deleting") refused(r, "42501", "account_unavailable", `${name} ${label}`);
      else notFound(r, `${name} ${label}`);
    };
    expect(await f.edit(uid, olive.id, olive.version, { fields: { list_hint: "Mine now" } }), "edit");
    expect(await f.disable(uid, olive.id, olive.version), "disable");
    expect(await f.reset(uid, olive.id, olive.version), "reset");
    expect(await f.fromAction(uid, olivesAction.id, "dismiss"), "from action");
    // Nor can anyone decide on her action, so nothing they do lands in her evidence.
    const r = await f.decide(uid, olivesAction.id, "confirm", 1);
    assert.equal(r.ok, false, name);
    if (uid !== null && name !== "deleting") {
      const list = ok(await f.rules(uid), name).rules;
      assert.deepEqual(list.map(x => x.id), name === "other" ? [xavi.id] : [], name);
      ok(await f.resetAll(uid), name);
    }
  }
  // Xavi's reset-all took only his; Olive's rule and evidence are exactly as they were.
  const after = await onlyRule(f, owner);
  assert.deepEqual([after.id, after.version, after.fields, after.support], [olive.id, 1, { list_hint: "Watch later" }, 3]);
  assert.equal(await count(f, "inbox_rule_evidence", "owner_id = $1", [owner]), 3);
  assert.equal(await count(f, "inbox_rules", "owner_id = $1", [other]), 0);
  // The service reads are per owner too: Xavi's id doesn't reach her rule.
  assert.equal(await f.serviceCall("inbox_rule_used", { p_owner: other, p_rule: olive.id }), false);
  assert.equal((await f.ruleRow(olive.id)).last_used_at, null);
  assert.deepEqual((await f.rulesFor(owner)).rules.map(r => r.id), [olive.id]);
  assert.deepEqual((await f.rulesFor(other)).rules, []);
  // No client can record evidence or read another's rules through the service functions.
  for (const [name, uid] of ACTORS) {
    await assert.rejects(f.as(uid, "SELECT public.inbox_record_rule_evidence($1, 'confirmed')", [olivesAction.id]), e => e.code === "42501", name);
    await assert.rejects(f.as(uid, "SELECT public.inbox_rules_for($1)", [owner]), e => e.code === "42501", name);
  }
}));

test("deletion: an account being deleted reads nothing, is refused, and learns nothing; deleting it takes its rules and evidence and nobody else's", () => withFixture(async f => {
  await confirmMany(f, owner, yt(f, owner), 3);
  await confirmMany(f, other, yt(f, other), 3);
  // Pat's deletion has started (the fixture): what he has stays unreadable, and nothing more is learned.
  const pats = await f.propose(pending, { url: "https://youtube.com/watch?v=p", payload: { url: "https://youtube.com/watch?v=p", list_hint: "Watch later" } });
  await f.db.query(`INSERT INTO inbox_rules (owner_id, origin, domain, signal, value_key, label, outcome, counted_from, expires_at)
    VALUES ($1, 'explicit', 'link', 'host', 'youtube.com', 'youtube.com', 'file', now(), now() + interval '1 day')`, [pending]);
  assert.equal(await f.serviceCall("inbox_record_rule_evidence", { p_action: pats.action.id, p_kind: "confirmed" }), 0);
  assert.deepEqual(await f.as(pending, "SELECT id FROM inbox_rules"), []);
  refused(await f.rules(pending), "42501", "account_unavailable");
  assert.deepEqual(await f.rulesFor(pending), { automation: false, rules: [] });

  // Olive's account is deleted: every rule and evidence row of hers goes by cascade.
  await f.db.query("DELETE FROM auth.users WHERE id = $1", [owner]);
  assert.deepEqual([await count(f, "inbox_rules", "owner_id = $1", [owner]), await count(f, "inbox_rule_evidence", "owner_id = $1", [owner])], [0, 0]);
  assert.deepEqual([await count(f, "inbox_rules", "owner_id = $1", [other]), await count(f, "inbox_rule_evidence", "owner_id = $1", [other])], [1, 3]);
  assert.equal(await count(f, "inbox_rules", "owner_id = $1", [pending]), 1);
  // Her JWT outliving her is refused like a deleting account.
  refused(await f.rules(owner), "42501", "account_unavailable");
  // A stranger with no inbox has nothing, and can reset nothing of anyone's.
  assert.deepEqual(ok(await f.resetAll(stranger)), { rules: 0, evidence: 0 });
  assert.equal(await count(f, "inbox_rules", "owner_id = $1", [other]), 1);
}));
