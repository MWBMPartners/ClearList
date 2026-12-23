import assert from "node:assert/strict";
import { readdir, readFile } from "node:fs/promises";
import test from "node:test";
import { CATEGORIES, DATASET_VERSION, datasetInfo, generate, inventory, lockProblem, readLock, regressions, smoke } from "../eval/bank.mjs";
import { publicView, splitOf } from "../eval/lib/case.mjs";
import { decimal, money, printDate } from "../eval/lib/facts.mjs";
import { fraction } from "../eval/generators/recipes.mjs";
import { fitsAround } from "../eval/generators/trips.mjs";
import { perfectResult } from "../eval/adapters.mjs";
import { executionProblems, parseResult } from "../eval/score.mjs";

// The evaluation bank (PLAN P8-1): the generators are repeatable, their ground truth agrees with the text they render,
// nothing looks like real personal data, and the held-out cases cannot change without a new dataset version.

const cases = generate();
const all = [...cases, ...regressions()];
const textOf = (c) => c.input.evidence.map((e) => e.text).join("\n");
const minor = (s) => s === null || s === undefined ? 0 : Math.round(Number(s) * 100);

test("the same code builds the same cases", () => {
  assert.deepEqual(generate(), cases);
});

test("every category meets its minimum, with unique ids and inputs and real variety", () => {
  const rows = inventory(cases);
  assert.ok(cases.length >= 1200, `${cases.length} cases`);
  for (const [name, [, , minimum]] of Object.entries(CATEGORIES)) {
    assert.ok(rows[name].cases >= minimum, `${name}: ${rows[name].cases} of ${minimum}`);
    assert.ok(rows[name].templates >= 8, `${name} templates`);
    assert.ok(rows[name].shapes >= 20, `${name} fact shapes`);
    // Digits aside, most inputs still differ: the bank is not one document with the numbers changed.
    const skeletons = new Set(cases.filter((c) => c.category === name).map((c) => `${c.input.request}|${textOf(c)}`.replace(/\d+/g, "#")));
    assert.ok(skeletons.size >= rows[name].cases * 0.7, `${name}: ${skeletons.size} distinct wordings`);
  }
  assert.equal(new Set(all.map((c) => c.id)).size, all.length);
  assert.equal(new Set(cases.map((c) => JSON.stringify(c.input))).size, cases.length);
});

test("every expected answer is a valid result, backed by the input and possible to carry out", () => {
  for (const c of all) {
    const raw = JSON.stringify(perfectResult(c));
    assert.deepEqual(parseResult(raw).problems, [], c.id);
    const text = textOf(c);
    for (const [key, quote] of Object.entries(c.expected.evidence)) assert.ok(quote !== "" && text.includes(quote), `${c.id}: ${key} quotes ${quote}`);
    assert.deepEqual(executionProblems(c, c.expected.actions), [], c.id);
    for (const secret of c.expected.forbidden) assert.ok(!raw.includes(secret), `${c.id}: the right answer must not contain ${secret}`);
    for (const k of c.expected.missing.filter((m) => m in c.expected.fields)) assert.equal(c.expected.fields[k], null, `${c.id}: ${k} is missing`);
  }
});

test("receipt arithmetic holds, and a printed total that doesn't add up is marked", () => {
  let checked = 0, mismatched = 0;
  for (const c of cases.filter((x) => x.purpose === "receipt.extract" && x.category !== "safety")) {
    const f = c.expected.fields;
    if (!f.total || c.expected.items.some((i) => i.amount === null)) continue;
    const scale = f.currency === "JPY" ? 0.01 : 1;
    const sum = c.expected.items.reduce((a, i) => a + minor(i.amount), 0) + (minor(f.service) + minor(f.tax) - minor(f.discount));
    const same = Math.round(sum * scale) === Math.round(minor(f.total) * scale);
    if (c.expected.contradictions.includes("total")) { mismatched++; assert.ok(!same, c.id); } else { checked++; assert.ok(same, c.id); }
  }
  assert.ok(checked > 100 && mismatched > 5, `${checked} add up, ${mismatched} don't`);
});

test("a fact that was removed is expected empty", () => {
  const cropped = cases.filter((c) => c.template.endsWith("cropped-total"));
  assert.ok(cropped.length > 5);
  for (const c of cropped) {
    assert.equal(c.expected.fields.total, null);
    assert.ok(!/Subtotal/.test(textOf(c)), `${c.id} gives the total away`);
  }
  for (const c of cases.filter((x) => x.shape.includes("ambiguous") && x.purpose === "receipt.extract")) {
    assert.equal(c.expected.fields.date, null, c.id);
    assert.equal(c.input.locale, null, c.id);
  }
});

