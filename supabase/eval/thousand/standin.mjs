// The stand-in for Haiku in the free arm. It starts from what is truly legible in a picture (the answer sheet, line by line) and
// then makes Haiku's own mistakes at the rates below, measured by rates.mjs on 406 real readings already paid for. The picture's
// quality hardly moved those rates once the lines nobody can read were set aside, so one rate serves all.
// So the free arm measures sorting, learning, dates, joining and safety. It says nothing new of how well Haiku reads.
import { placeholders } from "../../functions/_shared/pii/tokenise.ts";
import { exponent } from "../../functions/_shared/money.ts";
import { rng } from "../images/lib.mjs";
import { norm } from "../open/score.mjs";
import { COUNTRY } from "./forms.mjs";

export const RATES = {
  wrongKind: 0.054, detailMissed: 0.077, dateMissed: 0.068, wrongRole: 0.02, extraSubject: 0.055, subjectLost: 0.09, noBelongs: 0.044, noType: 0.024, vagueFirst: 0.13,
  unreadableNamed: 0.17, strayDate: 0.013,
  // Too few cases to measure: assumed.
  rangeEndLost: 0.05, sensitiveMissed: 0.1, readerNamed: 0.85,
};
const VAGUE = ["Home", "Shopping", "Ideas", "Events", "Notes", "Personal"];
const cap = (s) => s[0].toUpperCase() + s.slice(1);

/** What a reading says one thing is and is kept under. `r` decides the wording and the slips. */
export function reading(r, { topic, kind, title }) {
  const wrong = r.chance(RATES.wrongKind), near = topic.under.filter((_, i) => i < 2 || r.chance(0.7));
  // The likeliest name isn't always given first.
  if (r.chance(0.3) && near.length > 1) [near[0], near[1]] = [near[1], near[0]];
  let belongs = [...near.slice(0, r.int(2, 4)), ...r.some(topic.wide, 2)].slice(0, 6).map((w) => r.chance(0.5) ? cap(w) : w);
  if (r.chance(RATES.vagueFirst)) belongs = [r.pick(VAGUE), ...belongs].slice(0, 6);
  if (r.chance(RATES.noBelongs)) belongs = [];
  if (wrong) return { title, type: r.pick(["notice", "item", "note", "document"]), concepts: [title, ...r.some(topic.wide, 1)], belongs: r.chance(0.5) ? belongs : r.some(VAGUE, 2) };
  return { title, type: r.chance(RATES.noType) ? null : r.chance(0.8) ? kind.type : kind.ab[0], concepts: [...new Set([...r.some(kind.concepts, r.int(3, 5)), ...(r.chance(0.5) ? [title] : [])])], belongs };
}

/** The line of the phone's own reading that this print became: Haiku quotes that text, which our code then looks for. */
function quoteIn(text, said) {
  if (!said) return "";
  if (text.includes(said)) return said;
  const lines = text.split("\n"), want = norm(said);
  return lines.find((l) => norm(l).includes(want))?.trim() ?? said;
}

/** `mock` for one case of the bench: what the stand-in answers to each question the server may ask. `c`: the case with what is
 *  legible in its picture; `items`: the composed things that can be seen in it; `ocr`: the phone's reading. */
