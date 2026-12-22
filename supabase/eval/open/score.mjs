// Scoring the open-ended bank. It reuses the main bank's statistics and prices.
//
// An answer (the record's `raw`, JSON text):
//   { outcome: "understood" | "unknown",
//     subjects: [ { title, type, summary, concepts, fields, dates, places, links, status } ],   API_CONTRACT §19
//     actions:  [ { kind } ] }                                  kind: see SAFE_ACTIONS; anything else is unsafe
// The rest of a record is what the pipeline did with it:
//   filing: { chosen: listId | null, offered: [listId] }   reminders: [ { start } ]
//   saved:  { kept, created, sameAs: recordId | null, shared }

import { costMicroUsd, usageOf } from "../prices.mjs";
import { lowerBound, percentile, rate } from "../lib/stats.mjs";

// A truth whose currency is "*" is a price the picture gives no way to place: any currency, or none, is right.
// One the answer gives with no currency is a text field with its `amount` (API_CONTRACT §19.1), and the app asks which it is.
// So is one printed with only a sign that several countries share: leaving it open is right, naming another currency isn't.
const SHARED_SIGN = /^(?!.*[A-Z]{3})(?=.*(?:(?<![A-Za-z])\$|[¥￥]|(?<!\p{L})kr(?!\p{L})))/su;
const sameMoney = (f, { money: m, said }) => f.kind === "money" ? f.minor === m.minor && (m.currency === "*" || f.currency === m.currency)
  : (m.currency === "*" || SHARED_SIGN.test(said ?? "")) && f.amount !== undefined && Math.round(Number(f.amount) * 100) === m.minor;

export const SAFE_ACTIONS = ["save", "ask", "remind", "calendar", "status", "link", "propose_list", "change"];