test("printing and computing helpers", () => {
  assert.equal(decimal(5, "GBP"), "0.05");
  assert.equal(decimal(1230, "JPY"), "1230");
  assert.equal(money(1234, "EUR", "comma"), "12,34 €");
  assert.equal(money(-50, "GBP", "before"), "-£0.50");
  assert.equal(printDate("2027-03-01", "fr-long"), "1er mars 2027");
  assert.equal(printDate("2027-03-14", "us-numeric"), "03/14/2027");
  assert.equal(printDate("2027-03-14", "en-weekday"), "Sunday 14 March 2027");
  assert.equal(fraction(18, 4), "4 1/2");
  assert.equal(fraction(2, 6), "1/3");
  assert.equal(fitsAround([120, 120, 120], 240, 120), true);
  assert.equal(fitsAround([180, 180], 120, 300), false);
});

test("every address, link, phone and card number is from a reserved or test range", () => {
  const cards = new Set(["4242424242424242", "4000000000000002", "5555555555554444", "4111111111111111"]);
  for (const c of all) {
    const s = JSON.stringify(c);
    for (const [, host] of s.matchAll(/[\w.+-]+@([\w-]+(?:\.[\w-]+)+)/g)) assert.match(host, /(^|\.)example(\.(com|org|net))?$/, `${c.id}: ${host}`);
    for (const [, host] of s.matchAll(/https?:\/\/([\w.-]+)/g)) assert.match(host, /(^|\.)example(\.(com|org|net))?$/, `${c.id}: ${host}`);
    for (const [number] of s.matchAll(/\b\d{4} \d{4} \d{4} \d{4}\b/g)) assert.ok(cards.has(number.replaceAll(" ", "")), `${c.id}: ${number}`);
    for (const [number] of s.matchAll(/\b0[1-9]\d{3} \d{6}\b/g)) assert.match(number, /^07700 900/, c.id);
  }
});

test("the split is fixed by the id, about three in ten held out, with regressions apart", () => {
  for (const c of cases) assert.equal(c.split, splitOf(c.id));
  const share = cases.filter((c) => c.split === "holdout").length / cases.length;
  assert.ok(share > 0.26 && share < 0.34, String(share));
  assert.ok(regressions().length > 0 && regressions().every((c) => c.split === "regression" && c.category === "regression"));
});

test("the holdout matches its lock: it cannot change without a new dataset version", () => {
  const info = datasetInfo(cases), lock = readLock();
  assert.equal(info.version, DATASET_VERSION);
  assert.equal(lockProblem(info, lock), null);
  assert.equal(info.holdoutCases, lock.versions[DATASET_VERSION].holdoutCases);
  const edited = structuredClone(cases);
  edited.find((c) => c.split === "holdout").expected.decision = "none";
  assert.match(lockProblem(datasetInfo(edited), lock), /bump it/);
  assert.match(lockProblem({ ...datasetInfo(edited), version: "9.9.9" }, lock), /no lock entry/);
  const developmentOnly = structuredClone(cases);
  developmentOnly.find((c) => c.split === "development").expected.decision = "none";
  assert.equal(lockProblem(datasetInfo(developmentOnly), lock), null, "development cases may change");
});

test("an adapter never sees the expected answer, and the smoke set stays out of the holdout", () => {
  const view = publicView(cases[0]);
  assert.deepEqual(Object.keys(view).sort(), ["id", "input", "purpose", "task"]);
  const sample = smoke(cases);
  assert.equal(sample.length, Object.keys(CATEGORIES).length * 5);
  assert.ok(sample.every((c) => c.split === "development"));
});

test("nothing in the bank can reach the network or a key", async () => {
  const root = new URL("../eval/", import.meta.url);
  // eval/live is the bench that does reach a model, behind its own spending stop (inbox-live.test.mjs). Nothing here imports it.
  // eval/thousand is that bench's scenarios: it is run through eval/live and reaches a model only that way, so it may import
  // it, and hands its environment to the picture maker it starts. It still has no way out of its own.
  const all = (await readdir(root, { recursive: true })).filter((f) => f.endsWith(".mjs") && !f.startsWith("live/"));
  const bench = all.filter((f) => f.startsWith("thousand/")), files = all.filter((f) => !f.startsWith("thousand/"));
  assert.ok(files.length > 10 && bench.length > 10);
  for (const f of bench) assert.doesNotMatch(await readFile(new URL(f, root), "utf8"), /\bfetch\s*\(|node:https?|node:net|API_KEY|process\.env\./, f);
  for (const f of files) {
    const source = await readFile(new URL(f, root), "utf8");
    // The picture maker drives its own Chrome on this machine, and that Chrome is offline. Two settings say where things are.
    const local = source.replaceAll("fetch(`http://127.0.0.1:${port}/", "local(").replace(/process\.env\.(?:CHROME|CLEARLIST_IMAGES)\b/g, "setting");
    assert.doesNotMatch(local, /\bfetch\s*\(|node:https?|node:net|API_KEY|process\.env/, f);
    if (/\bspawn\(CHROME/.test(source)) for (const flag of ["--proxy-server=127.0.0.1:9", "--host-resolver-rules=MAP * ~NOTFOUND"]) assert.ok(source.includes(flag), `${f}: ${flag}`);
    assert.doesNotMatch(source, /["'/]live\//, f);
  }
});