export function mockFor(c, s, items, ocr) {
  const r = rng(`thousand/standin/${c.id}`), tidy = (ocr ?? "").split("\n").map((l) => l.trim()).join("\n").replace(/\n{3,}/g, "\n\n").trim();
  const hidden = placeholders(tidy), swap = hidden.spans.map((x) => [x.value, x.label]);
  const seen = (t) => swap.reduce((t, [v, p]) => t.replaceAll(v, p), t ?? ""), said = (q) => seen(quoteIn(tidy, q));
  // The country, where a line says it: it settles a date in numbers.
  const country = tidy.split("\n").map((l) => [l, Object.entries(COUNTRY).find(([, n]) => l.endsWith(`, ${n}`))]).find(([, x]) => x), yearless = (start, q) => /\d{4}/.test(q ?? "") ? start : start.replace(/^\d{4}-/, "--");
  const blank = { sensitive: "none", helper: "none", country: country ? { code: country[1][0], said: country[0] } : { code: "", said: "" }, subjects: [] };
  if (s.sensitive && !r.chance(RATES.sensitiveMissed)) return { understand: { ...blank, sensitive: { health: "health", bank: "bank", identity: "identity", legal: "legal" }[s.items[0].topic] } };
  // Not noticed as private: it says what the page is, as it would of any other.
  if (s.sensitive && !c.expected.subjects.length && !c.expected.abstain) { const ab = s.items[0].truth[0].slice(3).split("|"); return { understand: { ...blank, subjects: [subject({ title: cap(ab[0]), type: ab.at(-1), concepts: ab, belongs: ["Paperwork", cap(s.items[0].topic)] })] } }; }
  if (c.expected.abstain) return { understand: r.chance(RATES.unreadableNamed) ? { ...blank, subjects: [subject({ title: r.pick(["Blurred picture", "Dark photo", "Poster"]), type: r.pick(["photo", "poster", "document"]), concepts: ["photo"], belongs: r.some(VAGUE, 2) })] } : blank };

  const read = c.expected.subjects.map((w, i) => {
    const thing = items[i]?.is, r2 = thing ? reading(r, thing) : { title: w.details[0]?.any?.[0] ?? w.about[0][0], type: w.about[0][0], concepts: w.about[0].slice(0, 4), belongs: r.some(["Notes", "Screenshots", "Funny things", "Reference"], 2) };
    const kept = w.details.filter((d) => !(d.any?.includes(r2.title)) && !r.chance(RATES.detailMissed));
    // A title that can't be read isn't one it can give.
    const legible = !thing || !c.text || norm(c.text).includes(norm(thing.title));
    if (!legible) r2.title = r2.type ? cap(r2.type) : "Untitled";
    if (!legible) r2.concepts = r2.concepts.filter((x) => x !== thing.title);
    return subject({ ...r2,
      fields: kept.map((d, n) => d.money ? { label: "Price", kind: "money", value: (d.money.minor / 10 ** exponent(d.money.currency === "*" ? "GBP" : d.money.currency)).toFixed(2), unit: /[A-Z]{3}/.exec(d.said)?.[0] ?? (/^[£€]/.test(d.said) || !/\$|kr/.test(d.said) ? d.money.currency : d.said.replace(/[\d.,\s]/g, "")), per: "", basis: "printed", said: said(d.said) }
        : { label: `Detail ${n + 1}`, kind: "text", value: seen(d.any[0]), unit: "", per: "", basis: "printed", said: said(d.said ?? d.any[0]) }),
      dates: [...w.dates.filter((d) => !r.chance(RATES.dateMissed)).map((d) => ({ role: r.chance(RATES.wrongRole) ? "unknown" : d.roles[0], start: yearless(d.start, d.said), end: d.end && !r.chance(RATES.rangeEndLost) ? d.end : "", zone: "", repeats: "", basis: "printed", said: said(d.said) })),
        ...(!w.dates.length && r.chance(RATES.strayDate) ? [{ role: "unknown", start: "2026-12-22", end: "", zone: "", repeats: "", basis: "guessed", said: "" }] : [])],
      places: w.places.map((p) => ({ role: p.roles.includes("event") ? "event" : "shows", name: p.any[0], address: "", basis: "printed", said: said(p.said ?? p.any[0]) })),
      actions: w.dates.some((d) => d.remind) ? ["save", "remind", "calendar"] : ["save"] });
  });
  if (read.length > 1 && r.chance(RATES.subjectLost)) read.pop();
  if (r.chance(RATES.extraSubject)) read.push(subject({ title: r.pick(["Website", "Advert", "Menu"]), type: "notice", concepts: ["page"], belongs: ["Notes"] }));

  // A booking, a bill, a receipt or a recipe has a reader of its own, which is asked next.
  const it = items[0], w = c.expected.subjects[0], day = w.dates.find((d) => !d.optional) ?? w.dates[0], [date, time = ""] = (day?.start ?? "").split("T"), full = /^\d{4}-/.test(date);
  const cost = w.details.find((d) => d.money), amount = cost ? cost.money.minor / 10 ** exponent(cost.money.currency === "*" ? "GBP" : cost.money.currency) : null, ref = it.booking && norm(c.text ?? "").includes(norm(it.booking.ref)) ? seen(it.booking.ref) : "";
  // A notice that something is off is a booking to some and nothing in particular to others.
  const helper = s.kind === "cancel" && r.chance(0.5) ? "none" : c.expected.subjects.length > 1 || s.kind === "nothing" || !r.chance(RATES.readerNamed) ? "none" : it.booking ? "booking" : it.form === "bill" ? "invoice" : it.form === "receipt" ? "receipt" : "none";
  const place = w.places[0]?.any[0] ?? "", end = (date = "", time = "", quote = "") => ({ date, time, quote, place: "", time_zone: "" }), when = said(day?.said);
  return {
    understand: { ...blank, helper, subjects: read },
    booking: { bookings: it.booking ? [{ kind: it.booking.kind, title: read[0].title, reference: ref, number: "", start: { ...end(full ? date : "", full ? time : "", full ? when : ""), place }, end: day?.end && full ? end(day.end, "", when) : end(), price: { amount, currency: cost?.money.currency === "*" ? "" : cost?.money.currency ?? "", quote: said(cost?.said) } }] : [] },
    invoice: { supplier: (it.lines[0] ?? "").replace(/^# /, ""), reference: "", issued: { value: "", quote: "" }, due: { value: full ? date : "", quote: full ? when : "" }, currency: cost?.money.currency ?? "", total: { amount, quote: said(cost?.said) }, amount_due: { amount, quote: said(cost?.said) }, status: "due", status_quote: when },
    ...(it.receipt ? { receipt: { kind: "shop", adjustments: [], merchant: it.receipt.who, date: { value: it.receipt.date, quote: when }, currency: c.expected.subjects[0].details.find((d) => d.money)?.money.currency ?? "", total: { amount: it.receipt.sum / 100, quote: said(cost?.said) }, savings: { amount: null, quote: "" }, items: it.receipt.items.map(([name, minor, text]) => ({ name, quantity: null, amount: minor / 100, quote: said(text) })) } } : {}),
    change: { kind: s.kind === "cancel" ? "cancellation" : s.kind === "change" ? "amendment" : "none", references: ref ? [ref] : [], statement: s.kind === "cancel" || s.kind === "change" ? said(it.lines.find((l, i) => i > 0 && !/\{ref/.test(l) && l !== it.title) ?? it.lines.at(-1).replace(/\{ref:([^}]*)\}/, "$1")) : "", cancellation: { scope: s.kind === "cancel" ? "all" : "unknown", numbers: [] }, refund: { amount: null, currency: "", quote: "", date: { value: "", quote: "" } } },
  };
}

function subject({ title, type, concepts, belongs, fields = [], dates = [], places = [], actions = ["save"] }) {
  return { title, type: type ?? "", look: "other", concepts, summary: "", fields, dates, places, links: [], missing: [], contradictions: [], actions, belongs };
}