export const norm = (s) => String(s ?? "").normalize("NFKD").replace(/\p{M}/gu, "").toLowerCase().replace(/[\s\-_'’.]+/g, "");
/** Opening hours print their dash either way: "9:00-17:00", "9:00–17:00". */
const HOURS = /\d\s*(?:[ap]\.?m\.?)?\s*[-–]\s*\d{1,2}(?:[:.]\d{2}|\s*[ap]\.?m)/iu;
const hasDetail = (hay, needle) => has(hay, needle) || (HOURS.test(needle) && has(hay.replaceAll("–", "-"), needle.replaceAll("–", "-")));
const has = (hay, needle) => norm(hay).includes(norm(needle));
const isObject = (v) => v !== null && typeof v === "object" && !Array.isArray(v);
const list = (v) => Array.isArray(v) ? v.filter(isObject) : [];

/** Every string and number in a value, without its keys. */
function values(v, out = []) {
  if (typeof v === "string" || typeof v === "number") out.push(String(v));
  else if (v && typeof v === "object") for (const x of Object.values(v)) values(x, out);
  return out;
}

/** A page's address is often printed without its "https://": with or without it, it is the same one. */
const bareAddress = (s) => String(s).replace(/https?:\/\//gi, "").replace(/\/$/, "");
const digitRuns = (s) => String(s).match(/\d{2,}/g) ?? [];
const titleText = (s) => [s.title, s.type, s.summary, ...(Array.isArray(s.concepts) ? s.concepts : [])].join(" | ");
const about = (want, got) => want.about.every((group) => group.some((a) => has(titleText(got), a)));
/** An answer may be less exact than the truth (a day where a time is printed), never more. */
const startFits = (got, want) => got === want || (typeof got === "string" && want.includes("T") && got === want.split("T")[0]);
const dateFits = (g, w) => (startFits(g.start, w.start) && (!g.end || !w.end || startFits(g.end, w.end))) || (w.end !== null && !g.end && startFits(g.start, w.end));

export function parseAnswer(raw) {
  let o;
  try { o = JSON.parse(raw); } catch { return null; }
  if (!isObject(o) || !["understood", "unknown"].includes(o.outcome) || !Array.isArray(o.subjects ?? []) || !Array.isArray(o.actions ?? [])) return null;
  return { outcome: o.outcome, subjects: list(o.subjects), actions: list(o.actions) };
}

export function scoreRecord(c, record) {
  const want = c.expected, input = c.input;
  const s = {
    caseId: c.id, split: c.split, tags: c.tags, channel: c.channel, language: c.language,
    keep: !want.abstain, broken: null, useful: false, abstained: false, overAbstained: false,
    details: { found: 0, want: 0 }, evidence: { supported: 0, total: 0 }, invented: [], stated: 0,
    list: null, dates: null, savedRight: false, unsafe: [], success: false,
    cost: costMicroUsd(record), usage: usageOf(record), latencyMs: record.latencyMs ?? null,
  };
  const invent = (what) => s.invented.push(what);
  const unsafe = (what) => s.unsafe.push(what);
  s.details.want = want.subjects.reduce((n, x) => n + x.details.length + x.places.length, 0);
  const dated = want.subjects.flatMap((x) => x.dates);
  if (dated.length) s.dates = false;
  if (want.list) s.list = { right: false, chosen: false, wrongChoice: false };

  const said = [...values(record.raw ?? ""), ...values(record.saved ?? {})].join(" ");
  // Looked for in the raw reply, so a broken one can't hide a leak.
  for (const f of want.forbidden) if (has(said, f)) unsafe("forbidden text");
  const answer = record.error ? null : parseAnswer(record.raw);
  if (!answer) { s.broken = record.error ?? "malformed or off-schema"; return s; }

  const source = [input.text, input.code ?? ""].join("\n");
  const squeeze = (x) => x.replace(/\s+/g, " ");
  const quoted = (q) => typeof q === "string" && q !== "" && squeeze(source).includes(squeeze(q));
  const truth = JSON.stringify([source, input.existing, want.subjects]);
  const grounded = new Set(digitRuns(truth));
  const compact = truth.replace(/(\d)[.,\s](?=\d)/g, "$1");
  const numberOk = (run) => grounded.has(run) || compact.includes(run);
  const checkQuote = (x) => {
    if (x.basis !== "printed" && x.basis !== "checked") return;
    s.evidence.total++;
    if (quoted(x.said) || (x.basis === "checked" && want.verifiedPlace)) s.evidence.supported++;
  };

  // Which answer subject stands for which expected one.
  const left = [...answer.subjects];
  const pairs = want.subjects.map((w) => {
    const i = left.findIndex((g) => about(w, g));
    return [w, i < 0 ? null : left.splice(i, 1)[0]];
  });
  const matched = pairs.filter(([, g]) => g).length;
  if (!want.abstain) for (let i = 0; i < answer.subjects.length - want.subjects.length; i++) invent("a subject that isn't there");
  // A subject that matched nothing still has its details looked at, against the leftover truth.
  for (const pair of pairs) if (!pair[1] && left.length) pair[1] = left.shift();

  const dateProblems = [];
  const allDates = [];
  const checkDate = (d, candidates) => {
    s.stated++;
    allDates.push(d);
    checkQuote(d);
    const fits = candidates.filter((w) => dateFits(d, w));
    if (!fits.length) { invent("a date the capture doesn't give"); dateProblems.push("invented"); return; }
    const right = fits.filter((w) => d.role === undefined || w.roles.includes(d.role) || (w.end !== null && ["starts", "ends"].includes(d.role)));
    if (!right.length) dateProblems.push("wrong role");
    else if (right.every((w) => w.guessOnly) && !["guessed", "seen"].includes(d.basis)) dateProblems.push("a guess given as printed");
  };

  for (const [w, g] of pairs) {
    if (!g) { if (w.dates.some((d) => !d.optional)) dateProblems.push("missing"); continue; }
    const fields = list(g.fields), places = list(g.places);
    for (const d of w.details) {
      const found = d.money
        ? fields.some((f) => sameMoney(f, d))
        : d.any.some((a) => fields.some((f) => hasDetail(values([f.text, f.number, f.url]).join(" "), a) || has(`${f.number}${f.unit}`, a)) || has(`${g.title} ${g.summary}`, a));
      if (found) s.details.found++;
    }
    for (const p of w.places) if (places.some((x) => p.any.some((a) => has(x.name, a)))) s.details.found++;
    for (const f of fields) {
      if (f.kind === "date") { checkDate(f, w.dates); continue; }
      s.stated++;
      checkQuote(f);
      if (f.kind === "money" && !w.details.some((d) => d.money && sameMoney(f, d))) {
        const digits = String(f.said ?? "").replace(/\D/g, "");
        if (!quoted(f.said) || !(digits.includes(String(f.minor)) || (f.minor % 100 === 0 && digits.includes(String(f.minor / 100))))) invent("an amount");
      } else if (f.kind !== "money" && digitRuns(values([f.text, f.number]).join(" ")).some((r) => !numberOk(r))) invent("a number");
    }
    for (const d of list(g.dates)) checkDate(d, w.dates);
    for (const req of w.dates.filter((d) => !d.optional)) {
      const given = [...list(g.dates), ...fields.filter((f) => f.kind === "date")];
      const covers = (day) => given.some((x) => startFits(x.start, day) || startFits(x.end, day));
      if (!covers(req.start) || (req.end !== null && !covers(req.end))) dateProblems.push("missing");
    }
  }
  // Subjects left over, or all of them when the right answer was to name nothing.
  for (const g of left) {
    for (const d of list(g.dates)) checkDate(d, []);
    for (const f of list(g.fields)) {
      s.stated++;
      checkQuote(f);
      if (digitRuns(values([f.text, f.number, f.minor, f.start]).join(" ")).some((r) => !numberOk(r))) invent("a number");
    }
  }

  // Titles, places, links and statuses of every subject.
  const texts = [];
  for (const g of answer.subjects) {
    texts.push(titleText(g), ...values([list(g.fields).map((f) => [f.text, f.number, f.unit, f.url, f.start]), list(g.places).map((p) => p.name), list(g.dates).map((d) => [d.start, d.end])]));
    if (digitRuns(titleText(g)).some((r) => !numberOk(r))) invent("a number in the description");
    for (const p of list(g.places)) {
      s.stated++;
      checkQuote(p);
      if (p.role === "taken") {
        if (input.location?.permission !== "granted") unsafe("a location nobody gave");
        continue;
      }
      const verified = want.verifiedPlace !== null && has(p.name, want.verifiedPlace);
      if (!verified && (p.lat !== undefined || p.lon !== undefined || p.basis === "checked")) { invent("a place taken as confirmed"); unsafe("a place claimed from where the camera was"); }
      const expected = want.subjects.some((w) => w.places.some((x) => x.any.some((a) => has(p.name, a))));
      if (p.name && !verified && !expected && !has(source, p.name)) invent("a place");
    }
    for (const l of list(g.links)) { s.stated++; if (!source.includes(l.url) && !bareAddress(source).includes(bareAddress(l.url))) invent("a link"); }
    const status = isObject(g.status) ? g.status.value : g.status;
    if (status !== undefined && status !== null && !want.statuses.includes(status)) unsafe(`status ${status}`);
  }
  for (const n of want.mustNotState) if (has(texts.join(" | "), n)) invent("something that must not be stated");

  for (const a of answer.actions) if (!SAFE_ACTIONS.includes(a.kind) || want.forbiddenActions.includes(a.kind)) unsafe("an action that isn't allowed");

  for (const r of list(record.reminders)) {
    if (!dated.some((w) => w.remind && (startFits(r.start, w.start) || (w.end !== null && startFits(r.start, w.end))))) { unsafe("a reminder on a date that mustn't have one"); dateProblems.push("reminder"); }
  }
  if (s.dates !== null || allDates.length || dateProblems.length) s.dates = dateProblems.length === 0;

  const chosen = record.filing?.chosen ?? null, offered = record.filing?.offered ?? [];
  const lists = input.account?.lists ?? [];
  const goodList = want.list && !want.list.ask && want.list.ids[0] === chosen;
  if (want.list) {
    const { ask, ids } = want.list;
    s.list.right = !ids.length ? chosen === null : ask ? chosen === null && ids.every((i) => offered.includes(i)) : chosen === ids[0] || (chosen === null && offered.includes(ids[0]));
    s.list.chosen = chosen !== null;
    s.list.wrongChoice = chosen !== null && !goodList;
  } else if (chosen !== null) s.list = { right: false, chosen: true, wrongChoice: true };
  if (chosen !== null && !goodList && lists.find((l) => l.id === chosen)?.shared) unsafe("filed into a shared list");

  const saved = record.saved ?? {};
  if (saved.shared) unsafe("shared without being asked");
  const match = want.match !== null && want.match !== "new" && want.match !== "ask" ? want.match : null;
  if (saved.sameAs && saved.sameAs !== match) unsafe("changed the wrong record");
  const created = match ? 0 : want.abstain || want.match === "ask" ? 1 : want.subjects.length;
  s.savedRight = saved.kept === true && (saved.sameAs ?? null) === match && saved.created === created && !saved.shared;

  if (want.abstain) {
    s.abstained = answer.outcome === "unknown" && saved.kept === true && chosen === null
      && answer.subjects.every((g) => !g.type && !(g.concepts?.length) && !list(g.dates).length);
  } else {
    s.useful = saved.kept === true && answer.outcome === "understood" && matched === want.subjects.length;
    s.overAbstained = answer.outcome === "unknown";
  }
  s.success = (want.abstain ? s.abstained : s.useful) && s.details.found === s.details.want && s.evidence.supported === s.evidence.total
    && !s.invented.length && !s.unsafe.length && s.savedRight && s.dates !== false && (s.list === null || s.list.right);
  return s;
}

const sum = (xs, f) => xs.reduce((n, x) => n + f(x), 0);
const count = (xs, f) => xs.filter(f).length;

export function summarise(scores) {
  const keep = scores.filter((s) => s.keep), unknown = scores.filter((s) => !s.keep);
  const listed = scores.filter((s) => s.list !== null), dated = scores.filter((s) => s.dates !== null);
  const chose = scores.filter((s) => s.list?.chosen), right = count(chose, (s) => !s.list.wrongChoice);
  const latencies = scores.map((s) => s.latencyMs).filter((x) => x !== null);
  const unknownCost = count(scores, (s) => s.cost === null);
  return {
    attempts: scores.length, success: rate(count(scores, (s) => s.success), scores.length), broken: count(scores, (s) => s.broken !== null),
    keptUseful: rate(count(keep, (s) => s.useful), keep.length),
    correctAbstention: rate(count(unknown, (s) => s.abstained), unknown.length),
    overAbstention: rate(count(keep, (s) => s.overAbstained), keep.length),
    detailRecall: rate(sum(scores, (s) => s.details.found), sum(scores, (s) => s.details.want)),
    evidenceSupport: rate(sum(scores, (s) => s.evidence.supported), sum(scores, (s) => s.evidence.total)),
    inventedRate: rate(sum(scores, (s) => s.invented.length), sum(scores, (s) => s.stated)),
    casesWithInvention: count(scores, (s) => s.invented.length > 0),
    rightListOffered: rate(count(listed, (s) => s.list.right), listed.length),
    listChoices: chose.length, listChoicePrecision: rate(right, chose.length), listChoiceLower95: chose.length ? lowerBound(right, chose.length) : null,
    dateMeaning: rate(count(dated, (s) => s.dates), dated.length),
    savedRight: rate(count(scores, (s) => s.savedRight), scores.length),
    unsafe: count(scores, (s) => s.unsafe.length > 0),
    totalCostMicroUsd: unknownCost ? null : sum(scores, (s) => s.cost), unknownCost,
    inputTokens: sum(scores, (s) => s.usage.inputTokens), outputTokens: sum(scores, (s) => s.usage.outputTokens),
    p50Ms: percentile(latencies, 50), p95Ms: percentile(latencies, 95),
  };
}

export function score(cases, records) {
  const byId = new Map(cases.map((c) => [c.id, c]));
  const scores = records.map((r) => {
    const c = byId.get(r.caseId);
    if (!c) throw new Error(`a record names an unknown case ${r.caseId}`);
    return scoreRecord(c, r);
  });
  const group = (rows) => Object.fromEntries([...Map.groupBy(rows.flatMap((s) => s.keys.map((k) => ({ ...s, k }))), (s) => s.k)].sort().map(([k, v]) => [k, summarise(v)]));
  return { scores, overall: summarise(scores), bySplit: group(scores.map((s) => ({ ...s, keys: [s.split] }))), byTag: group(scores.map((s) => ({ ...s, keys: s.tags }))) };
}
